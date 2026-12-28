/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ApiMove;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileFormat;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.NativeTable;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RemoteSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection;
import org.pentaho.platform.dataaccess.dataset.source.RowsSample;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Moves datasets that read through an API connection (CWBA-77) to a REST connector connection (CWBA-1055), on an
 * administrator's action only. A plan first, which calls nothing and says how many outside calls a check makes. Then a
 * check, in the background, that reads each dataset both ways, one read at a time with a pause between them and a
 * limit on the whole run. Then the move, also in the background: it makes each REST connection (shared for reading with
 * the owners of the datasets it takes, the answer limit and a 120 s timeout as before) and switches each dataset whose
 * two reads gave the same rows. The API connections are kept, and each moved dataset remembers its old source
 * ({@link ApiMove}), until an administrator finishes the move; undo switches them back.
 *
 * <p>Nothing secret leaves: the report names connections, datasets, owners and header names, and for a difference
 * only where it is ("row 3 differs in column price"), never a value.
 */
public class ApiConnectionMove {

  /** The connector the connections move to. */
  public static final String CONNECTOR = "rest";
  /** The answer timeout API connections had. */
  static final int TIMEOUT_SECONDS = 120;
  /** How many rows of each read are compared value by value (all rows are counted). */
  static final int KEEP = 1000;
  /** Between two reads of outside APIs. */
  static final long PAUSE_MS = 1000;
  /** A check or move stops starting new reads after this long; what is left is reported as not checked. */
  static final long MAX_RUN_MS = 10 * 60 * 1000L;

  private static final ObjectMapper JSON = new ObjectMapper();
  /** What the REST connector takes as a header name, and the names it won't send itself. */
  private static final Pattern HEADER = Pattern.compile( "[!#$%&'*+.^_`|~0-9A-Za-z-]{1,64}" );
  private static final Set<String> RESERVED = Set.of( "host", "content-length", "content-type", "connection",
    "transfer-encoding", "expect", "upgrade", "accept", "cookie" );
  private static final Set<String> LOOPBACK = Set.of( "localhost", "127.0.0.1", "[::1]", "::1" );
  private static final Pattern NAME = Pattern.compile( "[A-Za-z0-9_$-]{1,128}" );

  /** What the move needs from the server. */
  public interface Environment {
    List<StoredDataset> list();

    Optional<StoredDataset> load( String id );

    StoredDataset update( DatasetDefinition d, String expectedVersion );

    /** The API connections, with their header values. */
    List<ApiConnection> apiConnections();

    void setApiConnections( List<ApiConnection> connections );

    boolean restInstalled();

    /** The names of the native connector connections there are. */
    Set<String> connectionNames();

    /** The most a dataset's file may hold, in bytes. */
    long maxBytes();

    /** The dataset's rows read the old way: a GET through the API connection, then the JSON rows. */
    RowsSample readOld( ApiConnection c, String url, String jsonPath, int keep ) throws IOException;

    /** The same rows read through a REST connection that isn't saved. */
    RowsSample readNew( NativeConnectionService.Request r, NativeTable table, int keep );

    void create( NativeConnectionService.Request r );

    /** Deletes the native connection named so, if there is one. */
    void delete( String connection );

    /** Deletes a dataset's stored file, if this server stored it (CWBA-1065). */
    void deleteFile( String path );

    String user();

    void audit( String line );

    void pause( long millis ) throws InterruptedException;

    long now();
  }

  /** A read the old way whose answer isn't JSON. */
  public static final class NotJson extends IOException {
    public NotJson( String message ) {
      super( message );
    }
  }

  public enum State { PLAN, CHECKING, MOVING, DONE }

  /** What the check found for a dataset. */
  public enum Result { NOT_CHECKED, SAME, DIFFERS, CANT_MAP, FAILS }

  /** What the move did with a dataset. */
  public enum Moved { NO, MOVED, SKIPPED, FAILED }

  /** How a connection signs in on the REST connector: never a value. */
  public enum SignIn { NONE, TOKEN, PASSWORD, API_KEY }

  /** An API connection and the REST connection it maps to, or why it can't. */
  public static final class ConnectionItem {
    private final String name;
    private String moveTo;
    private SignIn signIn;
    private final List<String> headers;
    private String reason;
    private final List<String> readersAfter = new ArrayList<>();
    private int datasets;
    private boolean created;
    // the mapping, kept in memory only (secrets)
    private transient Mapping mapping;

    ConnectionItem( ApiConnection c ) {
      this.name = c.getName();
      this.headers = new ArrayList<>( c.getHeaders().keySet() );
    }

    public String getName() {
      return name;
    }

