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

import io.github.rmansoor.vfs.Page;
import io.github.rmansoor.vfs.Scrubber;
import io.github.rmansoor.vfs.VfsClient;
import io.github.rmansoor.vfs.VfsConnection;
import io.github.rmansoor.vfs.VfsEntry;
import io.github.rmansoor.vfs.VfsException;
import io.github.rmansoor.vfs.VfsPath;
import io.github.rmansoor.vfs.VfsProvider;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.vfs.IVfsConnectionService;
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsConnectionException.Kind;
import org.pentaho.platform.api.vfs.VfsConnectionSummary;
import org.pentaho.platform.api.vfs.VfsEntryInfo;
import org.pentaho.platform.api.vfs.VfsListing;
import org.pentaho.platform.api.vfs.VfsOutputCheck;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The server's VFS connections (CWBA-392), behind the platform's {@link IVfsConnectionService}: the store, the sharing,
 * the permission checks, the use of each provider and the audit.
 *
 * <p>Every call decides on the acting user alone. Their roles are read through {@code rolesOf} <b>on every call</b>
 * (the platform's role service, never a session), the shares are read from the store on every call, and nothing is
 * cached between calls, so a removed role or share stops the very next call. A storage client is opened for each call
 * and closed after it (for {@link #read}, when the stream is closed).
 */
public final class VfsConnectionServiceImpl implements IVfsConnectionService {

  /** The audit logger: one line for each use of a connection's storage, at INFO (log4j2.xml). */
  public static final String AUDIT_LOGGER = "org.pentaho.platform.vfs.audit";
  private static final Log AUDIT = LogFactory.getLog( AUDIT_LOGGER );
  /** Writes a line to the audit logger. */
  public static final Consumer<String> AUDIT_LINES = AUDIT::info;
  private static final Log LOG = LogFactory.getLog( VfsConnectionServiceImpl.class );
  /** Folders listed for the output picker: at most this many pages of 1,000. */
  private static final int MAX_FOLDER_PAGES = 10;

  private final VfsConnectionStore store;
  private final CloudSecrets secrets;
  private final Function<String, List<String>> rolesOf;
  private final String adminRole;
  private final Function<String, Optional<VfsProvider>> providers;
  private final Consumer<String> audit;

  public VfsConnectionServiceImpl( VfsConnectionStore store, CloudSecrets secrets, Function<String, List<String>> rolesOf,
                                   String adminRole, Function<String, Optional<VfsProvider>> providers ) {
    this( store, secrets, rolesOf, adminRole, providers, AUDIT_LINES );
  }

  /** With another place for the audit lines (tests). */
  public VfsConnectionServiceImpl( VfsConnectionStore store, CloudSecrets secrets, Function<String, List<String>> rolesOf,
                                   String adminRole, Function<String, Optional<VfsProvider>> providers, Consumer<String> audit ) {
    this.store = store;
    this.secrets = secrets;
    this.rolesOf = rolesOf;
    this.adminRole = adminRole;
    this.providers = providers;
    this.audit = audit;
  }

  // ------------------------------------------------------------------------------------------------
  // Permissions

  /** The user's roles, read now. A role service that fails gives no roles: only direct shares then apply. */
  List<String> rolesNow( String user ) {
    try {
      List<String> got = rolesOf.apply( user );
      return got == null ? List.of() : got;
    } catch ( RuntimeException e ) {
      LOG.warn( "The roles of a user couldn't be read; only shares naming the user apply", e );
      return List.of();
    }
  }

  boolean isAdministrator( String user ) {
    return user != null && rolesNow( user ).contains( adminRole );
  }

  /** What {@code user} may do with {@code c}, given roles read just now. */
  Set<VfsAccess> accessFor( VfsConnectionRecord c, String user, List<String> roles ) {
    Set<VfsAccess> out = EnumSet.noneOf( VfsAccess.class );
    if ( user == null || user.isBlank() ) {
      return out;
    }
    if ( roles.contains( adminRole ) ) {
      out.add( VfsAccess.READ );
    }
    for ( VfsConnectionRecord.Share s : c.getShares() ) {
      boolean applies = VfsConnectionRecord.Share.USER.equals( s.getKind() ) ? user.equals( s.getName() )
        : VfsConnectionRecord.Share.ROLE.equals( s.getKind() ) && s.getName() != null && roles.contains( s.getName() );
      if ( applies ) {
        for ( String a : s.getAccess() ) {
          try {
            out.add( VfsAccess.valueOf( a ) );
          } catch ( IllegalArgumentException unknown ) {
            LOG.warn( "A share of a VFS connection names a permission this server doesn't know: " + clean( a ) );
          }
        }
      }
    }
    return out;
  }

  @Override
  public List<VfsConnectionSummary> usable( String actingUser, VfsAccess needs ) {
    if ( blank( actingUser ) ) {
      return List.of();
    }
    List<String> roles = rolesNow( actingUser );
    return store.get().stream().map( c -> new Object[] { c, accessFor( c, actingUser, roles ) } )
      .filter( p -> needs == null ? !( (Set<?>) p[ 1 ] ).isEmpty() : ( (Set<?>) p[ 1 ] ).contains( needs ) )
      .map( p -> summary( (VfsConnectionRecord) p[ 0 ], castAccess( p[ 1 ] ) ) )
      .sorted( ( a, b ) -> a.name().compareToIgnoreCase( b.name() ) ).collect( Collectors.toList() );
  }

  @SuppressWarnings( "unchecked" )
  private static Set<VfsAccess> castAccess( Object o ) {
    return (Set<VfsAccess>) o;
  }

  @Override
  public Optional<VfsConnectionSummary> find( String actingUser, String name ) {
    if ( blank( actingUser ) || blank( name ) ) {
      return Optional.empty();
    }
    return store.named( name ).flatMap( c -> {
      Set<VfsAccess> a = accessFor( c, actingUser, rolesNow( actingUser ) );
      return a.isEmpty() ? Optional.empty() : Optional.of( summary( c, a ) );
    } );
  }

  @Override
  public Set<VfsAccess> accessOf( String actingUser, String connectionId ) {
    if ( blank( actingUser ) || blank( connectionId ) ) {
      return Set.of();
    }
    return store.byId( connectionId ).map( c -> accessFor( c, actingUser, rolesNow( actingUser ) ) ).orElse( Set.of() );
  }

  private static VfsConnectionSummary summary( VfsConnectionRecord c, Set<VfsAccess> access ) {
    return new VfsConnectionSummary( c.getId(), c.getName(), c.getType(), access );
  }

  // ------------------------------------------------------------------------------------------------
  // Reading

  @Override
  public VfsListing list( String actingUser, String connectionId, String folder, String glob, int limit, String pageToken )
    throws VfsConnectionException {
    return use( actingUser, connectionId, VfsAccess.READ, "list", folder, folder, ( c, path ) -> {
      Page page = c.client.list( path, glob, limit, pageToken );
      List<VfsEntryInfo> entries = new ArrayList<>();
      for ( VfsEntry e : page.entries() ) {
        entries.add( info( e ) );
      }
      return new VfsListing( entries, page.nextToken() );
    } );
  }

  @Override
  public VfsEntryInfo stat( String actingUser, String connectionId, String path ) throws VfsConnectionException {
    return use( actingUser, connectionId, VfsAccess.READ, "stat", path, path, ( c, p ) -> info( c.client.stat( p ) ) );
  }

  @Override
  public boolean exists( String actingUser, String connectionId, String path ) throws VfsConnectionException {
    return use( actingUser, connectionId, VfsAccess.READ, "exists", path, path, ( c, p ) -> c.client.exists( p ) );
  }

  @Override
  public InputStream read( String actingUser, String connectionId, String file ) throws VfsConnectionException {
    Opened[] holder = new Opened[ 1 ];
    return use( actingUser, connectionId, VfsAccess.READ, "read", file, file, ( c, p ) -> {
      holder[ 0 ] = c;
      InputStream in = c.client.read( p );
      c.keepOpen = true;
      return new FilterInputStream( in ) {
        @Override
        public void close() throws IOException {
          try {
            super.close();
          } finally {
            c.close();
          }
        }
      };
    } );
  }

  // ------------------------------------------------------------------------------------------------
  // Writing

  @Override
  public VfsEntryInfo write( String actingUser, String connectionId, String file, InputStream content, long length,
                             String contentType, boolean overwrite ) throws VfsConnectionException {
    return use( actingUser, connectionId, VfsAccess.WRITE, overwrite ? "write-overwrite" : "write", file, file,
      ( c, p ) -> info( c.client.write( p, content, length, contentType, overwrite ) ) );
  }

  @Override
  public void mkdir( String actingUser, String connectionId, String folder ) throws VfsConnectionException {
    use( actingUser, connectionId, VfsAccess.WRITE, "mkdir", folder, folder, ( c, p ) -> {
      c.client.mkdir( p );
      return null;
    } );
  }

  @Override
  public void delete( String actingUser, String connectionId, String path ) throws VfsConnectionException {
    use( actingUser, connectionId, VfsAccess.WRITE, "delete", path, path, ( c, p ) -> {
      c.client.delete( p );
      return null;
    } );
  }

  // ------------------------------------------------------------------------------------------------
  // Scheduled output

  @Override
  public VfsOutputCheck checkOutput( String actingUser, String connectionId, String folder ) {
    if ( folder == null || folder.startsWith( "/" ) || VfsPath.problem( folder ) != null ) {
      return VfsOutputCheck.BAD_PATH;
    }
    VfsConnectionRecord c = blank( connectionId ) ? null : store.byId( connectionId ).orElse( null );
    if ( c == null ) {
      return VfsOutputCheck.NO_CONNECTION;
    }
    Set<VfsAccess> access = blank( actingUser ) ? Set.of() : accessFor( c, actingUser, rolesNow( actingUser ) );
    if ( access.isEmpty() ) {
      return VfsOutputCheck.NOT_SHARED;
    }
    return access.contains( VfsAccess.SCHEDULED_OUTPUT ) ? VfsOutputCheck.OK : VfsOutputCheck.OUTPUT_NOT_ALLOWED;
  }

  @Override
  public List<String> outputFolders( String actingUser, String connectionId, String folder ) throws VfsConnectionException {
    return use( actingUser, connectionId, VfsAccess.SCHEDULED_OUTPUT, "output-folders", folder, folder, ( c, p ) -> {
      List<String> out = new ArrayList<>();
      String token = null;
      for ( int pages = 0; pages < MAX_FOLDER_PAGES; pages++ ) {
        Page page = c.client.list( p, null, Page.MAX_LIMIT, token );
        for ( VfsEntry e : page.entries() ) {
          if ( e.isFolder() ) {
            out.add( e.name() );
          }
        }
        token = page.nextToken();
        if ( token == null ) {
          break;
        }
      }
      out.sort( String::compareTo );
      return out;
    } );
  }

  @Override
  public boolean outputExists( String actingUser, String connectionId, String file ) throws VfsConnectionException {
    return use( actingUser, connectionId, VfsAccess.SCHEDULED_OUTPUT, "output-exists", file, file, ( c, p ) -> c.client.exists( p ) );
  }

  @Override
  public VfsEntryInfo writeOutput( String actingUser, String connectionId, String file, InputStream content, long length,
                                   String contentType, boolean overwrite, String schedule ) throws VfsConnectionException {
    String extra = blank( schedule ) ? "" : " schedule=" + quote( schedule );
    return use( actingUser, connectionId, VfsAccess.SCHEDULED_OUTPUT, overwrite ? "output-write-overwrite" : "output-write", file, file,
      extra, ( c, p ) -> info( c.client.write( p, content, length, contentType, overwrite ) ) );
  }

  // ------------------------------------------------------------------------------------------------
  // The one way every operation runs: authorize, open, do, audit, close.

  /** What an operation does once the connection is open and the path is parsed. */
  interface Operation<T> {
    T run( Opened c, VfsPath path ) throws VfsException;
  }

  /** A connection opened for one call. */
  final class Opened implements AutoCloseable {
    final VfsConnectionRecord record;
    final Scrubber scrubber;
    VfsClient client;
    /** Set by an operation whose result still needs the client (a stream being read). */
    boolean keepOpen;

    Opened( VfsConnectionRecord record, Scrubber scrubber ) {
      this.record = record;
      this.scrubber = scrubber;
    }

    @Override
    public void close() {
      if ( client != null ) {
        client.close();
        client = null;
      }
    }
  }

  private <T> T use( String user, String id, VfsAccess needs, String op, String rawPath, String pathForCheck, Operation<T> body )
    throws VfsConnectionException {
    return use( user, id, needs, op, rawPath, pathForCheck, "", body );
  }

  private <T> T use( String user, String id, VfsAccess needs, String op, String rawPath, String pathForCheck, String extra,
                     Operation<T> body ) throws VfsConnectionException {
    VfsConnectionRecord record = null;
    Opened opened = null;
    try {
      if ( blank( user ) ) {
        throw new VfsConnectionException( Kind.FORBIDDEN, "No user is acting for this call" );
      }
      record = blank( id ) ? null : store.byId( id ).orElse( null );
      Set<VfsAccess> access = record == null ? Set.of() : accessFor( record, user, rolesNow( user ) );
      if ( access.isEmpty() ) {
        // one answer whether it doesn't exist or isn't shared (CWBA-422); the audit line says which
        extra = extra + ( record == null ? " reason=no-such-connection" : " reason=not-shared" );
        throw new VfsConnectionException( Kind.FORBIDDEN, ConnectionRefusal.byId() );
      }
      if ( !access.contains( needs ) ) {
        throw new VfsConnectionException( Kind.FORBIDDEN, "The VFS connection \"" + record.getName() + "\" isn't shared with you"
          + ( access.isEmpty() ? "" : " for " + needs.name().toLowerCase( java.util.Locale.ROOT ).replace( '_', ' ' ) )
          + "; an administrator shares it (Administration › VFS connections)" );
      }
      VfsPath path;
      try {
        path = VfsPath.of( rawPath == null ? "" : rawPath );
      } catch ( VfsException.InvalidPath e ) {
        throw new VfsConnectionException( Kind.INVALID_PATH, e.getMessage() );
      }
      opened = open( record );
      T result = body.run( opened, path );
      record( user, record, id, op, rawPath, "ok", extra );
      return result;
    } catch ( VfsConnectionException e ) {
      record( user, record, id, op, rawPath, "refused " + e.getKind(), extra );
      throw e;
    } catch ( VfsException e ) {
      VfsConnectionException mapped = map( e, opened == null ? Scrubber.NONE : opened.scrubber );
      record( user, record, id, op, rawPath, "failed " + mapped.getKind(), extra );
      throw mapped;
    } catch ( RuntimeException e ) {
      String why = ( opened == null ? Scrubber.NONE : opened.scrubber ).describe( e );
      record( user, record, id, op, rawPath, "failed " + Kind.UNAVAILABLE, extra );
      throw new VfsConnectionException( Kind.UNAVAILABLE, why );
    } finally {
      if ( opened != null && !opened.keepOpen ) {
        opened.close();
      }
    }
  }

  /**
   * The connection's secrets in clear (only for this call), its provider and an open client. Fails with
   * {@code SECRETS_UNREADABLE} when this server can't decrypt them and {@code UNSUPPORTED} when it has no provider, or when
   * it would sign in with this server's identity at an endpoint that isn't the vendor's ({@link VfsAddress}).
   */
  Opened open( VfsConnectionRecord record ) throws VfsConnectionException, VfsException.InvalidPath {
    Optional<VfsProvider> found = providers.apply( record.getType() );
    String identityProblem = found.map( p -> VfsAddress.serverIdentityProblem( p, record.getSettings() ) ).orElse( null );
    if ( identityProblem != null ) {
      throw new VfsConnectionException( Kind.UNSUPPORTED, "The VFS connection \"" + record.getName() + "\" can't be used: its endpoint "
        + identityProblem + " (Administration › VFS connections)" );
    }
    Map<String, String> clear = unsealAll( record );
    Opened opened = new Opened( record, Scrubber.of( clear ) );
    VfsProvider provider = found.orElseThrow( () -> new VfsConnectionException( Kind.UNSUPPORTED,
      "This server has no storage provider for connections of type \"" + clean( record.getType() ) + "\"" ) );
    try {
      opened.client = provider.open( toVfs( record ), clear );
    } catch ( VfsException e ) {
      throw map( e, opened.scrubber ); // before the caller has a scrubber: a provider may put the secret in its message
    } catch ( RuntimeException e ) {
      throw new VfsConnectionException( Kind.UNAVAILABLE, opened.scrubber.describe( e ) );
    }
    return opened;
  }

  /** Every secret of the record, decrypted. Never logged, returned or kept. */
  Map<String, String> unsealAll( VfsConnectionRecord record ) throws VfsConnectionException {
    Map<String, String> clear = new LinkedHashMap<>();
    for ( Map.Entry<String, String> e : record.getSecrets().entrySet() ) {
      try {
        clear.put( e.getKey(), secrets.unseal( e.getValue(), context( record.getId(), e.getKey() ) ) );
      } catch ( CloudSecrets.Unreadable u ) {
        throw new VfsConnectionException( Kind.SECRETS_UNREADABLE, "The VFS connection \"" + record.getName() + "\" can't be used: "
          + u.getMessage() + " (Administration › VFS connections)" );
      }
    }
    return clear;
  }

  /**
   * What each secret is bound to when encrypted. It keeps the name of the former cloud connections ("cloud-connection/"),
   * so that migrated secrets decrypt as they are and a rollback to the former version still reads them.
   */
  static String context( String connectionId, String field ) {
    return "cloud-connection/" + connectionId + "/" + field;
  }

  /** The library's view of a stored connection: the authentication method and console-only settings move out of the settings. */
  static VfsConnection toVfs( VfsConnectionRecord r ) throws VfsException.InvalidPath {
    Map<String, String> settings = new LinkedHashMap<>( r.getSettings() );
    String auth = settings.remove( "auth" );
    settings.remove( "preset" );
    VfsPath prefix = VfsPath.of( r.getPrefix() == null ? "" : r.getPrefix() );
    return new VfsConnection( r.getType(), r.getName(), r.getContainer() == null ? "" : r.getContainer(), prefix,
      auth == null || auth.isBlank() ? null : auth, settings );
  }

  static VfsConnectionException map( VfsException e, Scrubber scrubber ) {
    String message = scrubber.scrub( e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage() );
    if ( e instanceof VfsException.NotFound n && n.missing() == VfsException.NotFound.Missing.CONTAINER ) {
      return new VfsMissing( VfsMissing.What.CONTAINER, message );
    }
    Kind kind;
    if ( e instanceof VfsException.NotFound ) {
      kind = Kind.NOT_FOUND;
    } else if ( e instanceof VfsException.AlreadyExists ) {
      kind = Kind.ALREADY_EXISTS;
    } else if ( e instanceof VfsException.AccessDenied ) {
      kind = Kind.STORAGE_DENIED;
    } else if ( e instanceof VfsException.Unsupported ) {
      kind = Kind.UNSUPPORTED;
    } else if ( e instanceof VfsException.InvalidPath ) {
      kind = Kind.INVALID_PATH;
    } else if ( e instanceof VfsException.NotEmpty ) {
      kind = Kind.NOT_EMPTY;
    } else {
      kind = Kind.UNAVAILABLE;
    }
    return new VfsConnectionException( kind, message );
  }

  private static VfsEntryInfo info( VfsEntry e ) {
    return new VfsEntryInfo( e.path().toString(), e.name(), e.isFolder(), e.size(), e.modified() );
  }

  // ------------------------------------------------------------------------------------------------
  // Audit: one line for each use, allowed or refused. Never a secret or content.

  /** The audit line of a use that a caller's own check refused, so it never reached an operation here. */
  public void refused( String user, String id, String name, String op, String path, Kind kind ) {
    VfsConnectionRecord c = blank( id ) ? null : store.byId( id ).orElse( null );
    if ( c == null && !blank( name ) ) {
      audit.accept( "vfs " + op + " by=" + quote( user ) + " id=" + ( blank( id ) ? "-" : quote( id ) ) + " name=" + quote( name ) + " path="
        + quote( path == null ? "" : path ) + " result=refused " + kind );
    } else {
      record( user, c, id, op, path, "refused " + kind, "" );
    }
  }

  private void record( String user, VfsConnectionRecord c, String id, String op, String path, String result, String extra ) {
    audit.accept( "vfs " + op + " by=" + quote( user ) + " id=" + ( c == null ? ( blank( id ) ? "-" : quote( id ) ) : quote( c.getId() ) ) + " name="
      + ( c == null ? "-" : quote( c.getName() ) ) + " path=" + quote( path == null ? "" : path ) + extra + " result=" + result );
  }

  private static boolean blank( String s ) {
    return s == null || s.isBlank();
  }

  /** A value for a log line: quoted, with control characters and quotes replaced, so a name can't forge another line. */
  static String quote( String s ) {
    return "\"" + clean( s ) + "\"";
  }

  static String clean( String s ) {
    if ( s == null ) {
      return "";
    }
    String t = s.length() > 300 ? s.substring( 0, 300 ) + "…" : s;
    StringBuilder b = new StringBuilder();
    for ( char ch : t.toCharArray() ) {
      b.append( Character.isISOControl( ch ) || ch == '"' ? '?' : ch );
    }
    return b.toString();
  }
}
