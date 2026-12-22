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
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * Where VFS connections (CWBA-392) are kept, their secrets already encrypted. On the server this is
 * {@link InRepository}, which also moves the connections of the former store (CWBA-367) over the first time it is read.
 *
 * <p>Since CWBA-573 the connections are managed and used through the helix-cloud-storage plugin, which reads and writes
 * the same file through the handle data-access grants it. data-access only reads it here: datasets find their
 * connection by id or by name whoever may use it ({@link #byId}, {@link #named}), to decide a source's kind and for the
 * audit lines; and it runs the upgrade from the former file when it starts ({@link InRepository#migrate}).
 */
public interface VfsConnectionStore {

  /** Every connection, as copies: changing one changes nothing until {@link #set}. */
  List<VfsConnectionRecord> get();

  /**
   * The connections to change and save back. The same as {@link #get} except where {@code get} fails closed: when the
   * file is there but isn't administrator-only any more, {@code get} answers no connections (so nothing is used), while
   * this refuses with {@link Untrusted}, so that a save can't start from an empty list and make that permanent.
   */
  default List<VfsConnectionRecord> getForChange() {
    return get();
  }

  /** Replaces every connection. */
  void set( List<VfsConnectionRecord> connections );

  /** The file with the connections is there but isn't administrator-only any more, so it is not used and not changed. */
  class Untrusted extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public Untrusted( String message, Throwable cause ) {
      super( message, cause );
    }
  }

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

  /** The one file the connections are kept in. */
  interface Document {
    /** The file's text, or null when there is none yet. */
    String read() throws IOException;

    void write( byte[] json ) throws IOException;
  }

  /** The file in the repository: {@code /etc/datasets/secure/vfs-connections.json}, administrator-only and checked before use ({@link SecureFiles}). */
  final class SecureDocument implements Document {
    private static final Log LOG = LogFactory.getLog( SecureDocument.class );
    private final Supplier<IUnifiedRepository> repository;

    public SecureDocument( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    /** @throws Untrusted when the file is there but isn't administrator-only; its content is never read then */
    @Override
    public String read() {
      return asSystem( () -> {
        try {
          return SecureFiles.read( repository.get(), InRepository.NAME, null );
        } catch ( IllegalStateException untrusted ) {
          LOG.error( "The VFS connections aren't used: " + untrusted.getMessage() );
          throw new Untrusted( "The file that holds the VFS connections (" + SecureFiles.FOLDER + "/" + InRepository.NAME
            + ") isn't administrator-only any more", untrusted );
        }
      } );
    }

    @Override
    public void write( byte[] json ) {
      asSystem( () -> {
        SecureFiles.write( repository.get(), InRepository.NAME, json, "Change the VFS connections", null );
        return null;
      } );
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

  /**
   * The connections in one {@link Document}, read and written as the system so that anyone the service lets use a
   * connection can, while nobody reads the file itself but administrators.
   *
   * <p><b>Upgrade:</b> when the document does not exist yet and the former store (CWBA-367's
   * {@code cloud-connections.json}) has connections, they are converted ({@link VfsMigration}) and written here, once,
   * keeping ids, sharing and secrets. The former file is left as it is, so an older server version that is put back
   * still finds its connections (changes made after the upgrade are not carried back).
   */
  final class InRepository implements VfsConnectionStore {
    public static final String NAME = "vfs-connections.json";
    private static final Log LOG = LogFactory.getLog( InRepository.class );
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Object MIGRATING = new Object();

    private final Document document;
    private final CloudConnections.Store former;
    private final Supplier<String> adminRole;

    public InRepository() {
      this( new SecureDocument( () -> PentahoSystem.get( IUnifiedRepository.class ) ), new CloudConnections.InRepository(),
        SecureFiles::adminRole );
    }

    /** The document may throw {@link Untrusted} from {@code read} when the file is there but can't be trusted. */
    public InRepository( Document document, CloudConnections.Store former, Supplier<String> adminRole ) {
      this.document = document;
      this.former = former;
      this.adminRole = adminRole;
    }

    @Override
    public List<VfsConnectionRecord> get() {
      try {
        return load();
      } catch ( Untrusted untrusted ) {
        return new ArrayList<>();                       // fail closed: no connection is used, and nothing is moved or replaced
      }
    }

    @Override
    public List<VfsConnectionRecord> getForChange() {
      return load();
    }

    private List<VfsConnectionRecord> load() {
      try {
        String json = document.read();
        if ( json != null ) {
          return MAPPER.readValue( json, File.class ).connections;
        }
        synchronized ( MIGRATING ) {
          json = document.read(); // another request may have moved them while this one waited
          if ( json != null ) {
            return MAPPER.readValue( json, File.class ).connections;
          }
          return moveFormer();
        }
      } catch ( IOException e ) {
        throw new IllegalStateException( "The VFS connections could not be read", e );
      }
    }

    /** What {@link #migrate} did. */
    public enum Migration {
      /** {@code vfs-connections.json} is there already: nothing was read from the former file, nothing written. */
      ALREADY_THERE,
      /** There is no former file, or it lists no connection: nothing written. */
      NOTHING_TO_MOVE,
      /** The former connections were written to {@code vfs-connections.json}. */
      MOVED,
      /** One of the two files is there but isn't administrator-only any more: nothing read from it, nothing written. */
      UNTRUSTED
    }

    /**
     * The one-time upgrade on its own (CWBA-573: run when data-access starts, so the cloud storage plugin finds the
     * connections in {@value #NAME}; it doesn't read the former file). When {@value #NAME} is missing and the former
     * file (CWBA-367) lists connections, they are written to it as {@link VfsMigration#fromCloud} makes them: ids kept,
     * secrets byte for byte. The former file and the key are never changed or deleted. Running it again changes
     * nothing, since {@value #NAME} is there then.
     */
    public Migration migrate() {
      try {
        synchronized ( MIGRATING ) {
          if ( document.read() != null ) {
            return Migration.ALREADY_THERE;
          }
          return moveFormer().isEmpty() ? Migration.NOTHING_TO_MOVE : Migration.MOVED;
        }
      } catch ( Untrusted untrusted ) {
        LOG.error( "The former cloud connections were not moved to " + NAME + ", and nothing was changed: " + untrusted.getMessage() );
        return Migration.UNTRUSTED;
      } catch ( IOException e ) {
        throw new IllegalStateException( "The VFS connections could not be read", e );
      }
    }

    /** Called holding {@code MIGRATING}, when the document isn't there: writes the former connections to it, if any. */
    private List<VfsConnectionRecord> moveFormer() throws IOException {
      List<CloudConnection> old;
      try {
        old = former.get();
      } catch ( CloudConnections.Untrusted e ) {
        throw new Untrusted( e.getMessage(), e );   // a save now would end the upgrade without them
      }
      if ( old.isEmpty() ) {
        return new ArrayList<>();
      }
      List<VfsConnectionRecord> moved = VfsMigration.fromCloud( old, adminRole.get() );
      write( moved );
      LOG.info( "Moved " + moved.size() + " cloud connection(s) to VFS connections (" + NAME + "); the former file is kept" );
      return moved;
    }

    @Override
    public void set( List<VfsConnectionRecord> connections ) {
      for ( VfsConnectionRecord c : connections ) {
        for ( String v : c.getSecrets().values() ) {
          if ( v != null && !v.isEmpty() && !CloudSecrets.isSealed( v ) ) {
            throw new IllegalStateException( "A secret of " + c.getName() + " would be saved unencrypted" );
          }
        }
      }
      try {
        write( connections );
      } catch ( IOException e ) {
        throw new IllegalStateException( "The VFS connections could not be written", e );
      }
    }

    private void write( List<VfsConnectionRecord> connections ) throws IOException {
      File f = new File();
      f.connections = connections;
      document.write( MAPPER.writeValueAsBytes( f ) );
    }
  }
}