    public String getMoveTo() {
      return moveTo;
    }

    public SignIn getSignIn() {
      return signIn;
    }

    public List<String> getHeaders() {
      return headers;
    }

    public boolean isCanMove() {
      return reason == null;
    }

    public String getReason() {
      return reason;
    }

    /** Who may read through it now: any dataset author may name an API connection. */
    public String getReadersBefore() {
      return "anyone who may make datasets";
    }

    /** Who may read through the REST connection: the owners of the datasets it takes. */
    public List<String> getReadersAfter() {
      return readersAfter;
    }

    public int getDatasets() {
      return datasets;
    }

    public boolean isCreated() {
      return created;
    }
  }

  /** A dataset on an API connection: what it reads, what the check found, what the move did. */
  public static final class DatasetItem {
    private final String id;
    private final String name;
    private final String owner;
    private final String connection;
    private final String path;
    private final List<String> query;
    private String resource;
    private Result result = Result.NOT_CHECKED;
    private String detail;
    private Moved moved = Moved.NO;
    private transient String version;
    private transient String url;
    private transient String jsonPath;

    DatasetItem( StoredDataset sd ) {
      DatasetDefinition d = sd.getDefinition();
      RemoteSource r = d.getSource().getFile().getRemote();
      this.id = d.getId();
      this.name = d.getName();
      this.owner = d.getOwner();
      this.connection = r.getApiConnection();
      this.url = r.getUrl() == null ? "" : r.getUrl().trim();
      this.jsonPath = d.getSource().getFile().getJsonPath();
      this.version = sd.getVersion();
      Split s = split( url );
      this.path = s.path;
      this.query = new ArrayList<>( s.query.keySet() );
    }

    public String getId() {
      return id;
    }

    public String getName() {
      return name;
    }

    public String getOwner() {
      return owner;
    }

    public String getConnection() {
      return connection;
    }

    /** The path it reads, without the query's values. */
    public String getPath() {
      return path;
    }

    /** The names of its query parameters, never their values. */
    public List<String> getQuery() {
      return query;
    }

    public String getResource() {
      return resource;
    }

    public Result getResult() {
      return result;
    }

    public String getDetail() {
      return detail;
    }

    public Moved getMoved() {
      return moved;
    }

    private DatasetItem cant( String why ) {
      result = Result.CANT_MAP;
      detail = why;
      return this;
    }
  }

  /** Outside calls a check makes per dataset: the old read, then the REST connector's columns and rows (CWBA-1066). */
  static final int CALLS_PER_DATASET = 3;

  public static final class Report {
    private State state;
    private final String by;
    private final String started;
    private String finished;
    private final boolean restInstalled;
    private final List<ConnectionItem> connections;
    private final List<DatasetItem> datasets;
    private boolean stoppedEarly;
    private int pending;
    private List<String> finishRemoves = List.of();

    Report( State state, String by, Instant started, boolean restInstalled, List<ConnectionItem> connections,
            List<DatasetItem> datasets ) {
      this.state = state;
      this.by = by;
      this.started = started.toString();
      this.restInstalled = restInstalled;
      this.connections = connections;
      this.datasets = datasets;
    }

    public State getState() {
      return state;
    }

    public String getBy() {
      return by;
    }

    public String getStarted() {
      return started;
    }

    public String getFinished() {
      return finished;
    }

    public boolean isRestInstalled() {
      return restInstalled;
    }

    public List<ConnectionItem> getConnections() {
      return connections;
    }

    public List<DatasetItem> getDatasets() {
      return datasets;
    }

    /**
     * How many outside calls a check makes: for each dataset that can be checked, one for the old read and two for the
     * REST connector's (it reads a page to learn the columns, then the rows).
     */
    public long getCalls() {
      return CALLS_PER_DATASET * datasets.stream().filter( d -> d.result == Result.NOT_CHECKED || d.result == Result.SAME
        || d.result == Result.DIFFERS || d.result == Result.FAILS ).count();
    }

    /** The run reached its time limit; datasets not reached are NOT_CHECKED. */
    public boolean isStoppedEarly() {
      return stoppedEarly;
    }

    /** Datasets moved earlier and not yet finished or undone. */
    public int getPending() {
      return pending;
    }

    /** The API connections finishing now would remove: moved from, and read by no dataset any more. */
    public List<String> getFinishRemoves() {
      return finishRemoves;
    }

    public long getMoved() {
      return datasets.stream().filter( d -> d.moved == Moved.MOVED ).count();
    }
  }

  /** The REST connection an API connection maps to. */
  static final class Mapping {
    final SignIn signIn;
    final Map<String, String> settings = new LinkedHashMap<>();
    final Map<String, String> secrets = new LinkedHashMap<>();

