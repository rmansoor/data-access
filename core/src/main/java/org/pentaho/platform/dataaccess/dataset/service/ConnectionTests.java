/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.database.IDatabaseDialect;
import org.pentaho.database.dialect.GenericDatabaseDialect;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.DatabaseConnectionReaderWriter;
import org.pentaho.database.service.DatabaseDialectService;
import org.pentaho.di.core.variables.Variables;
import org.pentaho.platform.api.data.IDBDatasourceService;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.datasource.utils.Base64PasswordUtils;
import org.pentaho.platform.dataaccess.datasource.utils.DatabaseConnectionUtils;
import org.pentaho.platform.dataaccess.datasource.wizard.service.ConnectionServiceException;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.ConnectionServiceImpl;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.api.data.IConnectorSecrets;
import org.pentaho.platform.api.data.IConnectorDialect;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Tries a database connection before it is saved (CWBA-438): opens it once and closes it. No SQL is run.
 *
 * <p>The password of a saved connection is only sent to where that connection goes. When none is typed, the saved one is
 * used if everything that decides the address is the same as in the saved connection; otherwise the caller has to type it.
 * What comes back is a {@link Reason}, never the driver's own text, which can repeat the address or the password.
 *
 * <p>Connections of a connector plugin (CWBA-621) open with the connector's own driver and settings, and their saved
 * secrets (CWBA-620) are used under the same rule: only for the same destination. Every test writes one line to the
 * server log: who, which type, and the outcome; never a value.
 */
public class ConnectionTests {

  private static final Log LOG = LogFactory.getLog( ConnectionTests.class );

  /** Why a connection couldn't be opened; clients switch on these, so never rename one. */
  public enum Reason {
    /** The database refused the user name or password. */
    SIGN_IN,
    /** The server answered, but has no database of that name. */
    DATABASE,
    /** Nothing answered at that host and port. */
    UNREACHABLE,
    /** No answer in time. */
    TIMEOUT,
    /** This server doesn't have the driver. */
    DRIVER,
    /** CWBA-1407: TLS failed: a TLS error, or the database answered that it doesn't support TLS. */
    TLS,
    /** CWBA-1407: the database refused the connection for another reason (access rules, too many connections). */
    REFUSED,
    /** CWBA-1407: the connector refused the database file's path: it isn't inside the connector's folder. */
    PATH,
    /** Anything else. */
    OTHER;

    /** "SIGN_IN" -> "sign-in", the form used in JSON. */
    public String wire() {
      return name().toLowerCase( java.util.Locale.ROOT ).replace( '_', '-' );
    }
  }

  /** {@code {"connected": true}}, or {@code {"connected": false, "reason": "sign-in"}}. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "connected", "reason" } )
  public static final class Result {
    private final Reason reason;

    Result( Reason reason ) {
      this.reason = reason;
    }

    public boolean isConnected() {
      return reason == null;
    }

    public String getReason() {
      return reason == null ? null : reason.wire();
    }
  }

  /** Opens a connection whose password and variables are filled in. */
  @FunctionalInterface
  interface Opener {
    Connection open( IDatabaseConnection connection ) throws Exception;
  }

  private static final int TIMEOUT_SECONDS = 15;
  private static final int AT_ONCE = 4;
  private static final int AT_ONCE_PER_USER = 2;
  /** A test that timed out keeps its place until its driver gives up, or this long: some never do. */
  private static final int ABANDONED_SECONDS = 300;

  private static final ScheduledExecutorService ABANDONED = Executors.newSingleThreadScheduledExecutor( r -> {
    Thread t = new Thread( r, "connection-test-limits" );
    t.setDaemon( true );
    return t;
  } );

  private final DatasetPermissions permissions;
  private final Function<String, IDatabaseConnection> saved;
  private final Opener opener;
  private final long timeoutMillis;
  private final DatabaseDialectService dialects = new DatabaseDialectService( false );
  /** A connection's dialect; null when its type is unknown. */
  private final Function<IDatabaseConnection, IDatabaseDialect> dialectOf;
  /** Tests running now, by user. */
  private final Map<String, Integer> running = new HashMap<>();

  /** For the platform: the shared data-access permissions and the server's saved connections. */
  public ConnectionTests() {
    this( new PlatformDatasetPermissions(), ConnectionTests::savedConnection, null, TimeUnit.SECONDS.toMillis( TIMEOUT_SECONDS ) );
  }

  /**
   * @param saved  a saved connection by name with its password, or null when there is none
   * @param opener null for a real connection
   */
  ConnectionTests( DatasetPermissions permissions, Function<String, IDatabaseConnection> saved, Opener opener, long timeoutMillis ) {
    this( permissions, saved, opener, timeoutMillis, null );
  }

