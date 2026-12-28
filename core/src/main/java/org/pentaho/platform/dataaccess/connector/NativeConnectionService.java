/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.connector;

import io.github.rmansoor.vfs.Scrubber;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.helix.connector.spi.ConnectionSettings;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

/**
 * Native connector connections (CWBA-717): administrators with both Manage Data Sources and Create Content make, test,
 * share and delete them; dataset authors use the ones shared with them, for Read or Write.
 *
 * <p>Secrets are write-only: sent in {@code secrets}, sealed with the server's key ({@link CloudSecrets}), never
 * answered (each shows only whether one is saved), never logged. One left out keeps the saved value while the settings
 * stay the same; "" removes it. When any setting changes (a host, an account or an endpoint can be any of them), every
 * saved secret must be sent again, so a saved secret can't be sent somewhere new.
 *
 * <p>Every use goes through {@link #use}: it checks the caller's access with roles read now, opens a session with the
 * secrets in clear for that call only, and turns every connector error into a short message with the secrets masked.
 */
public class NativeConnectionService {

  private static final Log LOG = LogFactory.getLog( NativeConnectionService.class );
  static final String NAME_RULE = "[A-Za-z0-9][A-Za-z0-9 _.-]{0,63}";
  static final int MAX_SHARES = 200;
  static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes( 5 );
  static final Duration TEST_TIMEOUT = Duration.ofSeconds( 15 );
  /** The answer for a connection that isn't there or isn't shared: one answer for both. */
  static final String NOT_SHARED = "There is no connector connection by that name shared with you";

  public enum Access { READ, WRITE }

  /** One change at a time across every request's service. */
  private static final Object CHANGE_LOCK = new Object();

  private final NativeConnectionStore store;
  private final CloudSecrets secrets;
  private final NativeConnectors connectors;
  private final BooleanSupplier mayManage;
  private final Supplier<String> currentUser;
  private final Function<String, List<String>> rolesOf;
  private final String adminRole;
  private final Consumer<String> audit;
  private final Clock clock;
  private Function<String, List<String>> usage = name -> List.of();

  public NativeConnectionService( NativeConnectionStore store, CloudSecrets secrets, NativeConnectors connectors,
                                  BooleanSupplier mayManage, Supplier<String> currentUser,
                                  Function<String, List<String>> rolesOf, String adminRole, Consumer<String> audit,
                                  Clock clock ) {
    this.store = store;
    this.secrets = secrets;
    this.connectors = connectors;
    this.mayManage = mayManage;
    this.currentUser = currentUser;
    this.rolesOf = rolesOf;
    this.adminRole = adminRole;
    this.audit = audit;
    this.clock = clock;
  }

  /** The server's VFS connections (CWBA-652), for connectors with a vfs-connection setting; null when there are none. */
  private Supplier<org.pentaho.platform.api.vfs.IVfsConnectionService> vfs = NativeConnectionService::platformVfs;

  static org.pentaho.platform.api.vfs.IVfsConnectionService platformVfs() {
    try {
      return org.pentaho.platform.engine.core.system.PentahoSystem.get( org.pentaho.platform.api.vfs.IVfsConnectionService.class );
    } catch ( RuntimeException | LinkageError e ) {
      return null;
    }
  }

  /** Where the VFS connections come from (tests). */
  public NativeConnectionService withVfs( Supplier<org.pentaho.platform.api.vfs.IVfsConnectionService> vfs ) {
    this.vfs = vfs;
    return this;
  }

  /** The names of the datasets that read from a connection, by its name (CWBA-627); none by default. */
  public NativeConnectionService withUsage( Function<String, List<String>> usage ) {
    this.usage = usage;
    return this;
  }

  // ---- views ---------------------------------------------------------------------------------------------------------

  public static class ShareView {
    public String kind;
    public String name;
    public Set<String> access = new TreeSet<>();

    public ShareView() {
    }

    ShareView( String kind, String name, Set<String> access ) {
      this.kind = kind;
      this.name = name;
      this.access = new TreeSet<>( access );
    }
  }

