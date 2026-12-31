/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The platform's own databases, which no dataset may choose as its source: the repository's and the platform's
 * (Hibernate, jackrabbit), the scheduler's (Quartz), audit and operations-mart databases, and where uploaded files
 * are staged (every dataset's staged table). Only the stager and the dataset engine use the staging connection, each
 * for a dataset's own table.
 * <p>
 * Decided by the database a connection opens, not only by its name: any spelling of an internal JNDI name is refused
 * ({@code java:comp/env/jdbc/HIBERNATE} too), and so is an ordinary connection that reaches the same database (its
 * JDBC URL, with {@code 127.0.0.1} and {@code localhost} the same host). A connection that can't be opened is refused
 * by the caller, as before.
 */
public class InternalDatabases {
  private static final Log LOG = LogFactory.getLog( InternalDatabases.class );

  /** The internal JNDI names, as the platform spells them (looked up to learn the databases they open). */
  public static final List<String> NAMES = List.of( "Hibernate", "Quartz", "jackrabbit", "Audit", "pentaho_operations_mart",
    "PDI_Operations_Mart", "live_logging_info" );
  private static final long CACHE_MILLIS = 60_000;

  private final ConnectionProvider server;
  private final ConnectionProvider raw;
  private final Supplier<String> staging;
  private final LongSupplier clock;
  private volatile Set<String> databases;
  private volatile long learned;
  private volatile String learnedStaging;
  private final java.util.Map<String, Set<String>> lastKnown = new java.util.concurrent.ConcurrentHashMap<>();

  /**
   * @param raw     the platform's connections, unguarded
   * @param staging the connection uploaded files are staged into, or null
   */
  public InternalDatabases( ConnectionProvider raw, Supplier<String> staging, LongSupplier clock ) {
    this( raw, raw, staging, clock );
  }

  /**
   * @param server  what the internal names open: the server's own configuration, whatever connections are saved
   * @param raw     the platform's connections, unguarded
   * @param staging the connection uploaded files are staged into, or null
   */
  public InternalDatabases( ConnectionProvider server, ConnectionProvider raw, Supplier<String> staging, LongSupplier clock ) {
    this.server = server;
    this.raw = raw;
    this.staging = staging == null ? () -> null : staging;
    this.clock = clock;
  }

  /** The staging connection's name, or null when the setting can't be read now (the internal names still apply). */
  private String stagingName() {
    try {
      return staging.get();
    } catch ( RuntimeException e ) {
      LOG.debug( "The staging setting can't be read", e );
      return null;
    }
  }

  /** "java:comp/env/jdbc/Hibernate", "jdbc/HIBERNATE " and "hibernate" alike. */
  static String normalName( String name ) {
    String n = name == null ? "" : name.trim().toLowerCase( Locale.ROOT );
    for ( String prefix : List.of( "java:comp/env/", "java:/comp/env/", "java:", "jdbc/" ) ) {
      if ( n.startsWith( prefix ) ) {
        n = n.substring( prefix.length() );
      }
    }
    return n.replaceAll( "^/+", "" );
  }

  /** Default ports by JDBC sub-protocol, for URLs that leave the port out. */
  private static final java.util.Map<String, Integer> DEFAULT_PORTS = java.util.Map.ofEntries( java.util.Map.entry( "postgresql", 5432 ),
    java.util.Map.entry( "mysql", 3306 ), java.util.Map.entry( "mariadb", 3306 ), java.util.Map.entry( "sqlserver", 1433 ),
    java.util.Map.entry( "jtds:sqlserver", 1433 ), java.util.Map.entry( "oracle:thin", 1521 ), java.util.Map.entry( "db2", 50000 ),
    java.util.Map.entry( "h2:tcp", 9092 ), java.util.Map.entry( "h2:ssl", 9092 ), java.util.Map.entry( "derby", 1527 ) );
  private static volatile Set<String> localAddresses;

  /**
   * A JDBC URL as the database it reaches: the sub-protocol, the host as the addresses it resolves to (every address of
   * this computer counts as one, "local"), the effective port (the default when left out) and the database, lower
   * case. HSQLDB's hsql, hsqls, http and https forms of one server and database are the same database, whatever their
   * ports. In-process and file databases keep their path. Null for none.
   */
  public static String database( String url ) {
    Set<String> all = databases( url );
    return all.isEmpty() ? null : all.iterator().next();
  }

  /**
   * Every database a JDBC URL may name, as {@link #database} writes them, the likeliest first: drivers differ in
   * whether the path or a property decides, and in what they do with a longer path or an encoded name. Empty for none.
   */
  static Set<String> databases( String url ) {
    if ( url == null || url.isBlank() ) {
      return Set.of();
    }
    String u = url.trim();
    String lower = u.toLowerCase( Locale.ROOT );
    if ( lower.startsWith( "jdbc:" ) ) {
      lower = lower.substring( 5 );
    }
    java.util.regex.Matcher m = java.util.regex.Pattern.compile( "^([a-z0-9:]+?):(?:@)?//([^/;?:]+|\\[[^\\]]+\\])(?::(\\d+))?([/;?].*)?$" )
      .matcher( lower );
    java.util.regex.Matcher ora = java.util.regex.Pattern.compile( "^(oracle:thin):@([^:/]+)(?::(\\d+))?[:/](.+)$" ).matcher( lower );
    String protocol;
    String host;
    String port;
    String rest;
    if ( m.matches() ) {
      protocol = m.group( 1 );
      host = m.group( 2 );
      port = m.group( 3 );
      rest = m.group( 4 ) == null ? "" : m.group( 4 );
    } else if ( ora.matches() ) {
      protocol = ora.group( 1 );
      host = ora.group( 2 );
      port = ora.group( 3 );
      rest = "/" + ora.group( 4 );
    } else {
      // in-process, file and other forms: the URL without its properties
      return Set.of( cut( lower ) );
    }
    String where = address( host.replaceAll( "^\\[|\\]$", "" ) );
    // hsql://, hsqls://, http:// and https:// to one HSQLDB server: one database, whichever port the form uses
    String server = protocol.startsWith( "hsqldb:" ) ? "hsqldb://" + where + "/"
      : protocol + "://" + where + ":" + ( port != null ? Integer.parseInt( port ) : DEFAULT_PORTS.getOrDefault( protocol, -1 ) ) + "/";
    Set<String> out = new java.util.LinkedHashSet<>();
    for ( String db : databaseNames( rest ) ) {
      out.add( server + db );
    }
    return out;
  }

  private static String cut( String s ) {
    int c = s.length();
    for ( char ch : new char[] { ';', '?' } ) {
      int i = s.indexOf( ch );
      if ( i >= 0 ) {
        c = Math.min( c, i );
      }
    }
    return s.substring( 0, c ).replaceAll( "/+$", "" );
  }

  /** The database names in a URL's properties and path, as written and decoded; the path's last part too. */
  private static Set<String> databaseNames( String rest ) {
    Set<String> written = new java.util.LinkedHashSet<>();
    java.util.regex.Matcher p = java.util.regex.Pattern.compile( "[;?&]\\s*(?:databasename|database|dbname|pgdbname)\\s*=\\s*(\\{[^}]*\\}|[^;&]*)" ).matcher( rest );
    while ( p.find() ) {
      written.add( p.group( 1 ).trim().replaceAll( "^\\{(.*)\\}$", "$1" ) ); // SQL Server: {name}, for a name with a ";" in it
    }
    String path = cut( rest ).replaceAll( "^/+", "" );
    if ( !path.isEmpty() || written.isEmpty() ) {
      written.add( path );
      written.add( path.substring( path.lastIndexOf( '/' ) + 1 ) );
    }
    Set<String> out = new java.util.LinkedHashSet<>( written );
    for ( String name : written ) {
      try {
        out.add( java.net.URLDecoder.decode( name, java.nio.charset.StandardCharsets.UTF_8 ).toLowerCase( Locale.ROOT ) );
      } catch ( IllegalArgumentException notEncoded ) {
        // as written only
      }
    }
    return out;
  }

  /** "local" for any address of this computer, else the host's addresses, sorted; the name itself when it can't be resolved. */
  static String address( String host ) {
    try {
      java.net.InetAddress[] all = java.net.InetAddress.getAllByName( host );
      java.util.TreeSet<String> ips = new java.util.TreeSet<>();
      for ( java.net.InetAddress a : all ) {
        if ( a.isLoopbackAddress() || a.isAnyLocalAddress() || local().contains( a.getHostAddress() ) ) {
          return "local";
        }
        ips.add( a.getHostAddress() );
      }
      return String.join( ",", ips );
    } catch ( java.net.UnknownHostException | SecurityException e ) {
      return host;
    }
  }

  private static Set<String> local() {
    Set<String> l = localAddresses;
    if ( l != null ) {
      return l;
    }
    Set<String> found = new HashSet<>();
    try {
      for ( java.net.NetworkInterface n : java.util.Collections.list( java.net.NetworkInterface.getNetworkInterfaces() ) ) {
        for ( java.net.InetAddress a : java.util.Collections.list( n.getInetAddresses() ) ) {
          found.add( a.getHostAddress() );
        }
      }
    } catch ( java.net.SocketException | RuntimeException e ) {
      LOG.debug( "Could not list this computer's addresses", e );
    }
    localAddresses = Set.copyOf( found );
    return localAddresses;
  }

  /** Whether a name is one of the internal names, however written. */
  public boolean internalName( String name ) {
    String n = normalName( name );
    if ( n.isEmpty() ) {
      return false;
    }
    if ( n.contains( "audit" ) ) {
      return true;
    }
    for ( String i : NAMES ) {
      if ( normalName( i ).equals( n ) ) {
        return true;
      }
    }
    String s = stagingName();
    return s != null && normalName( s ).equals( n );
  }

  /** Whether an open connection reaches an internal database. */
  public boolean internal( Connection c ) throws SQLException {
    return reachesKnown( identity( c ) );
  }

  private boolean reachesKnown( Set<String> databases ) {
    return !java.util.Collections.disjoint( databases, known() );
  }

  /**
   * The database an open connection reaches: what its URL may name and, for HSQLDB, the unique name the database itself
   * gives, which is the same whichever address, alias or file it is opened by.
   */
  private static Set<String> identity( Connection c ) throws SQLException {
    String url = c.getMetaData().getURL();
    Set<String> out = new HashSet<>( databases( url ) );
    if ( url != null && url.trim().toLowerCase( Locale.ROOT ).startsWith( "jdbc:hsqldb:" ) ) {
      try ( java.sql.Statement s = c.createStatement(); java.sql.ResultSet r = s.executeQuery( "CALL DATABASE_NAME()" ) ) {
        if ( r.next() && r.getString( 1 ) != null ) {
          out.add( "hsqldb-name:" + r.getString( 1 ) );
        }
      } catch ( SQLException e ) {
        LOG.debug( "An HSQLDB database didn't give its name; its address is compared", e );
      }
    }
    return out;
  }

  /** Refuses an internal connection for a dataset source: FORBIDDEN, naming the connection. */
  public static DatasetApiException refused( String name ) {
    return new DatasetApiException( Code.FORBIDDEN, "source.connection", "The connection \"" + name + "\" reaches one of the"
      + " server's own databases (its repository, scheduler, audit or staging data), which datasets can't read. Choose another"
      + " connection.", null, null );
  }

  /**
   * Why a connection can't be a dataset's source, or null. Opens it to see the database it reaches; one that can't be
   * opened is left to the caller (refused there as unknown).
   */
  public String reason( String name ) {
    if ( internalName( name ) ) {
      return refused( name ).getMessage();
    }
    try ( Connection c = raw.open( name ) ) {
      return c != null && internal( c ) ? refused( name ).getMessage() : null;
    } catch ( SQLException | NoSuchElementException e ) {
      return null;
    }
  }

  /**
   * Why a JDBC URL can't be a model's source, or null: it reaches one of the platform's own databases, or its address
   * can't be read completely (several hosts, MySQL's address=(...) form), so it can't be compared.
   */
  public String urlReason( String url ) {
    if ( !readable( url ) ) {
      return "The model's direct connection (" + url + ") can't be checked: give it one host, or use a JNDI connection";
    }
    return reachesKnown( databases( url ) ) ? refused( "(a direct JDBC connection)" ).getMessage() : null;
  }

  /**
   * Why a named connection can't be an imported model's source, or null. Unlike a dataset's (whose read refuses a
   * connection that can't be opened), a model is stored now and read later, so one that can't be opened now is refused.
   * The answer says which it is (CWBA-1377): there is no connection of that name on the server, or there is one and it
   * can't be opened with its saved settings (URL, user name, password, driver). The cause is logged.
   */
  public String modelReason( String name ) {
    if ( internalName( name ) ) {
      return refused( name ).getMessage();
    }
    try ( Connection c = raw.open( name ) ) {
      if ( c == null ) {
        LOG.warn( "The connection \"" + name + "\" gave no connection to check it for a model" );
        return "The connection \"" + name + "\" can't be checked right now";
      }
      return internal( c ) ? refused( name ).getMessage() : null;
    } catch ( NoSuchElementException e ) {
      LOG.warn( "The connection \"" + name + "\" isn't known to the server, so a model that names it was refused: " + e.getMessage(),
        e );
      return "The server has no connection named \"" + name + "\"; create it first, or name another connection";
    } catch ( DriverUnavailableException e ) {
      LOG.warn( "The connection \"" + name + "\" has no usable JDBC driver: " + e.getMessage(), e );
      return "The connection \"" + name + "\" can't be checked: " + e.getMessage();
    } catch ( SQLException | RuntimeException e ) {
      LOG.warn( "The connection \"" + name + "\" couldn't be opened to check it for a model: " + e, e );
      return "The connection \"" + name + "\" can't be opened with its saved settings; check its URL, user name and password";
    }
  }

  /**
   * Whether a JDBC URL's address can be read completely: one host (a name, an IPv4 address or a bracketed IPv6 one) with
   * an optional port, or an in-memory database. Several hosts, MySQL's address=(...) form, a host or port given again as
   * a property, databases in files (one file has many paths) and unknown shapes can't be compared.
   */
  static boolean readable( String url ) {
    if ( url == null || url.isBlank() ) {
      return false;
    }
    String lower = url.trim().toLowerCase( Locale.ROOT );
    if ( lower.startsWith( "jdbc:" ) ) {
      lower = lower.substring( 5 );
    }
    if ( lower.contains( "address=(" ) || lower.contains( "(host=" ) || lower.contains( "(description=" ) ) {
      return false;
    }
    java.util.regex.Matcher m = java.util.regex.Pattern.compile( "^([a-z0-9:]+?):(?:@)?//([^/;?]*)([/;?].*)?$" ).matcher( lower );
    if ( m.matches() ) {
      return m.group( 2 ).matches( "([a-z0-9._-]+|\\[[0-9a-f:.]+\\])(:\\d+)?" )
        && !java.util.regex.Pattern.compile( "[;?&]\\s*(host|pghost|servername|server|port|pgport|portnumber)\\s*=" ).matcher( lower ).find();
    }
    if ( lower.matches( "^oracle:thin:@[a-z0-9._-]+(:\\d+)?[:/][^,()]+$" ) ) {
      return true;
    }
    // in-memory databases: no host to resolve
    return lower.matches( "^(hsqldb:mem:|h2:mem:|derby:memory:).*" );
  }

  /**
   * The databases the internal names open, learned again every minute (and when the staging setting changes). A name
   * that can't be opened for a moment keeps the database it opened last, rather than being forgotten.
   */
  private Set<String> known() {
    String s = stagingName();
    long now = clock.getAsLong();
    Set<String> d = databases;
    if ( d != null && now - learned < CACHE_MILLIS && java.util.Objects.equals( s, learnedStaging ) ) {
      return d;
    }
    List<String> names = new java.util.ArrayList<>( NAMES );
    if ( s != null && !s.isBlank() ) {
      names.add( s );
    }
    java.util.Map<String, Set<String>> found = new java.util.HashMap<>();
    for ( String n : names ) {
      try ( Connection c = ( NAMES.contains( n ) ? server : raw ).open( n ) ) {
        Set<String> db = c == null ? Set.of() : identity( c );
        if ( !db.isEmpty() ) {
          found.put( n, db );
        }
      } catch ( SQLException | RuntimeException e ) {
        Set<String> last = lastKnown.get( n );
        if ( last != null ) {
          found.put( n, last );
          LOG.warn( "Internal connection " + n + " couldn't be opened; still refusing the database it opened last" );
        }
        LOG.debug( "Internal connection " + n + " isn't available", e );
      }
    }
    lastKnown.putAll( found );
    Set<String> all = new HashSet<>();
    found.values().forEach( all::addAll );
    databases = Set.copyOf( all );
    learned = now;
    learnedStaging = s;
    return databases;
  }
}
