/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/



package org.pentaho.platform.dataaccess.datasource.api.resources;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.dataaccess.datasource.api.DatasourceService;
import org.pentaho.platform.dataaccess.datasource.wizard.service.ConnectionServiceException;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.ConnectionServiceImpl;
import org.pentaho.platform.api.data.IConnectorSecrets;
import org.pentaho.platform.dataaccess.FakeConnectorSecrets;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;


public class JDBCDatasourceResourceTest {

  private JDBCDatasourceResource resource;
  private ConnectionServiceImpl service;
  private IDatabaseConnection connection;
  private IPluginResourceLoader pluginResourceLoader = mock( IPluginResourceLoader.class );
  private MockedStatic<PentahoSystem> mockedPentahoSystem;

  @Before
  public void setup() throws Exception {
    mockedPentahoSystem = mockStatic( PentahoSystem.class );
    mockedPentahoSystem.when( () -> PentahoSystem.required( IConnectorSecrets.class ) ).thenReturn( new FakeConnectorSecrets() );
    service = mock(ConnectionServiceImpl.class);
    resource = spy( new JDBCDatasourceResource( service ) );

    connection = new DatabaseConnection();
    connection.setName( "Name" );
    connection.setPassword( "Password!" );

    IAuthorizationPolicy policy = mock( IAuthorizationPolicy.class );
    when(policy.isAllowed( any() )).thenReturn( true );
    mockedPentahoSystem.when( () -> PentahoSystem.get( IAuthorizationPolicy.class ) ).thenReturn( policy );
    mockedPentahoSystem.when( () -> PentahoSystem.get( IPluginResourceLoader.class, null ) ).thenReturn( pluginResourceLoader );
  }

  @After
  public void cleanup() {
    mockedPentahoSystem.close();
  }

  @Test
  public void testDeleteConnection() throws Exception {
    doReturn( true ).when( service ).deleteConnection( "Name" );

    assertEquals( Response.Status.NO_CONTENT.getStatusCode(), resource.deleteConnection( "Name" ).getStatus() );
    verify( service, times( 1 ) ).deleteConnection(  "Name" );
  }

  @Test
  public void testDeleteConnectionNotModified() throws Exception {
    doReturn( false ).when( service ).deleteConnection( "Name" );

    assertEquals( Response.Status.NOT_MODIFIED.getStatusCode(), resource.deleteConnection( "Name" ).getStatus() );
    verify( service, times( 1 ) ).deleteConnection(  "Name" );
  }

