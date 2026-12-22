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

import org.pentaho.platform.api.vfs.IVfsConnectionService;
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsConnectionException.Kind;
import org.pentaho.platform.api.vfs.VfsConnectionSummary;
import org.pentaho.platform.api.vfs.VfsEntryInfo;
import org.pentaho.platform.api.vfs.VfsListing;
import org.pentaho.platform.api.vfs.VfsOutputCheck;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A stand-in for the platform's VFS connections service (the helix-cloud-storage plugin since CWBA-573), for the
 * dataset tests: the connections in a {@link VfsConnectionStore}, shared as their records say (administrators read every
 * one), and their files in memory, under {@code <container>/<prefix>/}. Only what datasets use is here: finding,
 * listing and reading. A connection that isn't there is refused as one that isn't shared (CWBA-422).
 */
public final class FakeVfsService implements IVfsConnectionService {
  /** The files, by {@code <container>/<prefix>/<path>}. */
  public final Map<String, byte[]> objects = new LinkedHashMap<>();
  public final Map<String, Instant> modified = new HashMap<>();
  /** When set, every listing fails with it. */
  public VfsConnectionException listFailure;

  private final VfsConnectionStore store;
  private final Function<String, List<String>> rolesOf;
  private final String adminRole;

  public FakeVfsService( VfsConnectionStore store, Function<String, List<String>> rolesOf, String adminRole ) {
    this.store = store;
    this.rolesOf = rolesOf;
    this.adminRole = adminRole;
  }

  private Set<VfsAccess> access( String user, VfsConnectionRecord c ) {
    List<String> roles = rolesOf.apply( user );
    Set<VfsAccess> out = EnumSet.noneOf( VfsAccess.class );
    for ( VfsConnectionRecord.Share s : c.getShares() ) {
      boolean mine = VfsConnectionRecord.Share.USER.equals( s.getKind() ) ? s.getName().equals( user ) : roles.contains( s.getName() );
      if ( mine ) {
        s.getAccess().forEach( a -> out.add( VfsAccess.valueOf( a ) ) );
      }
    }
    if ( roles.contains( adminRole ) ) {
      out.add( VfsAccess.READ );
    }
    return out;
  }

  private VfsConnectionSummary summary( String user, VfsConnectionRecord c ) {
    return new VfsConnectionSummary( c.getId(), c.getName(), c.getType(), access( user, c ) );
  }

  @Override
  public List<VfsConnectionSummary> usable( String actingUser, VfsAccess needs ) {
    return store.get().stream().map( c -> summary( actingUser, c ) )
      .filter( s -> !s.access().isEmpty() && ( needs == null || s.access().contains( needs ) ) )
      .sorted( Comparator.comparing( VfsConnectionSummary::name, String.CASE_INSENSITIVE_ORDER ) ).collect( Collectors.toList() );
  }

  @Override
  public Optional<VfsConnectionSummary> find( String actingUser, String name ) {
    return store.named( name ).map( c -> summary( actingUser, c ) ).filter( s -> !s.access().isEmpty() );
  }

  @Override
  public Set<VfsAccess> accessOf( String actingUser, String connectionId ) {
    return store.byId( connectionId ).map( c -> access( actingUser, c ) ).orElse( Set.of() );
  }

  private String root( String connectionId, String actingUser, VfsAccess needs ) throws VfsConnectionException {
    VfsConnectionRecord c = store.byId( connectionId ).orElse( null );
    if ( c == null || !access( actingUser, c ).contains( needs ) ) {
      throw new VfsConnectionException( Kind.FORBIDDEN, "There is no connection with this id that you may use" );
    }
    return join( c.getContainer(), c.getPrefix() );
  }

  private static String join( String... parts ) {
    return java.util.Arrays.stream( parts ).filter( p -> p != null && !p.isEmpty() ).collect( Collectors.joining( "/" ) );
  }

  @Override
  public VfsListing list( String actingUser, String connectionId, String folder, String glob, int limit, String pageToken )
    throws VfsConnectionException {
    String under = join( root( connectionId, actingUser, VfsAccess.READ ), folder ) + "/";
    if ( listFailure != null ) {
      throw listFailure;
    }
    List<VfsEntryInfo> out = new ArrayList<>();
    List<String> folders = new ArrayList<>();
    for ( Map.Entry<String, byte[]> e : objects.entrySet() ) {
      if ( e.getKey().startsWith( under ) ) {
        String rest = e.getKey().substring( under.length() );
        int slash = rest.indexOf( '/' );
        if ( slash < 0 ) {
          out.add( new VfsEntryInfo( join( folder, rest ), rest, false, e.getValue().length, modified.getOrDefault( e.getKey(), Instant.EPOCH ) ) );
        } else if ( !folders.contains( rest.substring( 0, slash ) ) ) {
          folders.add( rest.substring( 0, slash ) );
          out.add( new VfsEntryInfo( join( folder, rest.substring( 0, slash ) ), rest.substring( 0, slash ), true, 0, null ) );
        }
      }
    }
    return new VfsListing( out, null );
  }

  @Override
  public InputStream read( String actingUser, String connectionId, String file ) throws VfsConnectionException {
    byte[] b = objects.get( join( root( connectionId, actingUser, VfsAccess.READ ), file ) );
    if ( b == null ) {
      throw new VfsConnectionException( Kind.NOT_FOUND, "There is no file " + file );
    }
    return new ByteArrayInputStream( b );
  }

  @Override
  public VfsEntryInfo stat( String actingUser, String connectionId, String path ) {
    throw new UnsupportedOperationException();
  }

  @Override
  public boolean exists( String actingUser, String connectionId, String path ) {
    throw new UnsupportedOperationException();
  }

  @Override
  public VfsEntryInfo write( String actingUser, String connectionId, String file, InputStream content, long length, String contentType,
                             boolean overwrite ) {
    throw new UnsupportedOperationException( "datasets never write through a VFS connection" );
  }

  @Override
  public void mkdir( String actingUser, String connectionId, String folder ) {
    throw new UnsupportedOperationException();
  }

  @Override
  public void delete( String actingUser, String connectionId, String path ) {
    throw new UnsupportedOperationException();
  }

  @Override
  public VfsOutputCheck checkOutput( String actingUser, String connectionId, String folder ) {
    throw new UnsupportedOperationException( "scheduled output is the cloud storage plugin's" );
  }

  @Override
  public List<String> outputFolders( String actingUser, String connectionId, String folder ) {
    throw new UnsupportedOperationException();
  }

  @Override
  public boolean outputExists( String actingUser, String connectionId, String file ) {
    throw new UnsupportedOperationException();
  }

  @Override
  public VfsEntryInfo writeOutput( String actingUser, String connectionId, String file, InputStream content, long length, String contentType,
                                   boolean overwrite, String schedule ) {
    throw new UnsupportedOperationException();
  }
}
