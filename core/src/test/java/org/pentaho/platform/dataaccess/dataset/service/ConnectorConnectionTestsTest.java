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

package org.pentaho.platform.dataaccess.dataset.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.sql.Connection;
import java.sql.Driver;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.database.dialect.GenericDatabaseDialect;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.DatabaseType;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.StandaloneSession;
import org.pentaho.platform.engine.security.secrets.ServerSecrets;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.ConnectorSecrets;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.IConnectorDialect;

/**
 * CWBA-621: Test connection for connections of a connector plugin. An H2 test connector (a dialect like the platform's
 * {@code ConnectorDialect}, over H2's driver): the connector's own driver and settings are used, a saved secret only for
 * the saved destination, the answer is only a reason, and a connector that isn't loaded is a driver problem.
 */
public class ConnectorConnectionTestsTest {

  private static final String SECRET = "h2-secret-of-the-saved-one";

  @Rule
  public TemporaryFolder tmp = new TemporaryFolder();

  private final H2Connector connector = new H2Connector();
  private DatabaseConnection stored;
  private Connection keepOpen;
  private boolean mayManage = true;

  /** The H2 test connector: {@code jdbc:h2:mem:{database}}, settings database and user, secret password and token. */
  static final class H2Connector extends GenericDatabaseDialect implements IConnectorDialect {
    private static final long serialVersionUID = 1L;
    boolean loaded = true;
    Driver driver;
    final List<Properties> sent = new java.util.ArrayList<>();

    @Override
    public String connectorId() {
      return "h2";
    }

    @Override
    public Driver connectorDriver() {
      return driver != null ? driver : new org.h2.Driver();
    }

    @Override
    public boolean isUsable() {
      return loaded;
    }

    @Override
    public String getURL( IDatabaseConnection c ) {
      return "jdbc:h2:mem:" + c.getDatabaseName();
    }

    @Override
    public String getURLWithExtraOptions( IDatabaseConnection c ) {
      return getURL( c );
    }

    @Override
    public Set<String> secretProperties() {
      return Set.of( "password", "token" );
    }

    @Override
    public Map<String, String> settings( IDatabaseConnection c ) {
      Map<String, String> s = new LinkedHashMap<>();
      s.put( "database", String.valueOf( c.getDatabaseName() ) );
      s.put( "user", String.valueOf( c.getUsername() ) );
      return s;
    }

    @Override
    public Properties connectionProperties( IDatabaseConnection c ) {
      Properties p = new Properties();
      p.put( "user", c.getUsername() );
      String password = ConnectorSecrets.reveal( c, "password" );
      p.put( "password", password == null ? "" : password );
      String token = ConnectorSecrets.reveal( c, "token" );
      Properties seen = new Properties();
      seen.putAll( p );
      if ( token != null && !token.isEmpty() ) {
        seen.put( "token", token );
      }
      sent.add( seen );
      return p; // H2 knows no token setting
    }
  }

  @Before
  public void setUp() throws Exception {
    System.setProperty( ServerSecrets.KEY_FILE_PROPERTY, tmp.getRoot().toPath().resolve( "secrets.key" ).toString() );
    PentahoSessionHolder.setSession( new StandaloneSession( "ann" ) );
    // H2 makes the database with the first sign-in; kept open so it stays
    Properties first = new Properties();
    first.put( "user", "ann" );
    first.put( "password", SECRET );
    keepOpen = new org.h2.Driver().connect( "jdbc:h2:mem:sales", first );
    stored = connection();
    stored.setPassword( SECRET );
    stored.getAttributes().put( "token", "tok-saved" );
    ConnectorSecrets.beforeSave( connector, stored, null );
    assertTrue( ConnectorSecrets.isSealed( stored.getPassword() ) );
  }

  @After
  public void tearDown() throws Exception {
    keepOpen.close();
    System.clearProperty( ServerSecrets.KEY_FILE_PROPERTY );
  }