    Mapping( SignIn signIn ) {
      this.signIn = signIn;
    }
  }

  /** Why an API connection can't map, as an exception carrying only that sentence. */
  static final class CantMap extends Exception {
    CantMap( String why ) {
      super( why, null, false, false );
    }
  }

  private final Environment env;
  private final AtomicReference<Report> last;

  public ApiConnectionMove( Environment env, AtomicReference<Report> last ) {
    this.env = env;
    this.last = last;
  }

  /**
   * A dataset's rows read the old way: a GET through the API connection, as a load does, then the JSON rows as the file
   * pipeline reads them. The answer is kept in a temporary file only while it is read.
   */
  public static RowsSample readThroughApi( ApiConnection c, String url, String jsonPath, int keep, long maxBytes )
    throws IOException {
    org.pentaho.platform.dataaccess.dataset.source.ApiConnections.Fetched got =
      org.pentaho.platform.dataaccess.dataset.source.ApiConnections.get( c, url, maxBytes );
    if ( !got.name.toLowerCase( Locale.ROOT ).endsWith( ".json" ) ) {
      throw new NotJson( "not JSON" );
    }
    java.nio.file.Path tmp = java.nio.file.Files.createTempFile( "helix-api-move", ".json" );
    try {
      java.nio.file.Files.write( tmp, got.body );
      return org.pentaho.platform.dataaccess.dataset.source.JsonRows.sample( tmp, jsonPath, keep );
    } finally {
      java.nio.file.Files.deleteIfExists( tmp );
    }
  }

  // ---- mapping -------------------------------------------------------------------------------------------------------

  /** The REST connection {@code c} maps to (without its resources), or why it can't. */
  static Mapping map( ApiConnection c ) throws CantMap {
    URI base;
    try {
      base = URI.create( c.getBaseUrl() == null ? "" : c.getBaseUrl().trim() );
    } catch ( IllegalArgumentException e ) {
      throw new CantMap( "its base URL isn't a valid address" );
    }
    String scheme = base.getScheme() == null ? "" : base.getScheme().toLowerCase( Locale.ROOT );
    if ( !scheme.equals( "http" ) && !scheme.equals( "https" ) || base.getHost() == null ) {
      throw new CantMap( "its base URL isn't an http or https address" );
    }
    if ( base.getRawQuery() != null || base.getRawFragment() != null || base.getRawUserInfo() != null ) {
      throw new CantMap( "its base URL has a query, a fragment or a user name, which the REST connector doesn't take" );
    }
    Map<String, String> headers = c.getHeaders();
    Mapping m;
    if ( headers.isEmpty() ) {
      m = new Mapping( SignIn.NONE );
    } else if ( headers.size() > 1 ) {
      throw new CantMap( "it sends " + headers.size() + " headers; the REST connector sends one sign-in header" );
    } else {
      Map.Entry<String, String> h = headers.entrySet().iterator().next();
      String header = h.getKey() == null ? "" : h.getKey().trim();
      String value = h.getValue() == null ? "" : h.getValue().trim();
      if ( value.isEmpty() ) {
        throw new CantMap( "its header " + header + " has no value" );
      }
      if ( header.equalsIgnoreCase( "Authorization" ) && value.regionMatches( true, 0, "Bearer ", 0, 7 )
        && !value.substring( 7 ).isBlank() ) {
        m = new Mapping( SignIn.TOKEN );
        m.secrets.put( "token", value.substring( 7 ).trim() );
      } else if ( header.equalsIgnoreCase( "Authorization" ) && value.regionMatches( true, 0, "Basic ", 0, 6 )
        && basic( value.substring( 6 ).trim() ) != null ) {
        String[] up = basic( value.substring( 6 ).trim() );
        m = new Mapping( SignIn.PASSWORD );
        m.settings.put( "user", up[ 0 ] );
        m.secrets.put( "password", up[ 1 ] );
      } else {
        if ( !HEADER.matcher( header ).matches() || RESERVED.contains( header.toLowerCase( Locale.ROOT ) ) ) {
          throw new CantMap( "the REST connector can't send its header " + header );
        }
        m = new Mapping( SignIn.API_KEY );
        m.settings.put( "apiKeyHeader", header );
        m.secrets.put( "apiKey", value );
      }
      if ( value.chars().anyMatch( Character::isISOControl ) ) {
        throw new CantMap( "its header " + header + " has a control character" );
      }
      if ( scheme.equals( "http" ) && !LOOPBACK.contains( base.getHost().toLowerCase( Locale.ROOT ) ) ) {
        throw new CantMap( "it signs in over http; the REST connector sends a sign-in only over https" );
      }
    }
    m.settings.put( "baseUrl", c.getBaseUrl().trim() );
    return m;
  }

