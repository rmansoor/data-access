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
package org.pentaho.platform.dataaccess.dataset.source;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Which of the server's VFS connections datasets may read, and under which folder of each (review of #30). PDI's
 * named connections are server-wide and often set up for ETL (a raw-data or finance bucket): without this, anyone who
 * manages datasets could list and load any file any of them reaches. Chosen by administrators; none until they do.
 */
public final class FileConnectionAccess {

  /** A connection datasets may use; with a root, only folders under it. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class Allowed {
    private String name;
    private String root;

    public Allowed() {
    }

    public Allowed( String name, String root ) {
      this.name = name;
      this.root = root;
    }

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }

    /** A folder such as {@code sales/exports}; null or blank for the whole connection. */
    public String getRoot() {
      return root;
    }

    public void setRoot( String root ) {
      this.root = root;
    }
  }

  public interface Store {
    List<Allowed> get();

    void set( List<Allowed> allowed );
  }

  public static final class InMemory implements Store {
    private List<Allowed> allowed = new ArrayList<>();

    public InMemory() {
    }

    public InMemory( List<Allowed> allowed ) {
      this.allowed = new ArrayList<>( allowed );
    }

    @Override
    public synchronized List<Allowed> get() {
      return new ArrayList<>( allowed );
    }

    @Override
    public synchronized void set( List<Allowed> allowed ) {
      this.allowed = new ArrayList<>( allowed );
    }
  }

  /** In {@code /etc/datasets/secure/file-connections.json}: administrator-only, checked before use. */
  public static final class InRepository implements Store {
    static final String NAME = "file-connections.json";
    private static final TypeReference<List<Allowed>> LIST = new TypeReference<>() {
    };
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public List<Allowed> get() {
      try {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          String json;
          try {
            json = SecureFiles.read( repository.get(), NAME, null );
          } catch ( IllegalStateException untrusted ) {
            return new ArrayList<>(); // none allowed until an administrator saves the list again
          }
          return json == null ? new ArrayList<>() : MAPPER.readValue( json, LIST );
        } );
      } catch ( Exception e ) {
        throw new IllegalStateException( "Which file connections datasets may use couldn't be read", e );
      }
    }

    @Override
    public void set( List<Allowed> allowed ) {
      try {
        SecurityHelper.getInstance().runAsSystem( () -> {
          SecureFiles.write( repository.get(), NAME, MAPPER.writeValueAsBytes( allowed ), "Choose the file connections datasets may use", null );
          return null;
        } );
      } catch ( Exception e ) {
        throw new IllegalStateException( "Which file connections datasets may use couldn't be saved", e );
      }
    }
  }

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private FileConnectionAccess() {
  }

  /** The entry allowing a connection, if any (names compare exactly, as PDI's do). */
  public static Optional<Allowed> find( List<Allowed> allowed, String connection ) {
    return allowed.stream().filter( a -> a.getName() != null && a.getName().equals( connection ) ).findFirst();
  }

  /** A folder as compared: forward slashes, no leading, trailing or doubled ones. */
  public static String normalise( String folder ) {
    if ( folder == null ) {
      return "";
    }
    return folder.trim().replace( '\\', '/' ).replaceAll( "/+", "/" ).replaceAll( "^/|/$", "" );
  }

  /** Whether {@code folder} is {@code root} or under it ({@code root} blank: anywhere). Neither may climb ({@code ..}). */
  public static boolean within( String root, String folder ) {
    if ( RemoteFiles.climbs( folder ) || RemoteFiles.climbs( root ) ) {
      return false;
    }
    String r = normalise( root );
    String f = normalise( folder );
    return r.isEmpty() || f.equals( r ) || f.startsWith( r + "/" );
  }
}
