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
package org.pentaho.platform.dataaccess.dataset.source.cloud;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/** Where cloud connections (CWBA-367) are kept, their secrets already encrypted ({@link CloudSecrets}). */
public final class CloudConnections {

  private static final Log LOG = LogFactory.getLog( CloudConnections.class );
  static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<List<CloudConnection>> LIST = new TypeReference<>() {
  };

  private CloudConnections() {
  }

  /** The file is there but isn't administrator-only any more, so it is not used. */
  public static final class Untrusted extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public Untrusted( String message, Throwable cause ) {
      super( message, cause );
    }
  }

  public interface Store {
    /** @throws Untrusted when the connections are there but can't be trusted: not the same as having none */
    List<CloudConnection> get();

    void set( List<CloudConnection> connections );

    default Optional<CloudConnection> named( String name ) {
      return get().stream().filter( c -> c.getName() != null && c.getName().equals( name ) ).findFirst();
    }

    default Optional<CloudConnection> byId( String id ) {
      return get().stream().filter( c -> c.getId() != null && c.getId().equals( id ) ).findFirst();
    }
  }

  public static final class InMemory implements Store {
    private List<CloudConnection> connections = new ArrayList<>();

    @Override
    public synchronized List<CloudConnection> get() {
      return MAPPER.convertValue( connections, LIST );
    }

    @Override
    public synchronized void set( List<CloudConnection> connections ) {
      this.connections = MAPPER.convertValue( connections, LIST );
    }
  }

  /**
   * In {@code /etc/datasets/secure/cloud-connections.json}: administrator-only and checked before use
   * ({@link SecureFiles}), read and written as the system so that anyone who may use a connection can, while nobody
   * reads the file itself but administrators.
   */
  public static final class InRepository implements Store {
    static final String NAME = "cloud-connections.json";
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public List<CloudConnection> get() {
      return asSystem( () -> {
        String json;
        try {
          json = SecureFiles.read( repository.get(), NAME, null );
        } catch ( IllegalStateException untrusted ) {
          LOG.error( "The cloud connections aren't used: " + untrusted.getMessage() );
          throw new Untrusted( "The file that holds the former cloud connections (" + SecureFiles.FOLDER + "/" + NAME
            + ") isn't administrator-only any more", untrusted );
        }
        return json == null ? new ArrayList<>() : MAPPER.readValue( json, LIST );
      } );
    }

    @Override
    public void set( List<CloudConnection> connections ) {
      for ( CloudConnection c : connections ) {
        for ( String v : c.getSecrets().values() ) {
          if ( v != null && !v.isEmpty() && !CloudSecrets.isSealed( v ) ) {
            throw new IllegalStateException( "A secret of " + c.getName() + " would be saved unencrypted" );
          }
        }
      }
      asSystem( () -> {
        SecureFiles.write( repository.get(), NAME, MAPPER.writeValueAsBytes( connections ), "Change the cloud connections", null );
        return null;
      } );
    }

    private static <T> T asSystem( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( "The cloud connections could not be read or written", e );
      }
    }
  }
}