  /** @param dialectOf null for the server's dialects (built-in types and connector plugins) */
  ConnectionTests( DatasetPermissions permissions, Function<String, IDatabaseConnection> saved, Opener opener, long timeoutMillis,
                   Function<IDatabaseConnection, IDatabaseDialect> dialectOf ) {
    this.dialectOf = dialectOf == null ? dialects::getDialect : dialectOf;
    this.permissions = permissions;
    this.saved = saved;
    this.opener = opener == null ? this::open : opener;
    this.timeoutMillis = timeoutMillis;
  }

  /**
   * CWBA-1441: tries the saved connection of that name as it is stored, with its stored password and secrets. Saves
   * nothing. {@code NOT_FOUND} when there is no such connection.
   */
  public Result testSaved( String name ) {
    if ( !permissions.canManage() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "You don't have permission to test database connections" );
    }
    if ( name == null || name.isBlank() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Name the saved connection to test" );
    }
    IDatabaseConnection found = saved.apply( name );
    if ( found == null ) {
      throw new DatasetApiException( Code.NOT_FOUND, "There is no saved connection of that name" );
    }
    // A copy, as the editor sends it: the saved object is never changed. With the password left blank, the stored
    // password and secrets come back through the editor's own rule (the address is the saved one).
    DatabaseConnection copy = copyOf( found );
    copy.setPassword( null );
    return test( copy );
  }

  private static DatabaseConnection copyOf( IDatabaseConnection found ) {
    try {
      java.io.ByteArrayOutputStream json = new java.io.ByteArrayOutputStream();
      DatabaseConnectionReaderWriter rw = new DatabaseConnectionReaderWriter();
      rw.writeTo( (DatabaseConnection) found, DatabaseConnection.class, null, null, null, null, json );
      return rw.readFrom( DatabaseConnection.class, null, null, null, null, new java.io.ByteArrayInputStream( json.toByteArray() ) );
    } catch ( java.io.IOException | ClassCastException e ) {
      throw new DatasetApiException( Code.INTERNAL, "The server couldn't read the saved connection; see the server log" );
    }
  }

  /** Tries {@code connection}, as the connection editor would save it. Changes it: fills in the password and variables. */
  public Result test( DatabaseConnection connection ) {
    if ( !permissions.canManage() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "You don't have permission to test database connections" );
    }
    if ( connection == null ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Send the connection to test" );
    }
    if ( connection.getAccessType() == null ) {
      throw invalid( "accessType", "Choose how to connect: native (JDBC) or JNDI" );
    }
    if ( connection.getAccessType() != DatabaseAccessType.JNDI ) {
      if ( dialect( connection ) == null ) {
        String type = connection.getDatabaseType() == null ? null : connection.getDatabaseType().getShortName();
        if ( type != null && !type.isBlank() ) {
          // CWBA-999: a saved connection keeps a type this server doesn't offer (Firebird, IBM i, ... whose drivers
          // Helix no longer ships, CWBA-631): say its driver isn't installed
          throw invalid( "databaseType", "This server has no driver for the database type " + type
            + ": it isn't installed. Install its connector (Administration > Plugins), or choose another type" );
        }
        throw invalid( "databaseType", "Choose a database type this server knows" );
      }
      // The dialects need both, and a client may leave them out
      if ( connection.getAttributes() == null ) {
        connection.setAttributes( new HashMap<>() );
      }
      if ( connection.getExtraOptions() == null ) {
        connection.setExtraOptions( new HashMap<>() );
      }
      if ( dialect( connection ) instanceof IConnectorDialect connector ) {
        fillInSecrets( connector, connection );
      } else {
        fillInPassword( connection );
      }
    }
    DatabaseConnectionUtils.applyEnvironmentSubstitution( connection, Variables.getADefaultVariableSpace() );
    Result result = run( connection );
    audit( connection, result );
    return result;
  }

  /** One line per test: who, which type, the outcome. Never the address, the user or a secret. */
  private static void audit( IDatabaseConnection connection, Result result ) {
    String user = PentahoSessionHolder.getSession() == null ? "?" : String.valueOf( PentahoSessionHolder.getSession().getName() );
    String type = connection.getDatabaseType() == null ? String.valueOf( connection.getAccessType() )
      : connection.getDatabaseType().getShortName();
    String line = "Connection test by " + user + " (" + type + "): " + ( result.isConnected() ? "connected" : result.getReason() );
    if ( result.isConnected() ) {
      LOG.info( line );
    } else {
      LOG.warn( line );
    }
  }

  // ---- a connector connection's saved secrets (CWBA-620, CWBA-621)

  /**
   * Fills in the saved secrets that weren't typed, only for the saved connection's destination (the connector's rule:
   * the same non-secret settings). A value sent encrypted must be the saved one. The secrets id never comes from the
   * client: it is the saved connection's, when a saved secret is used.
   */
  private void fillInSecrets( IConnectorDialect connector, DatabaseConnection connection ) {
    IConnectorSecrets secrets = PentahoSystem.required( IConnectorSecrets.class );
    connection.setPassword( typedPassword( connection.getPassword() ) );
    connection.getAttributes().remove( IConnectorSecrets.SECRETS_ID );
    IDatabaseConnection old = connection.getName() == null || connection.getName().isBlank() ? null : saved.apply( connection.getName() );
    String oldId = old == null || old.getAttributes() == null ? null : old.getAttributes().get( IConnectorSecrets.SECRETS_ID );
    Boolean same = null;
    boolean usedSaved = false;
    for ( String name : connector.secretProperties() ) {
      String sent = secrets.stored( connection, name );
      if ( sent != null && !sent.isEmpty() && !secrets.isSealed( sent ) ) {
        continue; // typed
      }
      String kept = oldId == null || oldId.isBlank() ? null : secrets.stored( old, name );
      if ( !secrets.isSealed( kept ) || ( secrets.isSealed( sent ) && !sent.equals( kept ) ) ) {
        if ( secrets.isSealed( sent ) ) {
          throw invalid( name, "Type " + name + " to test this connection" );
        }
        continue; // none saved: tested without it
      }
      if ( same == null ) {
        same = secrets.sameDestination( connector, connection, old );
      }
      if ( !same ) {
        throw invalid( name, "The saved " + name + " is only used for the saved connection's settings. Type it to test these" );
      }
      if ( IConnectorSecrets.PASSWORD.equals( name ) ) {
        connection.setPassword( kept );
      } else {
        connection.getAttributes().put( name, kept );
      }
      usedSaved = true;
    }
    if ( usedSaved ) {
      connection.getAttributes().put( IConnectorSecrets.SECRETS_ID, oldId );
    }
  }

  // ---- the saved password

  private void fillInPassword( DatabaseConnection connection ) {
    String typed = typedPassword( connection.getPassword() );
    connection.setPassword( typed );
    if ( !typed.isEmpty() || connection.getName() == null || connection.getName().isBlank() ) {
      return;
    }
    IDatabaseConnection old = saved.apply( connection.getName() );
    if ( old == null || old.getPassword() == null || old.getPassword().isEmpty() ) {
      return;
    }
    if ( !sameAddress( connection, old ) ) {
      throw invalid( "password", "The saved password is only used for the saved connection's address and options. Type the password to test these" );
    }
    connection.setPassword( old.getPassword() );
  }

  private static String typedPassword( String sent ) {
    try {
      String password = Base64PasswordUtils.decodePassword( sent );
      return password == null ? "" : password;
    } catch ( IllegalArgumentException notBase64 ) {
      return sent;
    }
  }

  /**
   * Whether both connections go to the same place in the same way. Any difference counts, also one that may be harmless:
   * the cost is typing the password once. Variables are compared as written, so equal text also means equal values.
   */
  private boolean sameAddress( IDatabaseConnection a, IDatabaseConnection b ) {
    return b.getAccessType() == a.getAccessType()
      && b.getDatabaseType() != null && Objects.equals( a.getDatabaseType().getShortName(), b.getDatabaseType().getShortName() )
      && same( a.getHostname(), b.getHostname() )
      && same( a.getDatabasePort(), b.getDatabasePort() )
      && same( a.getDatabaseName(), b.getDatabaseName() )
      && same( a.getConnectionId(), b.getConnectionId() )
      && same( a.getInformixServername(), b.getInformixServername() )
      && same( a.getSQLServerInstance(), b.getSQLServerInstance() )
      && settings( a.getAttributes() ).equals( settings( b.getAttributes() ) )
      && settings( a.getExtraOptions() ).equals( settings( b.getExtraOptions() ) )
      && target( a ) != null && target( a ).equals( target( b ) );
  }

  private static boolean same( String a, String b ) {
    return Objects.toString( a, "" ).trim().equals( Objects.toString( b, "" ).trim() );
  }

  /** Without empty settings, which mean the same as settings that aren't there. */
  private static Map<String, String> settings( Map<String, String> all ) {
    Map<String, String> set = new TreeMap<>();
    if ( all != null ) {
      all.forEach( ( name, value ) -> {
        if ( name != null && value != null && !value.isEmpty() ) {
          set.put( name, value );
        }
      } );
    }
    return set;
  }

  /** The driver and the address it gets: what finally decides where the password goes. Null when there is none. */
  private List<String> target( IDatabaseConnection connection ) {
    try {
      String url = dialect( connection ).getURLWithExtraOptions( connection );
      return url == null || url.isBlank() ? null : List.of( String.valueOf( driverClass( connection ) ), url );
    } catch ( Exception noAddress ) {
      return null;
    }
  }

  private static IDatabaseConnection savedConnection( String name ) {
    try {
      return new ConnectionServiceImpl().getConnectionByName( name );
    } catch ( ConnectionServiceException e ) {
      if ( e.getStatusCode() == 404 ) {
        return null;
      }
      throw new DatasetApiException( Code.INTERNAL, "The server couldn't read the saved connection; see the server log" );
    }
  }

  // ---- running it

  private Result run( IDatabaseConnection connection ) {
    String user = PentahoSessionHolder.getSession() == null ? "" : String.valueOf( PentahoSessionHolder.getSession().getName() );
    Runnable leave = enter( user );
    FutureTask<Result> task = new FutureTask<>( () -> {
      try {
        return attempt( connection );
      } finally {
        leave.run();
      }
    } );
    // A new thread each time: it inherits this request's session and class loader, and nobody else's.
    Thread thread = new Thread( task, "connection-test" );
    thread.setDaemon( true );
    thread.start();
    try {
      return task.get( timeoutMillis, TimeUnit.MILLISECONDS );
    } catch ( TimeoutException e ) {
      thread.interrupt();
      ABANDONED.schedule( leave, ABANDONED_SECONDS, TimeUnit.SECONDS );
      return new Result( Reason.TIMEOUT );
    } catch ( InterruptedException e ) {
      thread.interrupt();
      ABANDONED.schedule( leave, ABANDONED_SECONDS, TimeUnit.SECONDS );
      Thread.currentThread().interrupt();
      return new Result( Reason.OTHER );
    } catch ( java.util.concurrent.ExecutionException e ) {
      return new Result( Reason.OTHER );
    }
  }

  /** Takes a place for a test of this user, and gives what frees it again (once, however often it is called). */
  private Runnable enter( String user ) {
    synchronized ( running ) {
      int all = running.values().stream().mapToInt( Integer::intValue ).sum();
      if ( all >= AT_ONCE || running.getOrDefault( user, 0 ) >= AT_ONCE_PER_USER ) {
        throw new DatasetApiException( Code.BUSY, "Other connection tests are still running. Try again in a moment" );
      }
      running.merge( user, 1, Integer::sum );
    }
    AtomicBoolean left = new AtomicBoolean();
    return () -> {
      if ( left.compareAndSet( false, true ) ) {
        synchronized ( running ) {
          running.computeIfPresent( user, ( u, n ) -> n > 1 ? n - 1 : null );
        }
      }
    };
  }

  private Result attempt( IDatabaseConnection connection ) {
    try ( Connection open = opener.open( connection ) ) {
      return new Result( open == null ? Reason.OTHER : null );
    } catch ( Throwable t ) { // drivers also fail with errors, such as a class that is missing
      return new Result( reason( t ) );
    }
  }

  private Connection open( IDatabaseConnection connection ) throws Exception {
    if ( connection.getAccessType() == DatabaseAccessType.JNDI ) {
      return PentahoSystem.get( IDBDatasourceService.class, PentahoSessionHolder.getSession() )
        .getDataSource( connection.getDatabaseName() ).getConnection();
    }
    if ( dialect( connection ) instanceof IConnectorDialect connector ) {
      // the connector's own driver and settings, the secrets decrypted only here; never Class.forName or DriverManager
      if ( !connector.isUsable() ) {
        throw new ClassNotFoundException( "the connector isn't loaded" );
      }
      Connection open = connector.connectorDriver().connect( connector.getURLWithExtraOptions( connection ),
        connector.connectionProperties( connection ) );
      return open == null ? null : checked( open );
    }
    List<String> target = target( connection );
    if ( target == null ) {
      throw new SQLException( "no address" );
    }
    // Not through DriverManager: the first driver that accepts an address would get the password, whichever it is.
    Class<?> driver = Class.forName( target.get( 0 ), false, ConnectionTests.class.getClassLoader() );
    if ( !Driver.class.isAssignableFrom( driver ) ) {
      throw new ClassNotFoundException( "not a driver" );
    }
    Properties login = new Properties();
    if ( connection.getUsername() != null && !connection.getUsername().isEmpty() ) {
      login.put( "user", connection.getUsername() );
    }
    login.put( "password", Objects.toString( connection.getPassword(), "" ) );
    // null when the driver doesn't know this kind of address
    return ( (Driver) driver.getDeclaredConstructor().newInstance() ).connect( target.get( 1 ), login );
  }

  private IDatabaseDialect dialect( IDatabaseConnection connection ) {
    return connection.getDatabaseType() == null || connection.getDatabaseType().getShortName() == null ? null : dialectOf.apply( connection );
  }

  private String driverClass( IDatabaseConnection connection ) {
    return "GENERIC".equals( connection.getDatabaseType().getShortName() )
      ? connection.getAttributes().get( GenericDatabaseDialect.ATTRIBUTE_CUSTOM_DRIVER_CLASS ) : dialect( connection ).getNativeDriver();
  }

  /** From the standard SQL states, the codes of the databases that don't use them, and the network errors underneath. */
  /**
   * Some drivers (ClickHouse's, over HTTP) open a connection without signing in, so a wrong password would "connect".
   * The connection must also be usable: when the driver says it isn't, a plain query finds out why (sign-in, ...).
   */
  private Connection checked( Connection open ) throws SQLException {
    boolean valid;
    try {
      valid = open.isValid( (int) Math.max( 1, Math.min( 30, timeoutMillis / 1000 ) ) );
    } catch ( SQLException | AbstractMethodError | UnsupportedOperationException e ) {
      return open; // the driver can't tell; the connection opened
    }
    if ( valid ) {
      return open;
    }
    try ( java.sql.Statement s = open.createStatement() ) {
      s.execute( "SELECT 1" ); // some databases need FROM DUAL: then their own error is the reason
      return open;
    } catch ( SQLException | RuntimeException e ) {
      open.close();
      throw e;
    }
  }

  /** CWBA-1407: the SQLState the SQLite and DuckDB connectors give a database file path they refuse. */
  static final String PATH_REFUSED = "HXP01";
  /** The SQL standard's "connection rejected" (pgjdbc's CONNECTION_REJECTED). */
  static final String REJECTED = "08004";
  /** pgjdbc's text for a server without TLS when the connection requires it (English; other languages give REFUSED). */
  static final String PG_NO_TLS = "The server does not support SSL";

  static Reason reason( Throwable failure ) {
    Reason reason = Reason.OTHER;
    int depth = 0;
    for ( Throwable t = failure; t != null && depth < 20; t = t.getCause(), depth++ ) {
      if ( t instanceof ClassNotFoundException || t instanceof LinkageError ) {
        return Reason.DRIVER;
      }
      if ( t instanceof javax.net.ssl.SSLException ) {
        return Reason.TLS;
      }
      if ( t instanceof SQLException && PATH_REFUSED.equals( ( (SQLException) t ).getSQLState() ) ) {
        return Reason.PATH;
      }
      if ( t instanceof SQLException && REJECTED.equals( ( (SQLException) t ).getSQLState() ) && reason == Reason.OTHER ) {
        String text = Objects.toString( t.getMessage(), "" );
        reason = text.startsWith( PG_NO_TLS ) ? Reason.TLS : Reason.REFUSED;
        continue;
      }
      if ( t instanceof SocketTimeoutException ) {
        return Reason.TIMEOUT;
      }
      if ( t instanceof UnknownHostException || t instanceof ConnectException || t instanceof NoRouteToHostException ) {
        return Reason.UNREACHABLE;
      }
      if ( t instanceof SQLException && reason == Reason.OTHER ) {
        String state = Objects.toString( ( (SQLException) t ).getSQLState(), "" );
        int code = ( (SQLException) t ).getErrorCode();
        if ( state.startsWith( "28" ) || code == 18456 /* SQL Server */ || code == 1017 /* Oracle */
          || code == 516 /* ClickHouse */ ) {
          reason = Reason.SIGN_IN;
        } else if ( state.equals( "3D000" ) || code == 1049 /* MySQL */ || code == 4060 /* SQL Server */ || code == 12505 || code == 12514 /* Oracle */ ) {
          reason = Reason.DATABASE;
        } else if ( state.startsWith( "08" ) ) {
          reason = Reason.UNREACHABLE;
        }
      } else if ( t instanceof IOException && reason == Reason.OTHER ) {
        reason = Reason.UNREACHABLE;
      }
    }
    return reason;
  }

  private static DatasetApiException invalid( String field, String message ) {
    return new DatasetApiException( Code.VALIDATION_FAILED, field, message,
      List.of( new org.pentaho.platform.dataaccess.dataset.DatasetProblem( field, message ) ), null );
  }
}