  /** A connection as an administrator sends it. */
  public static class Request {
    public String name;
    public String connector;
    public Map<String, String> settings = new LinkedHashMap<>();
    /** A secret left out or null keeps the saved value while the settings stay the same; "" removes it. */
    public Map<String, String> secrets = new LinkedHashMap<>();
    public List<ShareView> shares;
    /** Whether workers and the designer may use it; left out keeps the saved choice (on for a new connection). */
    public Boolean usableByWorkers;
    /**
     * CWBA-1055: the longest a call may take, 1 to 3600 s, only ever shorter than the connector's limit; left out keeps
     * the saved value, 0 goes back to the connector's limit.
     */
    public Integer timeoutSeconds;
  }

  /** A connection as administrators see it: never a secret, only whether each is saved. */
  public static final class View {
    public final String id;
    public final String name;
    public final String connector;
    public final boolean installed;
    public final Map<String, String> settings;
    public final Map<String, Boolean> secrets;
    public final List<ShareView> shares;
    public final boolean usableByWorkers;
    /** Shorter than the connector's limit, in seconds; null for the connector's limit. */
    public final Integer timeoutSeconds;
    public final String createdBy;
    public final String created;
    public final String changedBy;
    public final String changed;

    View( NativeConnectionRecord c, boolean installed ) {
      this.id = c.id;
      this.name = c.name;
      this.connector = c.connector;
      this.installed = installed;
      this.settings = new LinkedHashMap<>( c.settings );
      Map<String, Boolean> s = new LinkedHashMap<>();
      c.secrets.forEach( ( k, v ) -> s.put( k, v != null && !v.isEmpty() ) );
      this.secrets = s;
      List<ShareView> sh = new ArrayList<>();
      c.shares.forEach( x -> sh.add( new ShareView( x.kind, x.name, x.access ) ) );
      this.shares = sh;
      this.usableByWorkers = c.usableByWorkers == null || c.usableByWorkers;
      this.timeoutSeconds = c.timeoutSeconds;
      this.createdBy = c.createdBy;
      this.created = c.created;
      this.changedBy = c.changedBy;
      this.changed = c.changed;
    }
  }

  /** A connection as a dataset author sees it: its name, connector and what they may do. */
  public record Summary( String id, String name, String connector, Set<Access> access ) { }

  // ---- administration ------------------------------------------------------------------------------------------------

