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

package org.pentaho.platform.dataaccess.datasource.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.core.Response;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.DatabaseType;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.di.core.encryption.Encr;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.dataaccess.datasource.api.resources.JDBCDatasourceResource;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.ConnectionService;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.ConnectionServiceImpl;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.utils.UtilHtmlSanitizer;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.secrets.ServerSecrets;

/**
 * CWBA-620: a saved connector connection's password and secret settings appear in no GET answer, in clear or encrypted,
 * whatever the plugin's password settings say. The list of GET endpoints is checked too, so a new one has to be added
 * here (and masked) before the build passes.
 */
public class ConnectionSecretsInResponsesTest {

  private static final String PASSWORD = "pw-never-shown-7Qx";
  private static final String TOKEN = "tok-never-shown-9Zk";

  @Rule
  public TemporaryFolder tmp = new TemporaryFolder();

  private MockedStatic<PentahoSystem> system;
  private ConnectionServiceImpl impl;
  private final ObjectMapper json = new ObjectMapper();
  private final List<String> sealed = new ArrayList<>();

  @org.junit.BeforeClass
  public static void kettle() throws Exception {
    // the encoder JDBCDatasourceResource uses when its settings ask for passwords
    org.pentaho.di.core.KettleClientEnvironment.init();
  }

  @Before
  public void setUp() throws Exception {
    System.setProperty( ServerSecrets.KEY_FILE_PROPERTY, tmp.getRoot().toPath().resolve( "secrets.key" ).toString() );
    system = mockStatic( PentahoSystem.class );
    IAuthorizationPolicy policy = mock( IAuthorizationPolicy.class );
    when( policy.isAllowed( any() ) ).thenReturn( true );
    system.when( () -> PentahoSystem.get( IAuthorizationPolicy.class ) ).thenReturn( policy );
    // the plugin's settings at their least careful: passwords returned, encrypted
    IPluginResourceLoader settings = mock( IPluginResourceLoader.class );
    when( settings.getPluginSetting( any( Class.class ), eq( "settings/nullify-password" ), anyString() ) ).thenReturn( "false" );
    when( settings.getPluginSetting( any( Class.class ), eq( "settings/encrypt-password" ), anyString() ) ).thenReturn( "true" );
    system.when( () -> PentahoSystem.get( IPluginResourceLoader.class, null ) ).thenReturn( settings );

    impl = mock( ConnectionServiceImpl.class );
    // each read gives a fresh copy, as the repository does
    when( impl.getConnectionByName( anyString() ) ).thenAnswer( i -> saved() );
    when( impl.getConnectionByName( anyString(), any( Boolean.class ) ) ).thenAnswer( i -> saved() );
    when( impl.getConnectionById( anyString() ) ).thenAnswer( i -> saved() );
    when( impl.getConnections() ).thenAnswer( i -> List.of( saved() ) );
    when( impl.getConnections( any( Boolean.class ) ) ).thenAnswer( i -> {
      IDatabaseConnection c = saved();
      if ( (Boolean) i.getArgument( 0 ) ) {
        c.setPassword( null );
      }
      return List.of( c );
    } );
  }

  @After
  public void tearDown() {
    system.close();
    System.clearProperty( ServerSecrets.KEY_FILE_PROPERTY );
  }

  /** A connector connection as the repository holds it: the password and the token encrypted. */
  private IDatabaseConnection saved() {
    DatabaseConnection c = new DatabaseConnection();
    c.setId( "id-1" );
    c.setName( "warehouse" );
    c.setAccessType( DatabaseAccessType.NATIVE );
    c.setDatabaseType( new DatabaseType( "PostgreSQL (connector)", "CONNECTOR_POSTGRESQL", List.of( DatabaseAccessType.NATIVE ), 5432, null ) );
    c.setHostname( "db.example" );
    c.setDatabaseName( "sales" );
    c.setUsername( "analyst" );
    Map<String, String> attributes = new HashMap<>();
    attributes.put( "HELIX_SECRETS_ID", "s-1" );
    attributes.put( "sslmode", "require" );
    String pw = ServerSecrets.server().seal( PASSWORD, "connector/s-1/password" );
    String tok = ServerSecrets.server().seal( TOKEN, "connector/s-1/token" );
    sealed.add( pw );
    sealed.add( tok );
    attributes.put( "token", tok );
    c.setPassword( pw );
    c.setAttributes( attributes );
    return c;
  }