  /** {@code user:password} from a Basic credential, or null when it isn't one the REST connector can send. */
  static String[] basic( String b64 ) {
    String text;
    try {
      text = new String( Base64.getDecoder().decode( b64 ), StandardCharsets.UTF_8 );
    } catch ( IllegalArgumentException e ) {
      return null;
    }
    int colon = text.indexOf( ':' );
    if ( colon <= 0 || text.chars().anyMatch( Character::isISOControl ) ) {
      return null;
    }
    return new String[] { text.substring( 0, colon ), text.substring( colon + 1 ) };
  }

  /** The connector's row path for a JSON path of the file pipeline, or why there is none. */
  static String rows( String jsonPath ) throws CantMap {
    String p = jsonPath == null ? "" : jsonPath.trim();
    if ( p.isEmpty() || p.equals( "$" ) ) {
      return "$";
    }
    if ( p.startsWith( "$." ) ) {
      p = p.substring( 2 );
    }
    if ( p.endsWith( "[*]" ) || p.endsWith( "[]" ) ) {
      p = p.substring( 0, p.lastIndexOf( '[' ) );
    }
    if ( p.isEmpty() || p.equals( "$" ) ) {
      return "$"; // the answer itself is the list ([*], $[*], []): CWBA-1064
    }
    StringBuilder out = new StringBuilder( "$" );
    for ( String seg : p.split( "\\.", -1 ) ) {
      if ( !NAME.matcher( seg ).matches() ) {
        throw new CantMap( "its rows are at " + jsonPath + ", which the REST connector can't point at (rows from "
          + "lists inside lists, or unusual names)" );
      }
      out.append( '.' ).append( seg );
    }
    return out.toString();
  }

  /** A dataset's path: decoded, without the query, and the query's parameters. */
  record Split( String path, Map<String, String> query ) { }

  static Split split( String url ) {
    String u = url == null ? "" : url.trim();
    int q = u.indexOf( '?' );
    String path = q < 0 ? u : u.substring( 0, q );
    int hash = path.indexOf( '#' );
    if ( hash >= 0 ) {
      path = path.substring( 0, hash );
    }
    Map<String, String> query = new LinkedHashMap<>();
    if ( q >= 0 ) {
      String qs = u.substring( q + 1 );
      int h = qs.indexOf( '#' );
      for ( String pair : ( h < 0 ? qs : qs.substring( 0, h ) ).split( "&" ) ) {
        if ( pair.isEmpty() ) {
          continue;
        }
        int eq = pair.indexOf( '=' );
        query.put( decode( eq < 0 ? pair : pair.substring( 0, eq ) ), eq < 0 ? "" : decode( pair.substring( eq + 1 ) ) );
      }
    }
    return new Split( decodePath( path ), query );
  }

  private static String decode( String s ) {
    try {
      return URLDecoder.decode( s, StandardCharsets.UTF_8 );
    } catch ( IllegalArgumentException e ) {
      return s;
    }
  }

  /** A path's %-escapes decoded (a + stays a +). */
  private static String decodePath( String s ) {
    return decode( s.replace( "+", "%2B" ) );
  }

  /** A resource name for the path: its last segment, unique among {@code taken} (case aside). */
  static String resourceName( String path, Set<String> taken ) {
    String[] segs = path.replaceAll( "/+$", "" ).split( "/" );
    String base = segs.length == 0 ? "" : segs[ segs.length - 1 ].replaceAll( "\\p{Cntrl}", "" ).trim();
    if ( base.isEmpty() ) {
      base = "rows";
    }
    if ( base.length() > 100 ) {
      base = base.substring( 0, 100 );
    }
    String name = base;
    for ( int i = 2; taken.contains( name.toLowerCase( Locale.ROOT ) ); i++ ) {
      name = base + " " + i;
    }
    taken.add( name.toLowerCase( Locale.ROOT ) );
    return name;
  }

  /** The new connection's name: the API connection's, or with " (REST)" (then a number) when it is taken. */
  static String connectionName( String name, Set<String> taken ) {
    Set<String> lower = new HashSet<>();
    taken.forEach( t -> lower.add( t.toLowerCase( Locale.ROOT ) ) );
    String n = name;
    for ( int i = 1; lower.contains( n.toLowerCase( Locale.ROOT ) ); i++ ) {
      n = name + ( i == 1 ? " (REST)" : " (REST " + i + ")" );
    }
    return n;
  }

  // ---- plan, check, move ---------------------------------------------------------------------------------------------

