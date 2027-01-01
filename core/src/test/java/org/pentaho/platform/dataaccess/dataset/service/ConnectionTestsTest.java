/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import org.hsqldb.server.Server;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.database.dialect.GenericDatabaseDialect;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.DatabaseType;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.StandaloneSession;

import java.io.PrintWriter;
import java.io.Writer;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;

/** Connection tests (CWBA-438): who may, where a saved password goes, what comes back, and the limits. */
public class ConnectionTestsTest {

  private static final String SECRET = "s3cret-of-the-saved-one";
  private static Server database;
  private static int port;

  private DatabaseConnection stored;
  private final List<String> opened = new ArrayList<>();
  private boolean mayManage = true;

  @BeforeClass
  public static void startDatabase() throws Exception {
    port = freePort();
    database = new Server();
    database.setAddress( "127.0.0.1" );
    database.setPort( port );
    database.setDatabaseName( 0, "sales" );
    database.setDatabasePath( 0, "mem:connectiontests" );
    database.setSilent( true );
    database.setLogWriter( null );
    database.setErrWriter( new PrintWriter( Writer.nullWriter() ) );
    database.start();
    try ( Connection c = DriverManager.getConnection( "jdbc:hsqldb:hsql://127.0.0.1:" + port + "/sales", "SA", "" ) ) {
      c.createStatement().execute( "CREATE USER \"ann\" PASSWORD '" + SECRET + "'" );
    }
  }

  @AfterClass
  public static void stopDatabase() {
    database.stop();
  }

  @Before
  public void savedConnection() {
    PentahoSessionHolder.setSession( new StandaloneSession( "ann" ) );
    stored = connection();
    stored.setPassword( SECRET );
  }

  private static int freePort() throws Exception {
    try ( ServerSocket s = new ServerSocket( 0 ) ) {
      return s.getLocalPort();
    }
  }

  private static DatabaseConnection connection() {
    DatabaseConnection c = new DatabaseConnection();
    c.setName( "Sales" );
    c.setDatabaseType( new DatabaseType( "Hypersonic", "HYPERSONIC", List.of( DatabaseAccessType.NATIVE ), 9001, "" ) );
    c.setAccessType( DatabaseAccessType.NATIVE );
    c.setHostname( "127.0.0.1" );
    c.setDatabasePort( String.valueOf( port ) );
    c.setDatabaseName( "sales" );
    c.setUsername( "ann" );
    c.setAttributes( new TreeMap<>() );
    c.setExtraOptions( new TreeMap<>() );
    return c;
  }

  private static DatabaseConnection custom( String url, String driver ) {
    DatabaseConnection c = connection();
    c.setDatabaseType( new DatabaseType( "Generic database", "GENERIC", List.of( DatabaseAccessType.NATIVE ), 0, "" ) );
    c.getAttributes().put( GenericDatabaseDialect.ATTRIBUTE_CUSTOM_URL, url );
    c.getAttributes().put( GenericDatabaseDialect.ATTRIBUTE_CUSTOM_DRIVER_CLASS, driver );
    return c;
  }

