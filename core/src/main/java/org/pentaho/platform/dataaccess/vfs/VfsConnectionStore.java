/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Hitachi Vantara, LLC : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2029-07-20
 ******************************************************************************/
package org.pentaho.platform.dataaccess.vfs;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnections;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * Where VFS connections (CWBA-392) are kept, their secrets already encrypted. On the server this is
 * {@link InRepository}, which also moves the connections of the former store (CWBA-367) over the first time it is read.
 */
public interface VfsConnectionStore {

  /** Every connection, as copies: changing one changes nothing until {@link #set}. */
  List<VfsConnectionRecord> get();

  /** Replaces every connection. */
  void set( List<VfsConnectionRecord> connections );

  default Optional<VfsConnectionRecord> byId( String id ) {
    return get().stream().filter( c -> c.getId() != null && c.getId().equals( id ) ).findFirst();
  }

  default Optional<VfsConnectionRecord> named( String name ) {
    return get().stream().filter( c -> c.getName() != null && c.getName().equalsIgnoreCase( name ) ).findFirst();
  }

  /** For tests and tools. */
  final class InMemory implements VfsConnectionStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<VfsConnectionRecord>> LIST = new TypeReference<>() {
    };
    private List<VfsConnectionRecord> connections = new ArrayList<>();

    @Override
    public synchronized List<VfsConnectionRecord> get() {
      return MAPPER.convertValue( connections, LIST );
    }

    @Override
    public synchronized void set( List<VfsConnectionRecord> connections ) {
      this.connections = MAPPER.convertValue( connections, LIST );
    }
  }

  /** The file's shape: a version, so that a later format can be told from this one. */
  @JsonIgnoreProperties( ignoreUnknown = true )
  final class File {
    public int version = 1;
    public List<VfsConnectionRecord> connections = new ArrayList<>();
  }

  /**
   * In {@code /etc/datasets/secure/vfs-connections.json}: administrator-only and checked before use
   * ({@link SecureFiles}), read and written as the system, so that anyone the service lets use a connection can, while
   * nobody reads the file itself but administrators.
   *
   * <p><b>Upgrade:</b> when this file does not exist yet and the former {@code cloud-connections.json} does, its
   * connections are converted ({@link VfsMigration}) and written here, once, keeping ids, sharing and secrets. The former
   * file is left as it is, so an older server version that is put back still finds its connections.
   */
  final class InRepository implements VfsConnectionStore {
    public static final String NAME = "vfs-connections.json";
    private static final Log LOG = LogFactory.getLog( InRepository.class );
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Object MIGRATING = new Object();

    private final Supplier<IUnifiedRepository> repository;
    private final CloudConnections.Store former;
    private final Supplier<String> adminRole;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ), new CloudConnections.InRepository(), SecureFiles::adminRole );
    }

    public InRepository( Supplier<IUnifiedRepository> repository, CloudConnections.Store former, Supplier<String> adminRole ) {
      this.repository = repository;
      this.former = former;
      this.adminRole = adminRole;
    }

    @Override
    public List<VfsConnectionRecord> get() {
      return asSystem( () -> {
        String json = readOrNull();
        if ( json != null ) {
          return MAPPER.readValue( json, File.class ).connections;
        }
        synchronized ( MIGRATING ) {
          json = readOrNull(); // another request may have moved them while this one waited
          if ( json != null ) {
            return MAPPER.readValue( json, File.class ).connections;
          }
          List<CloudConnection> old = former.get();
          if ( old.isEmpty() ) {
            return new ArrayList<VfsConnectionRecord>();
          }
          List<VfsConnectionRecord> moved = VfsMigration.fromCloud( old, adminRole.get() );
          write( moved );
          LOG.info( "Moved " + moved.size() + " cloud connection(s) to VFS connections (" + NAME + "); the former file is kept" );
          return moved;
        }
      } );
    }

    @Override
    public void set( List<VfsConnectionRecord> connections ) {
      for ( VfsConnectionRecord c : connections ) {
        for ( String v : c.getSecrets().values() ) {
          if ( v != null && !v.isEmpty() && !org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets.isSealed( v ) ) {
            throw new IllegalStateException( "A secret of " + c.getName() + " would be saved unencrypted" );
          }
        }
      }
      asSystem( () -> {
        write( connections );
        return null;
      } );
    }

    private String readOrNull() throws Exception {
      try {
        return SecureFiles.read( repository.get(), NAME, null );
      } catch ( IllegalStateException untrusted ) {
        LOG.error( "The VFS connections aren't used: " + untrusted.getMessage() );
        return "{\"version\":1,\"connections\":[]}";
      }
    }

    private void write( List<VfsConnectionRecord> connections ) throws Exception {
      File f = new File();
      f.connections = connections;
      SecureFiles.write( repository.get(), NAME, MAPPER.writeValueAsBytes( f ), "Change the VFS connections", null );
    }

    private static <T> T asSystem( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( "The VFS connections could not be read or written", e );
      }
    }
  }
}