  /** What a move would take and why the rest can't move; calls nothing outside. */
  public Report plan() {
    return report( State.PLAN );
  }

  /**
   * The check or move running now, or the last one. What finishing would do ({@code pending}, {@code finishRemoves}) is
   * worked out again from the datasets as they are now, with the helper {@link #finish} itself uses (CWBA-1066).
   */
  public Optional<Report> status() {
    Report r = last.get();
    if ( r != null ) {
      refreshFinish( r );
    }
    return Optional.ofNullable( r );
  }

  /** What {@link #finish} would do now: the moved datasets it would settle and the API connections it would remove. */
  private void refreshFinish( Report r ) {
    List<StoredDataset> all = env.list();
    r.pending = (int) all.stream().map( sd -> file( sd.getDefinition() ) ).filter( f -> f != null && f.getApiMove() != null )
      .count();
    r.finishRemoves = finishRemoves( all, env.apiConnections() );
  }

  /** Starts the check in a thread of its own; one check or move at a time. */
  public Report check() {
    return start( State.CHECKING );
  }

  /** Starts the move in a thread of its own; one check or move at a time. */
  public Report move() {
    return start( State.MOVING );
  }

  private Report start( State state ) {
    Report running = last.get();
    if ( running != null && ( running.state == State.CHECKING || running.state == State.MOVING ) ) {
      return running;
    }
    Report report = report( state );
    if ( !last.compareAndSet( running, report ) ) {
      return last.get();
    }
    Thread t = new Thread( () -> run( report ), state == State.CHECKING ? "Helix API connection check"
      : "Helix API connection move" );
    t.setDaemon( true );
    t.start();
    return report;
  }

  /** Runs a check or a move in this thread; for tests and {@link #start}. */
  Report runNow( State state ) {
    Report report = report( state );
    last.set( report );
    run( report );
    return report;
  }

  private Report report( State state ) {
    boolean rest = env.restInstalled();
    List<ApiConnection> apis = env.apiConnections();
    Map<String, ApiConnection> byName = new LinkedHashMap<>();
    apis.forEach( c -> byName.put( c.getName(), c ) );
    Set<String> taken = new TreeSet<>( String.CASE_INSENSITIVE_ORDER );
    taken.addAll( env.connectionNames() );
    Map<String, ConnectionItem> items = new LinkedHashMap<>();
    for ( ApiConnection c : apis ) {
      ConnectionItem item = new ConnectionItem( c );
      try {
        item.mapping = map( c );
        item.signIn = item.mapping.signIn;
        item.moveTo = connectionName( c.getName(), taken );
        taken.add( item.moveTo );
      } catch ( CantMap e ) {
        item.reason = e.getMessage();
      }
      items.put( c.getName(), item );
    }
    List<DatasetItem> datasets = new ArrayList<>();
    for ( StoredDataset sd : env.list() ) {
      FileSource f = file( sd.getDefinition() );
      if ( f == null ) {
        continue;
      }
      if ( f.getApiMove() != null ) {
        continue;
      }
      RemoteSource r = f.getRemote();
      if ( r == null || r.getApiConnection() == null || r.getApiConnection().isBlank() || r.readsConnector() ) {
        continue;
      }
      DatasetItem d = new DatasetItem( sd );
      ConnectionItem c = items.get( d.connection );
      if ( !rest ) {
        d.cant( "the REST connector isn't installed" );
      } else if ( c == null ) {
        d.cant( "there is no API connection named " + d.connection );
      } else {
        c.datasets++;
        if ( !c.isCanMove() ) {
          d.cant( "its API connection can't move: " + c.reason );
        } else if ( f.getFormat() != null && f.getFormat() != FileFormat.JSON ) {
          d.cant( "it reads " + f.getFormat() + "; the REST connector reads JSON only" );
        } else {
          try {
            rows( d.jsonPath );
            if ( d.path.contains( "{" ) || d.path.contains( "//" ) ) {
              d.cant( "its path isn't one the REST connector takes" );
            }
          } catch ( CantMap e ) {
            d.cant( e.getMessage() );
          }
        }
      }
      datasets.add( d );
    }
    datasets.sort( Comparator.comparing( d -> String.valueOf( d.name ).toLowerCase( Locale.ROOT ) ) );
    // resource names, per connection, in report order
    Map<String, Set<String>> names = new LinkedHashMap<>();
    for ( DatasetItem d : datasets ) {
      if ( d.result == Result.NOT_CHECKED ) {
        d.resource = resourceName( d.path, names.computeIfAbsent( d.connection, k -> new HashSet<>() ) );
      }
    }
    Report report = new Report( state, env.user(), Instant.ofEpochMilli( env.now() ), rest,
      new ArrayList<>( items.values() ), datasets );
    refreshFinish( report );
    return report;
  }