  private static DatabaseConnection connection() {
    DatabaseConnection c = new DatabaseConnection();
    c.setName( "Sales" );
    c.setDatabaseType( new DatabaseType( "H2 (test connector)", "CONNECTOR_H2", List.of( DatabaseAccessType.NATIVE ), -1, "" ) );
    c.setAccessType( DatabaseAccessType.NATIVE );
    c.setDatabaseName( "sales" );
    c.setUsername( "ann" );
    c.setAttributes( new TreeMap<>() );
    c.setExtraOptions( new TreeMap<>() );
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
    }, name -> stored != null && name.equals( stored.getName() ) ? stored : null, opener, timeoutMillis,
      c -> "CONNECTOR_H2".equals( c.getDatabaseType().getShortName() ) ? connector : null );
  }

  private ConnectionTests real() {
    return tests( null, 10_000 );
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

  @Test
  public void theConnectorsDriverSignsInWithTheTypedPassword() {
    DatabaseConnection right = connection();
    right.setPassword( SECRET );
    assertTrue( real().test( right ).isConnected() );
    DatabaseConnection wrong = connection();
    wrong.setPassword( "not-it" );
    assertEquals( "sign-in", real().test( wrong ).getReason() );
  }

  @Test
  public void theSavedSecretsAreUsedForTheSavedDestination() {
    DatabaseConnection blank = connection();
    blank.setPassword( "" );
    assertTrue( real().test( blank ).isConnected() );
    assertEquals( "the saved token went to the driver too", "tok-saved", connector.sent.get( 0 ).get( "token" ) );

    // sent back as the masked GET shows it: the same
    DatabaseConnection echoed = connection();
    echoed.setPassword( null );
    echoed.getAttributes().put( "token", "" );
    assertTrue( real().test( echoed ).isConnected() );
  }

  @Test
  public void theSavedSecretsGoNowhereElse() {
    Map<String, Consumer<DatabaseConnection>> changes = new LinkedHashMap<>();
    changes.put( "database", c -> c.setDatabaseName( "elsewhere" ) );
    changes.put( "user", c -> c.setUsername( "bob" ) );
    changes.forEach( ( what, change ) -> {
      DatabaseConnection c = connection();
      change.accept( c );
      DatasetApiException e = refused( () -> real().test( c ) );
      assertEquals( what, Code.VALIDATION_FAILED, e.getCode() );
      assertTrue( what, Set.of( "password", "token" ).contains( e.getPath() ) );
      assertFalse( what, e.getMessage().contains( SECRET ) );
    } );
    assertTrue( "nothing was opened", connector.sent.isEmpty() );
  }

  @Test
  public void aStoredValueOfAnotherConnectionOrAChosenSecretsIdDoesNotDecrypt() {
    DatabaseConnection other = connection();
    other.setName( "Other" );
    other.setPassword( "pw-of-another" );
    ConnectorSecrets.beforeSave( connector, other, null );

    DatabaseConnection forged = connection();
    forged.setPassword( other.getPassword() );
    assertEquals( Code.VALIDATION_FAILED, refused( () -> real().test( forged ) ).getCode() );

    // a new connection can't borrow a saved one's secrets id
    DatabaseConnection unsaved = connection();
    unsaved.setName( "New" );
    unsaved.setPassword( other.getPassword() );
    unsaved.getAttributes().put( ConnectorSecrets.SECRETS_ID, other.getAttributes().get( ConnectorSecrets.SECRETS_ID ) );
    assertEquals( Code.VALIDATION_FAILED, refused( () -> real().test( unsaved ) ).getCode() );
  }

  @Test
  public void aConnectorThatIsNotLoadedIsADriverProblem() {
    connector.loaded = false;
    DatabaseConnection c = connection();
    c.setPassword( SECRET );
    assertEquals( "driver", real().test( c ).getReason() );
  }

  @Test
  public void onlyThoseWhoManageDataSourcesMayTest() {
    mayManage = false;
    DatabaseConnection c = connection();
    assertEquals( Code.FORBIDDEN, refused( () -> real().test( c ) ).getCode() );
    assertTrue( connector.sent.isEmpty() );
  }

  @Test
  public void aConnectorThatNeverAnswersIsATimeoutAndTheAnswerIsOnlyTheReason() throws Exception {
    DatabaseConnection c = connection();
    c.setPassword( "" );
    ConnectionTests.Result result = tests( x -> {
      Thread.sleep( 5_000 );
      return null;
    }, 300 ).test( c );
    assertEquals( "timeout", result.getReason() );
    assertEquals( "{\"connected\":false,\"reason\":\"timeout\"}",
      new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString( result ) );
  }

  /**
   * A driver that opens without signing in, as ClickHouse's does over HTTP: the connection opens, isn't valid, and its
   * first query fails with {@code failure} (null: the query works).
   */
  private static Driver lazy( java.sql.SQLException failure ) {
    return (Driver) java.lang.reflect.Proxy.newProxyInstance( Driver.class.getClassLoader(), new Class<?>[] { Driver.class },
      ( d, m, a ) -> switch ( m.getName() ) {
        case "connect" -> java.lang.reflect.Proxy.newProxyInstance( Driver.class.getClassLoader(),
          new Class<?>[] { Connection.class }, ( c, cm, ca ) -> switch ( cm.getName() ) {
            case "isValid" -> false;
            case "createStatement" -> java.lang.reflect.Proxy.newProxyInstance( Driver.class.getClassLoader(),
              new Class<?>[] { java.sql.Statement.class }, ( st, sm, sa ) -> {
                if ( sm.getName().equals( "execute" ) && failure != null ) {
                  throw failure;
                }
                return sm.getName().equals( "execute" ) ? Boolean.TRUE : null;
              } );
            case "isClosed" -> false;
            default -> null;
          } );
        case "acceptsURL" -> true;
        default -> null;
      } );
  }

  @Test
  public void aDriverThatOpensWithoutSigningInIsStillCheckedForTheSignIn() {
    DatabaseConnection c = connection();
    c.setPassword( "not-it" );
    connector.driver = lazy( new java.sql.SQLException( "Authentication failed", "22000", 516 ) );
    try {
      assertEquals( "sign-in", real().test( c ).getReason() );
      connector.driver = lazy( null );
      assertTrue( "isValid said no, but a plain query works", real().test( c ).isConnected() );
    } finally {
      connector.driver = null;
    }
  }
}