  private void requireManage( String action ) {
    if ( !mayManage.getAsBoolean() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only users who may manage data sources and create content can "
        + action + " connector connections" );
    }
  }

  public List<View> list() {
    requireManage( "see" );
    return stored( false ).stream().sorted( Comparator.comparing( c -> c.name.toLowerCase( Locale.ROOT ) ) )
      .map( this::view ).toList();
  }

  public View get( String id ) {
    requireManage( "see" );
    return view( byId( id ) );
  }

  public View create( Request r ) {
    requireManage( "make" );
    synchronized ( CHANGE_LOCK ) {
      List<NativeConnectionRecord> all = stored( true );
      NativeConnectionRecord c = new NativeConnectionRecord();
      c.id = UUID.randomUUID().toString();
      apply( c, r, all, true );
      c.createdBy = currentUser.get();
      c.created = Instant.now( clock ).toString();
      all.add( c );
      store.set( all );
      audit( "create", c, "ok" );
      return view( c );
    }
  }

  public View update( String id, Request r ) {
    requireManage( "change" );
    synchronized ( CHANGE_LOCK ) {
      List<NativeConnectionRecord> all = stored( true );
      NativeConnectionRecord c = all.stream().filter( x -> x.id.equals( id ) ).findFirst()
        .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "There is no connector connection " + id ) );
      if ( r.name != null && !r.name.trim().equalsIgnoreCase( c.name ) && !usage.apply( c.name ).isEmpty() ) {
        throw new DatasetApiException( Code.CONFLICT, "The connection \"" + c.name + "\" can't be renamed while datasets "
          + "read from it: " + String.join( ", ", usage.apply( c.name ) ) );
      }
      apply( c, r, all, false );
      c.changedBy = currentUser.get();
      c.changed = Instant.now( clock ).toString();
      store.set( all );
      audit( "update", c, "ok" );
      return view( c );
    }
  }

  public void delete( String id, boolean confirm ) {
    requireManage( "delete" );
    synchronized ( CHANGE_LOCK ) {
      List<NativeConnectionRecord> all = stored( true );
      NativeConnectionRecord c = all.stream().filter( x -> x.id.equals( id ) ).findFirst()
        .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "There is no connector connection " + id ) );
      List<String> used = usage.apply( c.name );
      if ( !used.isEmpty() && !confirm ) {
        throw new DatasetApiException( Code.IN_USE, "Datasets read from \"" + c.name + "\": " + String.join( ", ", used ) );
      }
      all.remove( c );
      store.set( all );
      audit( "delete", c, "ok" );
    }
  }

  /**
   * Tests settings without saving anything: a request (with {@code id}, a saved connection whose secrets fill those
   * left out while the settings stay the same), or only {@code id}. Answers null when it works, else a short reason
   * with no secret in it.
   */
  public String test( String id, Request r ) {
    requireManage( "test" );
    NativeConnectionRecord c = id == null ? new NativeConnectionRecord() : byId( id ).copy();
    if ( c.id == null ) {
      c.id = "test-" + UUID.randomUUID();
    }
    if ( r != null ) {
      apply( c, r, List.of(), id == null );
    }
    try {
      return use( c, "test", TEST_TIMEOUT, currentUser.get(), session -> {
        session.test();
        return null;
      } );
    } catch ( DatasetApiException e ) {
      return e.getMessage();
    }
  }

  /**
   * CWBA-1055: runs {@code work} on a connection that isn't saved, as the caller, who must manage connections; for a
   * move's dry run, which reads through the connection it would create. Nothing is stored; failures come back with the
   * secrets masked, as for {@link #use}.
   */
  public <T> T trial( Request r, String op, Work<T> work ) {
    requireManage( "try" );
    NativeConnectionRecord c = new NativeConnectionRecord();
    c.id = "trial-" + UUID.randomUUID();
    apply( c, r, List.of(), true );
    return use( c, op, null, currentUser.get(), work );
  }

  // ---- use -----------------------------------------------------------------------------------------------------------

  /** The connections shared with {@code user} that grant {@code needs} (any access when null), by name. */
  public List<Summary> usable( String user, Access needs ) {
    if ( blank( user ) ) {
      return List.of();
    }
    List<String> roles = rolesNow( user );
    List<Summary> out = new ArrayList<>();
    for ( NativeConnectionRecord c : store.get() ) {
      Set<Access> a = accessFor( c, user, roles );
      if ( needs == null ? !a.isEmpty() : a.contains( needs ) ) {
        out.add( new Summary( c.id, c.name, c.connector, a ) );
      }
    }
    out.sort( Comparator.comparing( s -> s.name().toLowerCase( Locale.ROOT ) ) );
    return out;
  }

  /**
   * The connection named {@code name}, when {@code user} may use it for {@code needs}, checked with roles read now.
   * Refuses (403) with one answer whether it doesn't exist or isn't shared.
   */
  public Summary check( String user, String name, Access needs ) {
    NativeConnectionRecord c = blank( user ) || blank( name ) ? null : store.named( name ).orElse( null );
    Set<Access> a = c == null ? Set.of() : accessFor( c, user, rolesNow( user ) );
    if ( !a.contains( needs ) ) {
      audit.accept( "user=" + clean( user ) + " connection=" + clean( name ) + " op=check-" + needs.name().toLowerCase(
        Locale.ROOT ) + " result=refused " + ( c == null ? "no-such-connection" : "not-shared" ) );
      throw new DatasetApiException( Code.FORBIDDEN, NOT_SHARED );
    }
    return new Summary( c.id, c.name, c.connector, a );
  }

  /** The setting {@link #forStep} adds for the server's "Usable by workers" check (as for JDBC connections). */
  public static final String USABLE_BY_WORKERS = "HELIX_USABLE_BY_WORKERS";

  /**
   * A connection as its connector opens it, in clear, for a "Connector input" or "Connector output" step that runs
   * outside this plugin (CWBA-624e): in Kettle inside the server, in the PDI designer, on a Tray or Carte worker.
   * Empty when {@code user} may not use it for {@code needs} (or it isn't there), with the same audit line as
   * {@link #check}. The answer is never kept; the audit line names no value.
   */
  public Optional<Opened> forStep( String user, String name, Access needs ) {
    Summary s;
    try {
      s = check( user, name, needs );
    } catch ( DatasetApiException e ) {
      return Optional.empty();
    }
    NativeConnectionRecord c = store.byId( s.id() ).orElse( null );
    if ( c == null ) {
      return Optional.empty();
    }
    Map<String, String> clear = unsealAll( c );
    audit.accept( "user=" + clean( user ) + " connection=" + clean( c.name ) + " op=step-" + needs.name().toLowerCase(
      Locale.ROOT ) + " result=ok" );
    Map<String, String> settings = new LinkedHashMap<>( c.settings == null ? Map.of() : c.settings );
    settings.values().removeIf( Objects::isNull );
    // how the server learns the "Usable by workers" choice; it takes the setting out before passing anything on
    settings.put( USABLE_BY_WORKERS, c.usableByWorkers == null || c.usableByWorkers ? "Y" : "N" );
    clear.values().removeIf( Objects::isNull );
    return Optional.of( new Opened( c.connector, settings, clear ) );
  }

  /** A connection's connector, settings and secrets in clear. {@link #toString()} names no value. */
  public record Opened( String connector, Map<String, String> settings, Map<String, String> secrets ) {
    public Opened {
      settings = Map.copyOf( settings );
      secrets = Map.copyOf( secrets );
    }

    @Override
    public String toString() {
      return "Opened[" + connector + ", settings=" + new TreeSet<>( settings.keySet() ) + ", secrets="
        + new TreeSet<>( secrets.keySet() ) + "]";
    }
  }

  /** The installed connector's descriptor, by its id: what it declares it can do. */
  public Optional<ConnectorDescriptor> descriptor( String connectorId ) {
    return connectors.find( connectorId ).map( NativeConnectors.Found::descriptor );
  }

  /** What runs with an open session. */
  @FunctionalInterface
  public interface Work<T> {
    T run( ConnectorSession session );
  }

  /**
   * Runs {@code work} on the connection named {@code name} as {@code user}, after {@link #check}: the session is opened
   * with the secrets in clear for this call only and closed after it. Every failure becomes a SOURCE_FAILED with a
   * short message, the connection's secrets masked; the audit line has no value.
   */
  public <T> T use( String user, String name, Access needs, String op, Work<T> work ) {
    Summary s = check( user, name, needs );
    NativeConnectionRecord c = store.byId( s.id() ).orElseThrow( () -> new DatasetApiException( Code.FORBIDDEN,
      NOT_SHARED ) );
    try {
      T out = use( c, op, null, user, work );
      audit.accept( "user=" + clean( user ) + " connection=" + clean( c.name ) + " op=" + op + " result=ok" );
      return out;
    } catch ( DatasetApiException e ) {
      audit.accept( "user=" + clean( user ) + " connection=" + clean( c.name ) + " op=" + op + " result=failed" );
      throw e;
    }
  }

  private <T> T use( NativeConnectionRecord c, String op, Duration timeout, String user, Work<T> work ) {
    NativeConnectors.Found found = connectors.find( c.connector ).orElseThrow( () -> new DatasetApiException(
      Code.SOURCE_FAILED, "The connector \"" + clean( c.connector ) + "\" of the connection \"" + c.name
      + "\" isn't installed" ) );
    Map<String, String> clear = unsealAll( c );
    Scrubber scrubber = Scrubber.of( clear );
    Duration t = timeout != null ? timeout : timeout( found.descriptor(), c );
    ClassLoader before = Thread.currentThread().getContextClassLoader();
    Thread.currentThread().setContextClassLoader( found.source().getClass().getClassLoader() );
    ConnectorContext context = files( found.descriptor(), c, user ).map( f -> ConnectorContext.of( t, f ) )
      .orElse( ConnectorContext.of( t ) );
    try ( ConnectorSession session = found.source().open( new ConnectionSettings( c.settings ),
      name -> clear.get( name ), context ) ) {
      return work.run( session );
    } catch ( DatasetApiException e ) {
      throw new DatasetApiException( e.getCode(), e.getPath(), scrubber.scrub( e.getMessage() ), e.getProblems(), null );
    } catch ( ConnectorException e ) {
      String why = scrubber.scrub( e.getMessage() == null ? e.reason().name() : e.getMessage() );
      LOG.warn( "Connector connection \"" + c.name + "\" " + op + " failed (" + e.reason() + "): " + why );
      throw new DatasetApiException( Code.SOURCE_FAILED, "The connection \"" + c.name + "\" failed: " + why );
    } catch ( RuntimeException | LinkageError e ) {
      String why = scrubber.describe( e );
      LOG.warn( "Connector connection \"" + c.name + "\" " + op + " failed: " + why );
      throw new DatasetApiException( Code.SOURCE_FAILED, "The connection \"" + c.name + "\" failed: " + why );
    } finally {
      Thread.currentThread().setContextClassLoader( before );
    }
  }

  /**
   * CWBA-652: the files of the one VFS connection the connection's vfs-connection setting names, as {@code user} (the
   * caller; for a scheduled run, the schedule's owner, as whom the run's session is). Bound here: the connector can't
   * name another connection or user. Empty when the connector has no such setting, it's empty, or the server has no
   * VFS connections.
   */
  java.util.Optional<org.pentaho.helix.connector.spi.ConnectorFiles> files( ConnectorDescriptor d, NativeConnectionRecord c,
                                                                            String user ) {
    java.util.Optional<ConnectorDescriptor.Property> p = d.properties().stream()
      .filter( x -> x.type() == ConnectorDescriptor.PropertyType.VFS_CONNECTION ).findFirst();
    String id = p.map( x -> c.settings == null ? null : c.settings.get( x.name() ) ).orElse( null );
    if ( id == null || id.isBlank() || user == null ) {
      return java.util.Optional.empty();
    }
    org.pentaho.platform.api.vfs.IVfsConnectionService service = vfs.get();
    if ( service == null ) {
      return java.util.Optional.empty();
    }
    String name = service.usable( user, null ).stream().filter( s -> s.id().equals( id ) )
      .map( org.pentaho.platform.api.vfs.VfsConnectionSummary::name ).findFirst().orElse( id );
    return java.util.Optional.of( new VfsConnectorFiles( service, user, id, name ) );
  }

  /** The connector's limit, or the connection's own when that is shorter (CWBA-1055). */
  static Duration timeout( ConnectorDescriptor d, NativeConnectionRecord c ) {
    Integer s = d.limits() == null ? null : d.limits().queryTimeoutSeconds();
    Duration connector = s == null || s <= 0 ? DEFAULT_TIMEOUT : Duration.ofSeconds( s );
    if ( c != null && c.timeoutSeconds != null && c.timeoutSeconds > 0 ) {
      Duration own = Duration.ofSeconds( c.timeoutSeconds );
      return own.compareTo( connector ) < 0 ? own : connector;
    }
    return connector;
  }

  // ---- internals -----------------------------------------------------------------------------------------------------

  /** Validates the request and fills the record: name, connector, settings, secrets (sealed) and shares. */
  private void apply( NativeConnectionRecord c, Request r, List<NativeConnectionRecord> all, boolean isNew ) {
    String name = r.name == null ? c.name : r.name.trim();
    if ( name == null || !name.matches( NAME_RULE ) ) {
      throw invalid( "name", "must start with a letter or digit and have at most 64 letters, digits, spaces, _ . or -" );
    }
    for ( NativeConnectionRecord o : all ) {
      if ( !Objects.equals( o.id, c.id ) && o.name != null && o.name.equalsIgnoreCase( name ) ) {
        throw new DatasetApiException( Code.ALREADY_EXISTS, "There is already a connector connection named \"" + name
          + "\"" );
      }
    }
    String connector = isNew ? r.connector : c.connector;
    if ( !isNew && r.connector != null && !r.connector.equals( c.connector ) ) {
      throw invalid( "connector", "can't change; make a new connection instead" );
    }
    ConnectorDescriptor d = connectors.find( connector ).map( NativeConnectors.Found::descriptor )
      .orElseThrow( () -> invalid( "connector", "is not a native connector installed on this server" ) );

    Map<String, ConnectorDescriptor.Property> props = new LinkedHashMap<>();
    d.properties().forEach( p -> props.put( p.name(), p ) );
    Map<String, String> settings = new LinkedHashMap<>( r.settings == null ? c.settings : Map.of() );
    if ( r.settings != null ) {
      for ( Map.Entry<String, String> e : r.settings.entrySet() ) {
        ConnectorDescriptor.Property p = props.get( e.getKey() );
        if ( p == null || p.secret() ) {
          throw invalid( "settings." + e.getKey(), p == null ? "is not a setting of this connector"
            : "is a secret: send it in secrets" );
        }
        if ( e.getValue() != null && !e.getValue().isEmpty() ) {
          settings.put( e.getKey(), e.getValue() );
        }
      }
    }
    // CWBA-652: a vfs-connection setting must name a VFS connection shared with the one who saves it
    for ( ConnectorDescriptor.Property p : d.properties() ) {
      String id = settings.get( p.name() );
      if ( p.type() != ConnectorDescriptor.PropertyType.VFS_CONNECTION || id == null
        || id.equals( c.settings == null ? null : c.settings.get( p.name() ) ) ) {
        continue;
      }
      org.pentaho.platform.api.vfs.IVfsConnectionService service = vfs.get();
      if ( service == null ) {
        throw invalid( "settings." + p.name(), "needs VFS connections, which aren't available on this server (the cloud "
          + "storage plugin isn't installed or isn't running)" );
      }
      if ( service.accessOf( currentUser.get(), id ).isEmpty() ) {
        throw invalid( "settings." + p.name(), "is not a VFS connection shared with you" );
      }
    }
    Map<String, String> sent = r.secrets == null ? Map.of() : r.secrets;
    for ( String k : sent.keySet() ) {
      ConnectorDescriptor.Property p = props.get( k );
      if ( p == null || !p.secret() ) {
        throw invalid( "secrets." + k, "is not a secret of this connector" );
      }
    }
    boolean addressChanges = !isNew && !settings.equals( c.settings );
    if ( addressChanges ) {
      List<DatasetProblem> missing = new ArrayList<>();
      for ( Map.Entry<String, String> e : c.secrets.entrySet() ) {
        // a saved secret must be sent again ("" removes it instead)
        if ( e.getValue() != null && !e.getValue().isEmpty() && sent.get( e.getKey() ) == null ) {
          missing.add( new DatasetProblem( "secrets." + e.getKey(), "must be entered again, because the connection's "
            + "settings change" ) );
        }
      }
      if ( !missing.isEmpty() ) {
        throw new DatasetApiException( Code.VALIDATION_FAILED, missing.get( 0 ).getPath(), "The connection's "
          + missing.get( 0 ).getPath() + " " + missing.get( 0 ).getMessage(), missing, null );
      }
    }
    Map<String, String> stored = new LinkedHashMap<>( c.secrets );
    for ( Map.Entry<String, String> e : sent.entrySet() ) {
      if ( e.getValue() == null ) {
        continue;
      }
      if ( e.getValue().isEmpty() ) {
        stored.remove( e.getKey() );
      } else {
        stored.put( e.getKey(), secrets.seal( e.getValue(), context( c.id, e.getKey() ) ) );
      }
    }
    for ( ConnectorDescriptor.Property p : d.properties() ) {
      boolean has = p.secret() ? stored.containsKey( p.name() ) : settings.containsKey( p.name() );
      if ( p.required() && !has && p.defaultValue() == null && p.showWhen() == null ) {
        throw invalid( ( p.secret() ? "secrets." : "settings." ) + p.name(), "is required" );
      }
    }
    c.name = name;
    c.connector = connector;
    c.settings = settings;
    c.secrets = stored;
    if ( r.usableByWorkers != null ) {
      c.usableByWorkers = r.usableByWorkers;
    }
    if ( r.timeoutSeconds != null ) {
      if ( r.timeoutSeconds < 0 || r.timeoutSeconds > 3600 ) {
        throw invalid( "timeoutSeconds", "must be from 1 to 3600 seconds, or 0 for the connector's limit" );
      }
      c.timeoutSeconds = r.timeoutSeconds == 0 ? null : r.timeoutSeconds;
    }
    if ( r.shares != null ) {
      c.shares = cleanShares( r.shares );
    }
  }

  static List<NativeConnectionRecord.Share> cleanShares( List<ShareView> given ) {
    if ( given.size() > MAX_SHARES ) {
      throw invalid( "shares", "can have at most " + MAX_SHARES + " entries" );
    }
    Map<String, NativeConnectionRecord.Share> out = new LinkedHashMap<>();
    for ( ShareView s : given ) {
      if ( s == null || s.name == null || s.name.isBlank() ) {
        continue;
      }
      String kind = s.kind == null ? "" : s.kind.trim().toLowerCase( Locale.ROOT );
      if ( !kind.equals( NativeConnectionRecord.Share.ROLE ) && !kind.equals( NativeConnectionRecord.Share.USER ) ) {
        throw invalid( "shares", "kind must be role or user" );
      }
      Set<String> access = new LinkedHashSet<>();
      for ( String a : s.access == null ? Set.<String>of() : s.access ) {
        try {
          access.add( Access.valueOf( a == null ? "" : a.trim().toUpperCase( Locale.ROOT ) ).name() );
        } catch ( IllegalArgumentException e ) {
          throw invalid( "shares", "access must be READ or WRITE" );
        }
      }
      if ( !access.isEmpty() ) {
        out.merge( kind + ":" + s.name.trim(), new NativeConnectionRecord.Share( kind, s.name.trim(), access ),
          ( x, y ) -> {
            x.access.addAll( y.access );
            return x;
          } );
      }
    }
    return new ArrayList<>( out.values() );
  }

  Set<Access> accessFor( NativeConnectionRecord c, String user, List<String> roles ) {
    Set<Access> out = EnumSet.noneOf( Access.class );
    if ( blank( user ) ) {
      return out;
    }
    if ( adminRole != null && roles.contains( adminRole ) ) {
      out.add( Access.READ );
    }
    for ( NativeConnectionRecord.Share s : c.shares ) {
      boolean applies = NativeConnectionRecord.Share.USER.equals( s.kind ) ? user.equals( s.name )
        : NativeConnectionRecord.Share.ROLE.equals( s.kind ) && s.name != null && roles.contains( s.name );
      if ( applies ) {
        for ( String a : s.access ) {
          try {
            out.add( Access.valueOf( a ) );
          } catch ( IllegalArgumentException unknown ) {
            // a permission this server doesn't know grants nothing
          }
        }
      }
    }
    return out;
  }

  List<String> rolesNow( String user ) {
    try {
      List<String> got = rolesOf.apply( user );
      return got == null ? List.of() : got;
    } catch ( RuntimeException e ) {
      LOG.warn( "The roles of a user couldn't be read; only shares naming the user apply" );
      return List.of();
    }
  }

  private Map<String, String> unsealAll( NativeConnectionRecord c ) {
    Map<String, String> clear = new LinkedHashMap<>();
    for ( Map.Entry<String, String> e : c.secrets.entrySet() ) {
      try {
        clear.put( e.getKey(), secrets.unseal( e.getValue(), context( c.id, e.getKey() ) ) );
      } catch ( CloudSecrets.Unreadable u ) {
        throw new DatasetApiException( Code.SOURCE_FAILED, "The connection \"" + c.name + "\" can't be used: its "
          + "secrets can't be read with this server's key; an administrator enters them again" );
      }
    }
    return clear;
  }

  /** Binds a sealed secret to its connection and property, so it can't be moved to another. */
  static String context( String id, String property ) {
    return "native-connection:" + id + ":" + property;
  }

  private List<NativeConnectionRecord> stored( boolean forChange ) {
    try {
      return forChange ? store.getForChange() : store.get();
    } catch ( NativeConnectionStore.Untrusted e ) {
      throw new DatasetApiException( Code.CONFLICT, e.getMessage() + "; nothing is changed until an administrator "
        + "restores its permissions" );
    }
  }

  private NativeConnectionRecord byId( String id ) {
    return stored( false ).stream().filter( c -> c.id.equals( id ) ).findFirst()
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "There is no connector connection " + clean( id ) ) );
  }

  private View view( NativeConnectionRecord c ) {
    return new View( c, connectors.find( c.connector ).isPresent() );
  }

  private void audit( String op, NativeConnectionRecord c, String result ) {
    audit.accept( "user=" + clean( currentUser.get() ) + " connection=" + clean( c.name ) + " connector="
      + clean( c.connector ) + " op=" + op + " result=" + result );
  }

  private static DatasetApiException invalid( String path, String message ) {
    return new DatasetApiException( Code.VALIDATION_FAILED, path, "The connection's " + path + " " + message,
      List.of( new DatasetProblem( path, message ) ), null );
  }

  private static boolean blank( String s ) {
    return s == null || s.isBlank();
  }

  static String clean( String s ) {
    return s == null ? "-" : s.replaceAll( "[\\r\\n\\t ]", "_" );
  }
}