  private void run( Report report ) {
    long until = env.now() + MAX_RUN_MS;
    Map<String, ConnectionItem> connections = new LinkedHashMap<>();
    report.connections.forEach( c -> connections.put( c.name, c ) );
    Map<String, ApiConnection> apis = new LinkedHashMap<>();
    env.apiConnections().forEach( c -> apis.put( c.getName(), c ) );
    boolean first = true;
    try {
      for ( DatasetItem d : report.datasets ) {
        if ( d.result != Result.NOT_CHECKED ) {
          continue;
        }
        if ( env.now() >= until ) {
          report.stoppedEarly = true;
          break;
        }
        ApiConnection api = apis.get( d.connection );
        ConnectionItem c = connections.get( d.connection );
        if ( api == null || c == null || c.mapping == null ) {
          d.cant( "its API connection changed meanwhile" );
          continue;
        }
        if ( !first ) {
          env.pause( PAUSE_MS );
        }
        first = false;
        compare( d, api, c.mapping );
      }
      if ( report.state == State.MOVING ) {
        moveSame( report, connections );
      }
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      report.stoppedEarly = true;
    } catch ( RuntimeException e ) {
      env.audit( "user=" + report.by + " action=api-connection-" + ( report.state == State.MOVING ? "move" : "check" )
        + " result=stopped reason=" + e.getClass().getSimpleName() );
    } finally {
      try {
        refreshFinish( report );
      } catch ( RuntimeException e ) {
        // the next status read works it out again
      }
      report.finished = Instant.ofEpochMilli( env.now() ).toString();
      State was = report.state;
      report.state = State.DONE;
      env.audit( "user=" + report.by + " action=api-connection-" + ( was == State.MOVING ? "move" : "check" )
        + " datasets=" + report.datasets.size() + " same=" + count( report, Result.SAME ) + " moved=" + report.getMoved()
        + ( report.stoppedEarly ? " stopped=time-limit" : "" ) );
    }
  }

  private static long count( Report r, Result result ) {
    return r.datasets.stream().filter( d -> d.result == result ).count();
  }

  /** Reads {@code d} both ways and notes whether the rows are the same; one pause between the two reads. */
  private void compare( DatasetItem d, ApiConnection api, Mapping m ) throws InterruptedException {
    RowsSample old;
    try {
      old = env.readOld( api, d.url, d.jsonPath, KEEP );
    } catch ( NotJson e ) {
      d.cant( "its API answers something other than JSON; the REST connector reads JSON only" );
      return;
    } catch ( IOException | RuntimeException e ) {
      d.result = Result.FAILS;
      d.detail = "it can't be read through its API connection now: " + e.getMessage();
      return;
    }
    env.pause( PAUSE_MS );
    RowsSample now;
    try {
      now = env.readNew( request( d.connection, m, List.of( d ), Set.of() ), table( d.resource ), KEEP );
    } catch ( DatasetApiException | IllegalStateException e ) {
      d.result = Result.FAILS;
      d.detail = "it can't be read through the REST connector: " + e.getMessage();
      return;
    }
    RowsSample.Difference diff = old.compare( now );
    if ( diff == null ) {
      d.result = Result.SAME;
      d.detail = old.total() + " rows, " + old.columns().size() + " columns";
    } else {
      d.result = Result.DIFFERS;
      d.detail = switch ( diff.what() ) {
        case "columns" -> "the columns differ, first at " + diff.column();
        case "rows" -> "the row count differs: " + old.total() + " and " + now.total();
        default -> "row " + diff.row() + " differs in column " + diff.column();
      };
    }
  }

  /** For each connection, makes the REST connection with the datasets whose reads were the same, and switches them. */
  private void moveSame( Report report, Map<String, ConnectionItem> connections ) {
    Map<String, List<DatasetItem>> same = new LinkedHashMap<>();
    for ( DatasetItem d : report.datasets ) {
      if ( d.result == Result.SAME ) {
        same.computeIfAbsent( d.connection, k -> new ArrayList<>() ).add( d );
      }
    }
    for ( Map.Entry<String, List<DatasetItem>> e : same.entrySet() ) {
      ConnectionItem c = connections.get( e.getKey() );
      Set<String> owners = new LinkedHashSet<>();
      e.getValue().forEach( d -> {
        if ( d.owner != null && !d.owner.isBlank() ) {
          owners.add( d.owner );
        }
      } );
      try {
        env.create( request( c.moveTo, c.mapping, e.getValue(), owners ) );
      } catch ( RuntimeException ex ) {
        e.getValue().forEach( d -> {
          d.moved = Moved.FAILED;
          d.detail = "the REST connection couldn't be made: " + ex.getMessage();
        } );
        continue;
      }
      c.created = true;
      c.readersAfter.addAll( owners );
      env.audit( "user=" + report.by + " action=api-connection-move connection=" + c.name + " to=" + c.moveTo
        + " readers=" + String.join( ",", owners ) );
      for ( DatasetItem d : e.getValue() ) {
        switchDataset( report, c, d );
      }
    }
  }

