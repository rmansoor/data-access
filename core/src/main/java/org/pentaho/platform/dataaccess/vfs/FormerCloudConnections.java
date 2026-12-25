/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.pentaho.platform.dataaccess.vfs;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnections;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * CWBA-542: the former cloud connections file ({@code /etc/datasets/secure/cloud-connections.json}, CWBA-367) after
 * the upgrade to VFS connections (CWBA-392). The upgrade copies its connections to {@code vfs-connections.json} and
 * leaves it, so that the previous version can be put back; it also keeps the encrypted secrets of connections deleted
 * since. Once the upgrade is confirmed, an administrator may remove it.
 *
 * <p>{@link #status()} says whether it is there, when it last changed, and what it holds (name, type, and whether each
 * connection is still a VFS connection; never a secret). {@link #remove()} deletes it permanently, and refuses while the
 * connections haven't been copied to {@code vfs-connections.json} (that file isn't there) or when that file can't be
 * read or trusted.
 */
public final class FormerCloudConnections {

  /** The two files, as this needs them. */
  public interface Files {
    /** When the former file last changed (epoch millis), or empty when there is none. */
    Optional<Long> formerChanged();

    /** The former file's connections. Throws when the file is there but can't be read or trusted. */
    List<CloudConnection> former();

    /** How many earlier versions of the former file the repository keeps. */
    int formerVersions();

    /** The VFS connections, or empty when {@code vfs-connections.json} isn't there. Throws when it can't be read. */
    Optional<List<VfsConnectionRecord>> current();

    /** Deletes the former file permanently (not to the trash). */
    void deleteFormer();
  }

  /** One connection of the former file: no secret, and not its settings. */
  public record Entry( String name, String type, boolean stillThere ) {
  }

  /**
   * {@code present} false: there is no former file, and nothing else is set. Otherwise its last change, its
   * connections, how many earlier versions the repository keeps, and whether it may be removed now (with the reason
   * when not).
   */
  public record Status( boolean present, Long changed, List<Entry> connections, int versions, boolean removable,
                        String refusal ) {
    static Status absent() {
      return new Status( false, null, List.of(), 0, false, null );
    }
  }

  /** Removal refused: the reason says why, for the administrator. */
  public static final class Refused extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public Refused( String message ) {
      super( message );
    }
  }

  static final String NOT_COPIED = "The connections haven't been copied to the VFS connections file yet: "
    + "open Administration > Data & pipelines > Connections once, then try again.";
  static final String UNREADABLE = "The VFS connections file can't be read, so the former file is kept: ";
  static final String FORMER_UNREADABLE = "The former file can't be read: ";

  private final Files files;

  public FormerCloudConnections( Files files ) {
    this.files = files;
  }

  public Status status() {
    Optional<Long> changed = files.formerChanged();
    if ( changed.isEmpty() ) {
      return Status.absent();
    }
    int versions = files.formerVersions();
    List<CloudConnection> former;
    try {
      former = files.former();
    } catch ( RuntimeException e ) {
      return new Status( true, changed.get(), List.of(), versions, false, FORMER_UNREADABLE + e.getMessage() );
    }
    Optional<List<VfsConnectionRecord>> current;
    try {
      current = files.current();
    } catch ( RuntimeException e ) {
      return new Status( true, changed.get(), entries( former, Set.of() ), versions, false, UNREADABLE + e.getMessage() );
    }
    if ( current.isEmpty() ) {
      return new Status( true, changed.get(), entries( former, Set.of() ), versions, false, NOT_COPIED );
    }
    Set<String> ids = new HashSet<>();
    for ( VfsConnectionRecord r : current.get() ) {
      if ( r.getId() != null ) {
        ids.add( r.getId() );
      }
    }
    return new Status( true, changed.get(), entries( former, ids ), versions, true, null );
  }

  /** Deletes the former file, after the same checks as {@link #status()}; answers what it removed. */
  public Status remove() {
    Status s = status();
    if ( !s.present() ) {
      throw new Refused( "There is no former cloud connections file" );
    }
    if ( !s.removable() ) {
      throw new Refused( s.refusal() );
    }
    files.deleteFormer();
    return s;
  }

  private static List<Entry> entries( List<CloudConnection> former, Set<String> ids ) {
    List<Entry> out = new ArrayList<>();
    for ( CloudConnection c : former ) {
      out.add( new Entry( c.getName(), c.getType(), c.getId() != null && ids.contains( c.getId() ) ) );
    }
    return out;
  }

  /** The files in the repository's secure datasets folder, read and deleted as the system. */
  public static final class InRepository implements Files {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    private RepositoryFile formerFile() {
      return repository.get().getFile( SecureFiles.FOLDER + "/" + CloudConnections.InRepository.NAME );
    }

    @Override
    public Optional<Long> formerChanged() {
      return asSystem( () -> {
        RepositoryFile f = formerFile();
        if ( f == null ) {
          return Optional.<Long>empty();
        }
        java.util.Date d = f.getLastModifiedDate() != null ? f.getLastModifiedDate() : f.getCreatedDate();
        return Optional.of( d == null ? 0L : d.getTime() );
      } );
    }

    @Override
    public List<CloudConnection> former() {
      return new CloudConnections.InRepository( repository ).get();
    }

    @Override
    public int formerVersions() {
      return asSystem( () -> {
        RepositoryFile f = formerFile();
        if ( f == null || !f.isVersioned() ) {
          return 0;
        }
        try {
          // the current version is one of them: count only the earlier ones
          return Math.max( 0, repository.get().getVersionSummaries( f.getId() ).size() - 1 );
        } catch ( RuntimeException e ) {
          return 0;
        }
      } );
    }

    @Override
    public Optional<List<VfsConnectionRecord>> current() {
      String json;
      try {
        VfsConnectionStore.Document doc = new VfsConnectionStore.SecureDocument( repository );
        json = doc.read();
      } catch ( IOException e ) {
        throw new IllegalStateException( e.getMessage(), e );
      }
      if ( json == null ) {
        return Optional.empty();
      }
      try {
        return Optional.of( MAPPER.readValue( json, VfsConnectionStore.File.class ).connections );
      } catch ( IOException e ) {
        throw new IllegalStateException( "it isn't valid JSON (" + e.getMessage() + ")", e );
      }
    }

    @Override
    public void deleteFormer() {
      asSystem( () -> SecureFiles.delete( repository.get(), CloudConnections.InRepository.NAME,
        "Remove the former cloud connections file (CWBA-542)" ) );
    }

    private static <T> T asSystem( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( e.getMessage(), e );
      }
    }
  }
}