  private void assertNoSecret( String endpoint, Object answer ) throws Exception {
    if ( answer instanceof Response r ) {
      answer = r.getEntity();
    }
    String text = json.writeValueAsString( answer );
    for ( String secret : List.of( PASSWORD, TOKEN, CloudPrefix.PREFIX ) ) {
      assertFalse( endpoint + " returned a secret: " + text, text.contains( secret ) );
    }
    for ( String s : sealed ) {
      assertFalse( endpoint + " returned a stored secret", text.contains( s ) );
      assertFalse( endpoint + " returned a stored secret, encoded", text.contains( Encr.encryptPassword( s ) ) );
    }
    assertFalse( text.contains( Encr.encryptPassword( PASSWORD ) ) );
    assertTrue( endpoint + " still answers the connection", text.contains( "db.example" ) );
  }

  /** The secrets' prefix, spelled once. */
  private static final class CloudPrefix {
    static final String PREFIX = ServerSecrets.PREFIX;
  }

  @Test
  public void noGetAnswersASecret() throws Exception {
    ConnectionService service = new ConnectionService( impl, null, mock( UtilHtmlSanitizer.class ) );
    Map<String, Supplier<Object>> calls = new HashMap<>();
    calls.put( "connectionService getConnectionByName mask", () -> service.getConnectionByName( "warehouse", true ) );
    calls.put( "connectionService getConnectionByName", () -> service.getConnectionByName( "warehouse", false ) );
    calls.put( "connectionService getConnectionById mask", () -> service.getConnectionById( "id-1", true ) );
    calls.put( "connectionService getConnectionById", () -> service.getConnectionById( "id-1", false ) );
    calls.put( "connectionService getConnectionByNameWithResponse", () -> service.getConnectionByNameWithResponse( "warehouse" ) );
    calls.put( "connectionService getConnections", service::getConnections );
    JDBCDatasourceResource jdbc = new JDBCDatasourceResource( impl ) { };
    calls.put( "jdbc getConnection", () -> jdbc.getConnection( "warehouse" ) );
    for ( Map.Entry<String, Supplier<Object>> call : calls.entrySet() ) {
      assertNoSecret( call.getKey(), call.getValue().get() );
    }
    // what the server keeps is untouched: the pool still gets the secrets
    IDatabaseConnection kept = saved();
    ConnectionSecretsMask.mask( new DatabaseConnection() );
    assertTrue( ServerSecrets.isSealed( kept.getAttributes().get( "token" ) ) );
  }

  @Test
  public void theMaskCopiesTheAttributesItChanges() {
    IDatabaseConnection c = saved();
    Map<String, String> held = c.getAttributes();
    ConnectionSecretsMask.mask( c );
    assertTrue( ServerSecrets.isSealed( held.get( "token" ) ) );
    assertEquals( "", c.getAttributes().get( "token" ) );
    assertEquals( "require", c.getAttributes().get( "sslmode" ) );
    assertEquals( null, c.getPassword() );
  }

  /**
   * Every GET of the endpoints that return connections. A new one fails this test: add it to
   * {@link #noGetAnswersASecret} once it masks its answer with {@link ConnectionSecretsMask}.
   */
  @Test
  public void theGetEndpointsAreTheOnesChecked() {
    TreeSet<String> gets = new TreeSet<>();
    for ( Class<?> type : List.of( JDBCDatasourceResource.class, ConnectionService.class ) ) {
      List<Class<?>> all = new ArrayList<>( List.of( type.getInterfaces() ) );
      all.add( type );
      for ( Class<?> c : all ) {
        for ( Method m : c.getMethods() ) {
          if ( m.isAnnotationPresent( GET.class ) ) {
            gets.add( type.getSimpleName() + "." + m.getName() );
          }
        }
      }
    }
    assertEquals( KNOWN_GETS, gets );
  }

  private static final TreeSet<String> KNOWN_GETS = new TreeSet<>( List.of(
    // return saved connections: checked in noGetAnswersASecret
    "ConnectionService.getConnectionById", "ConnectionService.getConnectionByName",
    "ConnectionService.getConnectionByNameWithResponse", "ConnectionService.getConnections",
    "JDBCDatasourceResource.getConnection",
    // return no saved connection: a connection made from the driver and URL sent, an id, names, a yes or no, pool
    // parameter names
    "ConnectionService.createDatabaseConnection", "ConnectionService.getConnectionIdByNameWithResponse",
    "ConnectionService.isConnectionExist", "ConnectionService.getPoolingParameters",
    "JDBCDatasourceResource.getConnectionIDs" ) );
}