  private ConnectionTests tests( ConnectionTests.Opener opener, long timeoutMillis ) {
    return new ConnectionTests( new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return mayManage;
      }
    }, name -> stored != null && name.equals( stored.getName() ) ? stored : null, opener, timeoutMillis );
  }

  /** With real drivers. */
  private ConnectionTests real() {
    return tests( null, 10_000 );
  }

  /** Records which password would go where, and connects to nothing. */
  private ConnectionTests recording() {
    return tests( c -> {
      opened.add( c.getUsername() + ":" + c.getPassword() + "@" + c.getHostname() );
      return mock( Connection.class );
    }, 10_000 );
  }

  private static DatasetApiException refused( Runnable test ) {
    try {
      test.run();
    } catch ( DatasetApiException e ) {
      return e;
    }
    fail( "not refused" );
    return null;
  }

  // ---- what people see

  @Test
  public void theRightPasswordConnectsAndAWrongOneIsASignInProblem() {
    DatabaseConnection right = connection();
    right.setPassword( SECRET );
    assertTrue( real().test( right ).isConnected() );

    DatabaseConnection wrong = connection();
    wrong.setPassword( "not-it" );
    assertEquals( "sign-in", real().test( wrong ).getReason() );
  }

  @Test
  public void aPasswordSentEncodedIsDecoded() {
    DatabaseConnection c = connection();
    c.setPassword( "ENC:" + Base64.getEncoder().encodeToString( SECRET.getBytes() ) );
    assertTrue( real().test( c ).isConnected() );
  }

  @Test
  public void nothingAtThatPortIsUnreachable() throws Exception {
    DatabaseConnection c = connection();
    c.setPassword( SECRET );
    c.setDatabasePort( String.valueOf( freePort() ) );
    assertEquals( "unreachable", real().test( c ).getReason() );
  }

  @Test
  public void aServerThatNeverAnswersIsATimeout() throws Exception {
    try ( ServerSocket silent = new ServerSocket( 0 ) ) {
      DatabaseConnection c = connection();
      c.setPassword( SECRET );
      c.setDatabasePort( String.valueOf( silent.getLocalPort() ) );
      long start = System.nanoTime();
      assertEquals( "timeout", tests( null, 700 ).test( c ).getReason() );
      assertTrue( TimeUnit.NANOSECONDS.toSeconds( System.nanoTime() - start ) < 5 );
    }
  }

  @Test
  public void aMissingDriverAndAClassThatIsNoDriverAreDriverProblems() {
    DatabaseConnection missing = custom( "jdbc:nosuch:x", "com.example.NoSuchDriver" );
    missing.setPassword( "x" );
    assertEquals( "driver", real().test( missing ).getReason() );
    DatabaseConnection noDriver = custom( "jdbc:nosuch:x", "java.util.ArrayList" );
    noDriver.setPassword( "x" );
    assertEquals( "driver", real().test( noDriver ).getReason() );
  }

  /**
   * CWBA-999: a saved connection keeps a type this server doesn't offer (pentaho-platform's DatabaseHelper), such as
   * Firebird or IBM i since CWBA-631. Its test says the driver isn't installed, as CWBA-631 promised.
   */
  @Test
  public void aTypeTheServerDoesNotOfferIsADriverProblem() {
    for ( String type : List.of( "FIREBIRD", "AS/400", "NOT_A_TYPE" ) ) {
      DatabaseConnection c = connection();
      c.setDatabaseType( new DatabaseType( type, type, List.of( DatabaseAccessType.NATIVE ), 0, "" ) );
      c.setPassword( "x" );
      DatasetApiException e = refused( () -> real().test( c ) );
      assertEquals( type, "databaseType", e.getPath() );
      assertTrue( e.getMessage(), e.getMessage().contains( "no driver for the database type " + type ) );
      assertTrue( e.getMessage(), e.getMessage().contains( "isn't installed" ) );
    }
  }

  @Test
  public void reasonsOfDatabasesThatDoNotUseTheStandardStates() {
    assertEquals( ConnectionTests.Reason.SIGN_IN, ConnectionTests.reason( new SQLException( "x", "28P01" ) ) );
    assertEquals( ConnectionTests.Reason.SIGN_IN, ConnectionTests.reason( new SQLException( "x", "S0001", 18456 ) ) );
    assertEquals( ConnectionTests.Reason.SIGN_IN, ConnectionTests.reason( new SQLException( "x", "72000", 1017 ) ) );
    assertEquals( ConnectionTests.Reason.DATABASE, ConnectionTests.reason( new SQLException( "x", "3D000" ) ) );
    assertEquals( ConnectionTests.Reason.DATABASE, ConnectionTests.reason( new SQLException( "x", "42000", 1049 ) ) );
    assertEquals( ConnectionTests.Reason.UNREACHABLE,
      ConnectionTests.reason( new SQLException( "x", "08001", new java.net.UnknownHostException( "h" ) ) ) );
    assertEquals( ConnectionTests.Reason.OTHER, ConnectionTests.reason( new SQLException( "x" ) ) );
  }

  /** CWBA-1407: TLS, a refused connection and a refused file path are told apart from "nothing answers". */
  @Test
  public void tlsRefusalsAndRefusedPathsHaveTheirOwnReasons() {
    // pgjdbc 42.7, sslmode=require against a server without TLS: PSQLException, SQLState 08004 (CONNECTION_REJECTED)
    assertEquals( ConnectionTests.Reason.TLS, ConnectionTests.reason( new SQLException( "The server does not support SSL.", "08004" ) ) );
    assertEquals( ConnectionTests.Reason.TLS, ConnectionTests.reason( new SQLException( "x", "08001",
      new javax.net.ssl.SSLHandshakeException( "PKIX path building failed" ) ) ) );
    // any other rejection: not TLS (pg_hba, too many connections)
    assertEquals( ConnectionTests.Reason.REFUSED, ConnectionTests.reason( new SQLException( "FATAL: too many connections", "08004" ) ) );
    assertEquals( ConnectionTests.Reason.PATH, ConnectionTests.reason( new SQLException(
      "SQLite: the database file must stay inside the SQLite folder", "HXP01" ) ) );
    assertEquals( ConnectionTests.Reason.PATH, ConnectionTests.reason( new RuntimeException( new SQLException( "x", "HXP01" ) ) ) );
    // unchanged
    assertEquals( ConnectionTests.Reason.UNREACHABLE, ConnectionTests.reason( new SQLException( "x", "08001" ) ) );
    assertEquals( ConnectionTests.Reason.UNREACHABLE,
      ConnectionTests.reason( new SQLException( "x", "08001", new java.net.ConnectException( "refused" ) ) ) );
    assertEquals( ConnectionTests.Reason.SIGN_IN, ConnectionTests.reason( new SQLException( "x", "28000" ) ) );
    assertEquals( "tls", ConnectionTests.Reason.TLS.wire() );
    assertEquals( "refused", ConnectionTests.Reason.REFUSED.wire() );
    assertEquals( "path", ConnectionTests.Reason.PATH.wire() );
  }

  @Test
  public void theAnswerNeverHasTheDriversText() throws Exception {
    DatabaseConnection c = connection();
    c.setPassword( "typed-one" );
    ConnectionTests.Result result = tests( x -> {
      throw new SQLException( "can't open jdbc:x?user=ann&password=" + x.getPassword(), "28000" );
    }, 10_000 ).test( c );
    assertEquals( "{\"connected\":false,\"reason\":\"sign-in\"}", json( result ) );
  }

  @Test
  public void anAnswerOfSuccessIsOnlyThat() throws Exception {
    DatabaseConnection c = connection();
    c.setPassword( SECRET );
    assertEquals( "{\"connected\":true}", json( recording().test( c ) ) );
  }

  private static String json( ConnectionTests.Result result ) throws Exception {
    return DatasetJson.mapper().valueToTree( result ).toString();
  }

  // ---- who may

  @Test
  public void withoutThePermissionNothingIsOpened() {
    mayManage = false;
    assertEquals( Code.FORBIDDEN, refused( () -> recording().test( connection() ) ).getCode() );
    assertTrue( opened.isEmpty() );
  }

  // ---- the saved password

  @Test
  public void theSavedPasswordIsUsedForTheSavedAddress() {
    assertTrue( real().test( connection() ).isConnected() );
    recording().test( connection() );
    assertEquals( List.of( "ann:" + SECRET + "@127.0.0.1" ), opened );
  }

  /** CWBA-1441: a saved connection is tested by name, as stored, with its stored password; nothing is changed. */
  @Test
  public void aSavedConnectionIsTestedByNameWithItsStoredPassword() {
    assertTrue( real().testSaved( "Sales" ).isConnected() );
    recording().testSaved( "Sales" );
    assertEquals( List.of( "ann:" + SECRET + "@127.0.0.1" ), opened );
    assertEquals( "the saved connection itself is not changed", SECRET, stored.getPassword() );
    assertEquals( DatasetApiException.Code.NOT_FOUND, refused( () -> real().testSaved( "Nothing" ) ).getCode() );
    mayManage = false;
    assertEquals( DatasetApiException.Code.FORBIDDEN, refused( () -> real().testSaved( "Sales" ) ).getCode() );
  }

  @Test
  public void emptySettingsAreTheSameAsNone() {
    DatabaseConnection c = connection();
    c.setAttributes( null );
    c.setExtraOptions( null );
    recording().test( c );
    DatabaseConnection empty = connection();
    empty.getAttributes().put( "UNUSED", "" );
    recording().test( empty );
    assertEquals( 2, opened.size() );
  }

  @Test
  public void anyChangeOfTheAddressNeedsThePasswordAgain() {
    Map<String, Consumer<DatabaseConnection>> changes = new TreeMap<>();
    changes.put( "host", c -> c.setHostname( "elsewhere.example.com" ) );
    changes.put( "port", c -> c.setDatabasePort( "9999" ) );
    changes.put( "database", c -> c.setDatabaseName( "other" ) );
    changes.put( "database that ends the address", c -> c.setDatabaseName( "sales;x=y" ) );
    changes.put( "type", c -> c.setDatabaseType( new DatabaseType( "PostgreSQL", "POSTGRESQL", List.of( DatabaseAccessType.NATIVE ), 5432, "" ) ) );
    changes.put( "extra option", c -> c.getExtraOptions().put( "HYPERSONIC.proxy", "elsewhere.example.com" ) );
    changes.put( "extra option that isn't in the address", c -> c.getExtraOptions().put( "MYSQL.proxy", "elsewhere.example.com" ) );
    changes.put( "attribute", c -> c.getAttributes().put( "SOMETHING", "else" ) );
    changes.put( "instance", c -> c.setSQLServerInstance( "other" ) );
    changes.put( "Informix server", c -> c.setInformixServername( "other" ) );
    changes.put( "connection id", c -> c.setConnectionId( "other" ) );
    changes.put( "access", c -> c.setAccessType( DatabaseAccessType.ODBC ) );
    changes.forEach( ( what, change ) -> {
      DatabaseConnection c = connection();
      change.accept( c );
      DatasetApiException e = refused( () -> recording().test( c ) );
      assertEquals( what, Code.VALIDATION_FAILED, e.getCode() );
      assertEquals( what, "password", e.getPath() );
      assertFalse( what, e.getMessage().contains( SECRET ) );
      assertTrue( what + " opened " + opened, opened.isEmpty() );
    } );
  }

  @Test
  public void aChangedCustomAddressOrDriverNeedsThePasswordAgain() {
    stored = custom( "jdbc:hsqldb:hsql://127.0.0.1/sales", "org.hsqldb.jdbc.JDBCDriver" );
    stored.setPassword( SECRET );
    recording().test( custom( "jdbc:hsqldb:hsql://127.0.0.1/sales", "org.hsqldb.jdbc.JDBCDriver" ) );
    assertEquals( "unchanged", 1, opened.size() );
    for ( DatabaseConnection changed : List.of( custom( "jdbc:hsqldb:hsql://elsewhere.example.com/sales", "org.hsqldb.jdbc.JDBCDriver" ),
      custom( "jdbc:hsqldb:hsql://127.0.0.1/sales", "com.example.Other" ) ) ) {
      assertEquals( "password", refused( () -> recording().test( changed ) ).getPath() );
    }
    assertEquals( 1, opened.size() );
  }

  @Test
  public void aSavedConnectionWithoutAnAddressOrTypeIsNeverTheSame() {
    stored = custom( "", "org.hsqldb.jdbc.JDBCDriver" );
    stored.getAttributes().remove( GenericDatabaseDialect.ATTRIBUTE_CUSTOM_URL );
    stored.setPassword( SECRET );
    DatabaseConnection c = custom( "", "org.hsqldb.jdbc.JDBCDriver" );
    c.getAttributes().remove( GenericDatabaseDialect.ATTRIBUTE_CUSTOM_URL );
    assertEquals( "password", refused( () -> recording().test( c ) ).getPath() );
    stored = connection();
    stored.setPassword( SECRET );
    stored.setDatabaseType( null );
    assertEquals( "password", refused( () -> recording().test( connection() ) ).getPath() );
    assertTrue( opened.isEmpty() );
  }

  @Test
  public void aTypeTheServerDoesNotKnowIsRefused() {
    DatabaseConnection c = typed();
    c.setDatabaseType( new DatabaseType( "Nothing", "NO_SUCH_TYPE", List.of( DatabaseAccessType.NATIVE ), 0, "" ) );
    assertEquals( "databaseType", refused( () -> recording().test( c ) ).getPath() );
    assertTrue( opened.isEmpty() );
  }

  @Test
  public void aTypedPasswordGoesWhereverThePersonSays() {
    DatabaseConnection c = connection();
    c.setHostname( "elsewhere.example.com" );
    c.setPassword( "typed" );
    recording().test( c );
    assertEquals( List.of( "ann:typed@elsewhere.example.com" ), opened );
  }

  @Test
  public void aNewConnectionOrASavedOneWithoutAPasswordGoesWithNone() {
    DatabaseConnection fresh = connection();
    fresh.setName( "Brand new" );
    recording().test( fresh );
    stored.setPassword( "" );
    DatabaseConnection moved = connection();
    moved.setHostname( "elsewhere.example.com" );
    recording().test( moved );
    assertEquals( List.of( "ann:@127.0.0.1", "ann:@elsewhere.example.com" ), opened );
  }

  @Test
  public void whenTheSavedConnectionCannotBeReadNothingIsOpened() {
    ConnectionTests tests = new ConnectionTests( new PlatformDatasetPermissions() {
      @Override
      public boolean canManage() {
        return true;
      }
    }, name -> {
      throw new DatasetApiException( Code.INTERNAL, "x" );
    }, c -> {
      opened.add( "opened" );
      return mock( Connection.class );
    }, 1000 );
    assertEquals( Code.INTERNAL, refused( () -> tests.test( connection() ) ).getCode() );
    assertTrue( opened.isEmpty() );
  }

  // ---- limits

  @Test
  public void onlyAFewRunAtOnceAndAFinishedOneMakesRoom() throws Exception {
    CountDownLatch finish = new CountDownLatch( 1 );
    CountDownLatch started = new CountDownLatch( 4 );
    ConnectionTests tests = tests( c -> {
      started.countDown();
      finish.await();
      return mock( Connection.class );
    }, 20_000 );
    List<Thread> waiting = new ArrayList<>();
    List<ConnectionTests.Result> results = java.util.Collections.synchronizedList( new ArrayList<>() );
    for ( String user : List.of( "ann", "ann", "bob", "bob" ) ) {
      Thread t = new Thread( () -> {
        PentahoSessionHolder.setSession( new StandaloneSession( user ) );
        results.add( tests.test( typed() ) );
      } );
      t.start();
      waiting.add( t );
    }
    assertTrue( started.await( 10, TimeUnit.SECONDS ) );
    PentahoSessionHolder.setSession( new StandaloneSession( "carl" ) );
    assertEquals( "the server's limit", Code.BUSY, refused( () -> tests.test( typed() ) ).getCode() );
    finish.countDown();
    for ( Thread t : waiting ) {
      t.join( 10_000 );
    }
    assertEquals( 4, results.size() );
    assertTrue( results.stream().allMatch( ConnectionTests.Result::isConnected ) );
    assertTrue( tests.test( typed() ).isConnected() );
  }

  @Test
  public void oneUserCannotTakeEveryPlaceAndATimedOutTestKeepsItsOwn() {
    CountDownLatch never = new CountDownLatch( 1 );
    ConnectionTests tests = tests( c -> {
      while ( true ) { // a driver that ignores being interrupted
        try {
          never.await();
          return null;
        } catch ( InterruptedException e ) {
          Thread.interrupted();
        }
      }
    }, 100 );
    assertEquals( "timeout", tests.test( typed() ).getReason() );
    assertEquals( "timeout", tests.test( typed() ).getReason() );
    DatasetApiException e = refused( () -> tests.test( typed() ) );
    assertEquals( Code.BUSY, e.getCode() );
    assertEquals( 429, e.getCode().getStatus() );
    PentahoSessionHolder.setSession( new StandaloneSession( "bob" ) );
    assertEquals( "another user still can", "timeout", tests.test( typed() ).getReason() );
    never.countDown();
  }

  private static DatabaseConnection typed() {
    DatabaseConnection c = connection();
    c.setPassword( "typed" );
    assertNotNull( c.getName() );
    return c;
  }
}