  private void switchDataset( Report report, ConnectionItem c, DatasetItem d ) {
    Optional<StoredDataset> now = env.load( d.id );
    if ( now.isEmpty() || !now.get().getVersion().equals( d.version ) ) {
      d.moved = Moved.SKIPPED;
      d.detail = "it changed while the move ran; run the move again for it";
      return;
    }
    DatasetDefinition def = now.get().getDefinition();
    FileSource f = file( def );
    RemoteSource r = f.getRemote();
    ApiMove m = new ApiMove( r.getApiConnection(), r.getUrl(), f.getJsonPath(), c.moveTo, d.resource,
      Instant.ofEpochMilli( env.now() ).toString(), report.by );
    // CWBA-1065: the file the API connection fetched holds its answer, read with its JSON path. The REST connection
    // reads differently, so until it fetches, the dataset has no file (as before its first fetch); undo puts it back.
    m.setFile( f.getPath() );
    m.setFileName( f.getOriginalName() );
    m.setLastFile( r.getLastFile() );
    f.setApiMove( m );
    f.setPath( null );
    f.setOriginalName( null );
    r.setLastFile( null );
    r.setApiConnection( null );
    r.setUrl( null );
    r.setNativeConnection( c.moveTo );
    r.setNativeTable( table( d.resource ) );
    f.setJsonPath( null );
    try {
      env.update( def, d.version );
      d.moved = Moved.MOVED;
      env.audit( "user=" + report.by + " action=api-connection-move dataset=" + d.id + " to=" + c.moveTo );
    } catch ( RuntimeException e ) {
      d.moved = Moved.FAILED;
      d.detail = "it couldn't be switched: " + e.getMessage();
    }
  }

  /** The REST connection for {@code datasets} on the mapping: their resources, the limits as before, the shares. */
  NativeConnectionService.Request request( String name, Mapping m, List<DatasetItem> datasets, Set<String> readers ) {
    NativeConnectionService.Request r = new NativeConnectionService.Request();
    r.name = name;
    r.connector = CONNECTOR;
    r.settings.putAll( m.settings );
    r.secrets.putAll( m.secrets );
    ArrayNode resources = JSON.createArrayNode();
    Set<String> seen = new HashSet<>();
    for ( DatasetItem d : datasets ) {
      if ( !seen.add( d.resource.toLowerCase( Locale.ROOT ) ) ) {
        continue;
      }
      Split s = split( d.url );
      ObjectNode res = resources.addObject();
      res.put( "name", d.resource );
      res.put( "path", s.path );
      if ( !s.query.isEmpty() ) {
        ObjectNode q = res.putObject( "query" );
        s.query.forEach( q::put );
      }
      try {
        res.put( "rows", rows( d.jsonPath ) );
      } catch ( CantMap e ) {
        throw new IllegalStateException( e.getMessage() );
      }
    }
    r.settings.put( "resources", resources.toString() );
    long mb = Math.max( 1, Math.min( 1024, ( env.maxBytes() + 1024 * 1024 - 1 ) / ( 1024 * 1024 ) ) );
    r.settings.put( "maxResponseMB", String.valueOf( mb ) );
    r.settings.put( "maxPages", "1" );
    r.timeoutSeconds = TIMEOUT_SECONDS;
    r.shares = new ArrayList<>();
    for ( String u : readers ) {
      NativeConnectionService.ShareView s = new NativeConnectionService.ShareView();
      s.kind = "user";
      s.name = u;
      s.access = new TreeSet<>( Set.of( NativeConnectionService.Access.READ.name() ) );
      r.shares.add( s );
    }
    return r;
  }

  private static NativeTable table( String resource ) {
    NativeTable t = new NativeTable();
    t.setName( resource );
    return t;
  }

  private static FileSource file( DatasetDefinition d ) {
    return d == null || d.getSource() == null || d.getSource().getType() != SourceType.FILE ? null
      : d.getSource().getFile();
  }

