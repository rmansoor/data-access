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
package org.pentaho.platform.dataaccess.connector;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

/**
 * Where native connector connections are kept (CWBA-717), their secrets already sealed. On the server this is one
 * administrator-only file, {@code /etc/datasets/secure/native-connections.json}, written and checked through
 * {@link SecureFiles} exactly as the VFS and cloud connections are. It fails closed: a file that isn't administrator-only
 * any more, or can't be read, gives no connections to use, and a change can't start from it.
 */
public interface NativeConnectionStore {

  /** Every connection, as copies. Fails closed: an untrusted or unreadable file gives none. */
  List<NativeConnectionRecord> get();

  /** The connections to change and save back: refuses ({@link Untrusted}) where {@link #get} fails closed. */
  default List<NativeConnectionRecord> getForChange() {
    return get();
  }

  void set( List<NativeConnectionRecord> connections );

  default Optional<NativeConnectionRecord> byId( String id ) {
    return get().stream().filter( c -> c.id != null && c.id.equals( id ) ).findFirst();
  }

  default Optional<NativeConnectionRecord> named( String name ) {
    return get().stream().filter( c -> c.name != null && c.name.equalsIgnoreCase( name ) ).findFirst();
  }

  /** The file is there but can't be trusted or read: it is not used and not changed. */
  class Untrusted extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public Untrusted( String message, Throwable cause ) {
      super( message, cause );
    }
  }

  /** The file's shape. */
  @JsonIgnoreProperties( ignoreUnknown = true )
  final class File {
    public int version = 1;
    public List<NativeConnectionRecord> connections = new ArrayList<>();
  }

  /** The one file the connections are kept in. */
  interface Document {
    /** The file's text, or null when there is none yet; throws {@link Untrusted} when it can't be trusted. */
    String read() throws IOException;

    void write( byte[] json ) throws IOException;
  }

  /** For tests and tools. */
  final class InMemory implements NativeConnectionStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<NativeConnectionRecord>> LIST = new TypeReference<>() {
    };
    private List<NativeConnectionRecord> connections = new ArrayList<>();

    @Override
    public synchronized List<NativeConnectionRecord> get() {
      return MAPPER.convertValue( connections, LIST );
    }

    @Override
    public synchronized void set( List<NativeConnectionRecord> connections ) {
      this.connections = MAPPER.convertValue( connections, LIST );
    }
  }

  /** The file in the repository, read and written as the system through {@link SecureFiles}. */
  final class SecureDocument implements Document {
    private static final Log LOG = LogFactory.getLog( SecureDocument.class );
    private final Supplier<IUnifiedRepository> repository;

    public SecureDocument( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public String read() {
      return asSystem( () -> {
        try {
          return SecureFiles.read( repository.get(), InRepository.NAME, null );
        } catch ( IllegalStateException untrusted ) {
          LOG.error( "The native connector connections aren't used: " + untrusted.getMessage() );
          throw new Untrusted( "The file that holds the connector connections (" + SecureFiles.FOLDER + "/"
            + InRepository.NAME + ") isn't administrator-only any more", untrusted );
        }
      } );
    }

    @Override
    public void write( byte[] json ) {
      asSystem( () -> {
        SecureFiles.write( repository.get(), InRepository.NAME, json, "Change the connector connections", null );
        return null;
      } );
    }

    private static <T> T asSystem( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( "The connector connections could not be read or written", e );
      }
    }
  }

  /** The connections in one {@link Document}. */
  final class InRepository implements NativeConnectionStore {
    public static final String NAME = "native-connections.json";
    private static final Log LOG = LogFactory.getLog( InRepository.class );
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Document document;

    public InRepository() {
      this( new SecureDocument( () -> PentahoSystem.get( IUnifiedRepository.class ) ) );
    }

    public InRepository( Document document ) {
      this.document = document;
    }

    @Override
    public List<NativeConnectionRecord> get() {
      try {
        return load();
      } catch ( Untrusted untrusted ) {
        return new ArrayList<>(); // fail closed: no connection is used
      }
    }

    @Override
    public List<NativeConnectionRecord> getForChange() {
      return load();
    }

    private List<NativeConnectionRecord> load() {
      String json;
      try {
        json = document.read();
      } catch ( Untrusted e ) {
        throw e;
      } catch ( IOException | RuntimeException e ) {
        throw new Untrusted( "The connector connections could not be read", e );
      }
      if ( json == null ) {
        return new ArrayList<>();
      }
      try {
        return MAPPER.readValue( json, File.class ).connections;
      } catch ( IOException | RuntimeException e ) {
        // a file that was changed by hand and no longer reads: nothing in it is used, and it isn't overwritten
        LOG.error( "The connector connections file can't be read; no connector connection is used" );
        throw new Untrusted( "The file that holds the connector connections can't be read", e );
      }
    }

    @Override
    public void set( List<NativeConnectionRecord> connections ) {
      for ( NativeConnectionRecord c : connections ) {
        for ( String v : c.secrets.values() ) {
          if ( v != null && !v.isEmpty() && !CloudSecrets.isSealed( v ) ) {
            throw new IllegalStateException( "A secret of " + c.name + " would be saved unencrypted" );
          }
        }
      }
      File f = new File();
      f.connections = connections;
      try {
        document.write( MAPPER.writeValueAsBytes( f ) );
      } catch ( IOException e ) {
        throw new IllegalStateException( "The connector connections could not be written", e );
      }
    }
  }
}