  @Test
  public void testDeleteConnectionServerError() throws Exception {
    doThrow( mock( RuntimeException.class ) ).when( service ).deleteConnection( "Name" );

    assertEquals( Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), resource.deleteConnection( "Name" ).getStatus() );
    verify( service, times( 1 ) ).deleteConnection(  "Name" );
  }

  @Test
  public void testGetConnectionIDs() throws Exception {
    doReturn( Arrays.asList( connection ) ).when( service ).getConnections();

    assertEquals( "Name", resource.getConnectionIDs().getList().get( 0 ) );
    verify( service, times( 1 ) ).getConnections();
  }

  @Test( expected = WebApplicationException.class )
  public void testGetConnectionIDsError() throws Exception {
    doThrow( mock( ConnectionServiceException.class ) ).when( service ).getConnections();
    resource.getConnectionIDs();
  }

  @Test
  public void testGetConnection() throws Exception {

    doReturn( "true" )
      .when( pluginResourceLoader )
      .getPluginSetting( JDBCDatasourceResource.class, "settings/nullify-password", "true" );

    doReturn( "true" )
      .when( pluginResourceLoader )
      .getPluginSetting( JDBCDatasourceResource.class, "settings/encrypt-password", "true" );

    doReturn( connection ).when( service ).getConnectionByName( "Name" );

    Response response = resource.getConnection( "Name" );

    assertEquals( "Name", ( (IDatabaseConnection) response.getEntity() ).getName() );
    assertNull( ( (IDatabaseConnection) response.getEntity() ).getPassword() );
    assertEquals( Response.Status.OK.getStatusCode(), response.getStatus() );
    verify( service, times( 1 ) ).getConnectionByName( "Name" );
  }

  @Test
  public void testGetConnectionError() throws Exception {
    doThrow( mock( ConnectionServiceException.class ) ).when( service ).getConnectionByName( "Name" );

    assertEquals( Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), resource.getConnection( "Name" ).getStatus() );
    verify( service, times( 1 ) ).getConnectionByName( "Name" );
  }

  @Test
  public void testAdd() throws Exception {
    doThrow( mock( NullPointerException.class ) ).when( service ).getConnectionByName( "Name" );
    doReturn( true ).when( service ).addConnection( connection );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( Response.Status.NO_CONTENT.getStatusCode(), response.getStatus() );
    verify( service, times( 1 ) ).addConnection( connection );
  }

  @Test
  public void testAddNotModified() throws Exception {
    doThrow( mock( ConnectionServiceException.class ) ).when( service ).getConnectionByName( "Name" );
    doReturn( false ).when( service ).addConnection( any( DatabaseConnection.class ) );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( Response.Status.NOT_MODIFIED.getStatusCode(), response.getStatus() );
    verify( service, times( 1 ) ).addConnection( connection );
  }

  /**
   * CWBA-1441 (after CWBA-971): PUT .../connection/test with a saved connection's settings was taken for a test. The
   * address names the connection that is saved, so a body of another connection is refused with 400 and nothing is
   * saved, whether its own name is taken (Healthcare) or new (it used to be added).
   */
  @Test
  public void aBodyOfAnotherConnectionThanTheAddressSavesNothing() throws Exception {
    for ( String other : new String[] { "Healthcare", "qa_probe_not_saved" } ) {
      connection.setName( other );
      connection.setPassword( null );
      doReturn( new DatabaseConnection() ).when( service ).getConnectionByName( "Healthcare" );

      Response response = resource.addOrUpdate( "test", (DatabaseConnection) connection );

      assertEquals( other, Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus() );
      assertEquals( "text/plain", String.valueOf( response.getMediaType() ) );
      assertTrue( String.valueOf( response.getEntity() ).contains( "/plugin/data-access/api/v2/connections/test" ) );
    }
    verify( service, never() ).addConnection( any() );
    verify( service, never() ).updateConnection( any() );
  }

  /** CWBA-1441: a connection named test is still saved at its own address; a body without a name takes the address's. */
  @Test
  public void aConnectionNamedTestStillSavesAndANamelessBodyTakesTheAddress() throws Exception {
    doThrow( mock( ConnectionServiceException.class ) ).when( service ).getConnectionByName( "test" );
    doReturn( true ).when( service ).addConnection( any() );
    connection.setName( "test" );
    assertEquals( Response.Status.NO_CONTENT.getStatusCode(), resource.addOrUpdate( "test", (DatabaseConnection) connection ).getStatus() );

    DatabaseConnection nameless = new DatabaseConnection();
    nameless.setPassword( "x" );
    doThrow( mock( ConnectionServiceException.class ) ).when( service ).getConnectionByName( "Sales" );
    assertEquals( Response.Status.NO_CONTENT.getStatusCode(), resource.addOrUpdate( "Sales", nameless ).getStatus() );
    assertEquals( "Sales", nameless.getName() );
    verify( service, times( 2 ) ).addConnection( any() );
  }

  @Test
  public void testAddServerError() throws Exception {
    doThrow( mock( RuntimeException.class ) ).when( service ).addConnection( connection );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus() );
    verify( service, times( 1 ) ).addConnection( connection );
  }

  @Test
  public void testUpdate() throws Exception {
    connection.setPassword( null );
    // the same place and user as the saved one, so its password is kept
    connection.setAccessType( org.pentaho.database.model.DatabaseAccessType.NATIVE );
    connection.setDatabaseType( new org.pentaho.database.model.DatabaseType( "Hypersonic", "HYPERSONIC",
      java.util.List.of( org.pentaho.database.model.DatabaseAccessType.NATIVE ), 9001, "" ) );
    connection.setHostname( "localhost" );
    DatabaseConnection saved = new DatabaseConnection();
    saved.setName( "Name" );
    saved.setAccessType( connection.getAccessType() );
    saved.setDatabaseType( connection.getDatabaseType() );
    saved.setHostname( "localhost" );
    saved.setPassword( "***" );

    doReturn( saved ).when( service ).getConnectionByName( "Name" );
    doReturn( true ).when( service ).updateConnection( connection );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( Response.Status.NO_CONTENT.getStatusCode(), response.getStatus() );
    verify( service, times( 1 ) ).updateConnection( connection );
  }

  @Test
  public void testUpdateNotModified() throws Exception {
    doReturn( mock( DatabaseConnection.class ) ).when( service ).getConnectionByName( "Name" );
    doReturn( false ).when( service ).updateConnection( connection );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( Response.Status.NOT_MODIFIED.getStatusCode(), response.getStatus() );
    verify( service, times( 1 ) ).updateConnection( connection );
  }

  @Test
  public void testUpdateServerError() throws Exception {
    doReturn( mock( DatabaseConnection.class ) ).when( service ).getConnectionByName( "Name" );
    doThrow( mock( RuntimeException.class ) ).when( service ).updateConnection( connection );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus() );
    verify( service, times( 1 ) ).updateConnection( connection );
  }

  /** CWBA-801: the service refusing a saved password it won't send elsewhere answers 422, not 500 after an add. */
  @Test
  public void anUpdateTheServiceRefusesKeepsItsStatusAndAddsNothing() throws Exception {
    doReturn( mock( DatabaseConnection.class ) ).when( service ).getConnectionByName( "Name" );
    doThrow( new ConnectionServiceException( 422, "type the password again" ) ).when( service ).updateConnection( connection );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( 422, response.getStatus() );
    assertEquals( "type the password again", response.getEntity() );
    verify( service, never() ).addConnection( any() );
  }

  @Test
  public void aConnectionGoneSinceItWasReadIsAddedAgain() throws Exception {
    doReturn( mock( DatabaseConnection.class ) ).when( service ).getConnectionByName( "Name" );
    doThrow( new ConnectionServiceException( 404, "gone" ) ).when( service ).updateConnection( connection );
    doReturn( true ).when( service ).addConnection( connection );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( Response.Status.NO_CONTENT.getStatusCode(), response.getStatus() );
    verify( service, times( 1 ) ).addConnection( connection );
  }

  @Test
  public void anUpdateThatFailsIsAServerErrorAndAddsNothing() throws Exception {
    doReturn( mock( DatabaseConnection.class ) ).when( service ).getConnectionByName( "Name" );
    doThrow( new ConnectionServiceException( "broken" ) ).when( service ).updateConnection( connection );

    Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );

    assertEquals( Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus() );
    verify( service, never() ).addConnection( any() );
  }

  @Test
  public void testAddOrUpdateNoPublishPermission() throws Exception {
    try ( MockedStatic<DatasourceService> mockedDataSource = mockStatic( DatasourceService.class ) ) {
      mockedDataSource.when( DatasourceService::validateAccess ).thenThrow( new PentahoAccessControlException() );
      Response response = resource.addOrUpdate( "Name", (DatabaseConnection) connection );
      assertForbidden( response );
      verify( service, never() ).addConnection( any() );
      verify( service, never() ).updateConnection( any() );
    }
  }

  // CWBA-826: a caller the service refuses gets a 403 with a plain sentence, never a server error

  private static ConnectionServiceException refusal() {
    return new ConnectionServiceException( 403, "Permission  is denied" );
  }

  private static void assertForbidden( Response response ) {
    assertEquals( Response.Status.FORBIDDEN.getStatusCode(), response.getStatus() );
    assertEquals( Refusals.MESSAGE, response.getEntity() );
    assertEquals( "text/plain", String.valueOf( response.getMediaType() ) );
  }

  @Test
  public void aRefusedListIsForbidden() throws Exception {
    doThrow( refusal() ).when( service ).getConnections();
    try {
      resource.getConnectionIDs();
      throw new AssertionError( "listed" );
    } catch ( WebApplicationException e ) {
      assertForbidden( e.getResponse() );
    }
  }

  @Test
  public void aRefusedReadIsForbidden() throws Exception {
    doThrow( refusal() ).when( service ).getConnectionByName( "Name" );
    assertForbidden( resource.getConnection( "Name" ) );
  }

  @Test
  public void aRefusedDeleteIsForbidden() throws Exception {
    doThrow( refusal() ).when( service ).deleteConnection( "Name" );
    assertForbidden( resource.deleteConnection( "Name" ) );
  }

  @Test
  public void aRefusedLookupIsForbiddenAndNotTakenForAMissingConnection() throws Exception {
    doThrow( refusal() ).when( service ).getConnectionByName( "Name" );
    assertForbidden( resource.addOrUpdate( "Name", (DatabaseConnection) connection ) );
    verify( service, never() ).addConnection( any() );
    verify( service, never() ).updateConnection( any() );
  }

  @Test
  public void aRefusedAddIsForbidden() throws Exception {
    doThrow( new ConnectionServiceException( 404, "not there" ) ).when( service ).getConnectionByName( "Name" );
    doThrow( refusal() ).when( service ).addConnection( any() );
    assertForbidden( resource.addOrUpdate( "Name", (DatabaseConnection) connection ) );
  }

  @Test
  public void otherFailuresStayServerErrors() throws Exception {
    doThrow( new ConnectionServiceException( "the repository is down" ) ).when( service ).getConnectionByName( "Name" );
    Response response = resource.getConnection( "Name" );
    assertEquals( Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus() );
  }
}