  /** The API connections a moved dataset came from that no dataset reads any more, in the connections' order. */
  static List<String> finishRemoves( List<StoredDataset> datasets, List<ApiConnection> apis ) {
    Set<String> movedFrom = new HashSet<>();
    Set<String> stillRead = new HashSet<>();
    for ( StoredDataset sd : datasets ) {
      FileSource f = file( sd.getDefinition() );
      if ( f == null ) {
        continue;
      }
      if ( f.getApiMove() != null ) {
        movedFrom.add( f.getApiMove().getApiConnection() );
      }
      if ( f.getRemote() != null && f.getRemote().getApiConnection() != null ) {
        stillRead.add( f.getRemote().getApiConnection() );
      }
    }
    List<String> out = new ArrayList<>();
    for ( ApiConnection c : apis ) {
      if ( movedFrom.contains( c.getName() ) && !stillRead.contains( c.getName() ) ) {
        out.add( c.getName() );
      }
    }
    return out;
  }

  // ---- undo, finish --------------------------------------------------------------------------------------------------

  private void deleteQuietly( String path ) {
    try {
      env.deleteFile( path );
    } catch ( RuntimeException e ) {
      // a file left behind costs only room; the dataset is right either way
    }
  }

  /** Switches every moved dataset back to its API connection and deletes the REST connections nothing else uses. */
  public int undo() {
    Set<String> made = new LinkedHashSet<>();
    int back = 0;
    for ( StoredDataset sd : env.list() ) {
      FileSource f = file( sd.getDefinition() );
      if ( f == null || f.getApiMove() == null ) {
        continue;
      }
      ApiMove m = f.getApiMove();
      made.add( m.getConnection() );
      RemoteSource r = f.getRemote();
      List<String> deleteAfter = new ArrayList<>();
      if ( r != null && m.getConnection().equals( r.getNativeConnection() ) ) {
        r.setNativeConnection( null );
        r.setNativeTable( null );
        r.setApiConnection( m.getApiConnection() );
        r.setUrl( m.getUrl() );
        f.setJsonPath( m.getJsonPath() );
        // CWBA-1065: the file fetched through REST since doesn't fit the JSON path; the API connection's file does
        String fetchedSince = f.getPath();
        f.setPath( m.getFile() );
        f.setOriginalName( m.getFileName() );
        r.setLastFile( m.getLastFile() );
        if ( fetchedSince != null && !fetchedSince.equals( m.getFile() ) ) {
          deleteAfter.add( fetchedSince );
        }
        back++;
      } else if ( m.getFile() != null && !m.getFile().equals( f.getPath() ) ) {
        deleteAfter.add( m.getFile() ); // changed by hand since: the API connection's file is no use any more
      }
      f.setApiMove( null );
      env.update( sd.getDefinition(), sd.getVersion() );
      deleteAfter.forEach( this::deleteQuietly );
      env.audit( "user=" + env.user() + " action=api-connection-undo dataset=" + sd.getDefinition().getId() );
    }
    Set<String> used = new HashSet<>();
    for ( StoredDataset sd : env.list() ) {
      FileSource f = file( sd.getDefinition() );
      if ( f != null && f.getRemote() != null && f.getRemote().readsConnector() ) {
        used.add( f.getRemote().getNativeConnection() );
      }
    }
    for ( String c : made ) {
      if ( !used.contains( c ) ) {
        env.delete( c );
        env.audit( "user=" + env.user() + " action=api-connection-undo deleted=" + c );
      }
    }
    return back;
  }

  /**
   * Ends the move: the moved datasets forget their old source, and the API connections they read, when no dataset reads
   * them any more, are removed. API connections other datasets still read stay.
   */
  public int finish() {
    List<ApiConnection> apis = env.apiConnections();
    List<String> removed = finishRemoves( env.list(), apis );
    int done = 0;
    for ( StoredDataset sd : env.list() ) {
      FileSource f = file( sd.getDefinition() );
      if ( f == null || f.getApiMove() == null ) {
        continue;
      }
      String old = f.getApiMove().getFile();
      f.setApiMove( null );
      env.update( sd.getDefinition(), sd.getVersion() );
      if ( old != null && !old.equals( f.getPath() ) ) {
        deleteQuietly( old ); // CWBA-1065: the API connection's last file, kept for undo
      }
      done++;
    }
    List<ApiConnection> keep = new ArrayList<>();
    for ( ApiConnection c : apis ) {
      if ( !removed.contains( c.getName() ) ) {
        keep.add( c );
      }
    }
    if ( !removed.isEmpty() ) {
      env.setApiConnections( keep );
    }
    env.audit( "user=" + env.user() + " action=api-connection-finish datasets=" + done + " removed="
      + String.join( ",", removed ) );
    return done;
  }
}
