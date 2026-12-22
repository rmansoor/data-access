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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.DatabaseType;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.dataaccess.datasource.api.resources.JDBCDatasourceResource;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.ConnectionService;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.ConnectionServiceImpl;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.utils.UtilHtmlSanitizer;
import org.pentaho.platform.engine.core.system.PentahoSystem;

/**
 * A saved password goes out in no answer, and is used for a connection sent without one only while that connection
 * still goes to the same place as the same user: in the console's editor (JDBC data source API), in the Data Source
 * Wizard's editor (connection service) and in their connection tests.
 */
public class SavedPasswordsTest {

  private static final String SAVED = "saved-pw-4Rt";

  private MockedStatic<PentahoSystem> system;
  private ConnectionServiceImpl impl;

  @Before
  public void setUp() throws Exception {
    system = mockStatic( PentahoSystem.class );
    IAuthorizationPolicy policy = mock( IAuthorizationPolicy.class );
    when( policy.isAllowed( any() ) ).thenReturn( true );
    system.when( () -> PentahoSystem.get( IAuthorizationPolicy.class ) ).thenReturn( policy );
    IPluginResourceLoader settings = mock( IPluginResourceLoader.class );
    when( settings.getPluginSetting( any( Class.class ), anyString(), anyString() ) ).thenAnswer( i -> i.getArgument( 2 ) );
    system.when( () -> PentahoSystem.get( IPluginResourceLoader.class, null ) ).thenReturn( settings );
    impl = mock( ConnectionServiceImpl.class );
    when( impl.getConnectionByName( anyString() ) ).thenAnswer( i -> saved() );
    when( impl.getConnectionById( anyString() ) ).thenAnswer( i -> saved() );
    when( impl.updateConnection( any() ) ).thenReturn( true );
  }

  @After
  public void tearDown() {
    system.close();
  }

  /** As stored: with attributes the editors don't send back. */
  private static DatabaseConnection saved() {
    DatabaseConnection c = sent();
    c.setId( "id-1" );
    c.setPassword( SAVED );
    Map<String, String> attributes = new HashMap<>();
    attributes.put( "SUPPORTS_BOOLEAN_DATA_TYPE", "Y" );
    attributes.put( "PORT_NUMBER", "9001" );
    c.setAttributes( attributes );
    return c;
  }

  /** As an editor sends it back unchanged: no password, no attributes. */
  private static DatabaseConnection sent() {
    DatabaseConnection c = new DatabaseConnection();
    c.setName( "Sales" );
    c.setAccessType( DatabaseAccessType.NATIVE );
    c.setDatabaseType( new DatabaseType( "Hypersonic", "HYPERSONIC", List.of( DatabaseAccessType.NATIVE ), 9001, "" ) );
    c.setHostname( "db.example" );
    c.setDatabasePort( "9001" );
    c.setDatabaseName( "sales" );
    c.setUsername( "ann" );
    c.setAttributes( new HashMap<>() );
    c.setExtraOptions( new HashMap<>() );
    return c;
  }

  private static Map<String, Consumer<DatabaseConnection>> moves() {
    Map<String, Consumer<DatabaseConnection>> moves = new LinkedHashMap<>();
    moves.put( "host", c -> c.setHostname( "elsewhere.example" ) );
    moves.put( "port", c -> c.setDatabasePort( "9002" ) );
    moves.put( "database", c -> c.setDatabaseName( "other" ) );
    moves.put( "user", c -> c.setUsername( "admin" ) );
    moves.put( "type", c -> c.setDatabaseType( new DatabaseType( "H2", "H2", List.of( DatabaseAccessType.NATIVE ), 0, "" ) ) );
    moves.put( "extra option", c -> c.getExtraOptions().put( "HYPERSONIC.hsqldb.default_table_type", "cached" ) );
    return moves;
  }

  @Test
  public void theRule() throws Exception {
    assertEquals( SAVED, SavedPasswords.keep( sent(), saved() ) );
    assertNull( SavedPasswords.keep( sent(), null ) );
    moves().forEach( ( what, move ) -> {
      DatabaseConnection c = sent();
      move.accept( c );
      SavedPasswords.Refused e = assertThrows( what, SavedPasswords.Refused.class, () -> SavedPasswords.keep( c, saved() ) );
      assertFalse( e.getMessage().contains( SAVED ) );
    } );
  }

  @Test
  public void maskedAnswersHaveNoPasswordAtAll() {
    ConnectionService service = new ConnectionService( impl, null, mock( UtilHtmlSanitizer.class ) );
    assertNull( service.getConnectionByName( "Sales", true ).getPassword() );
    assertNull( service.getConnectionById( "id-1", true ).getPassword() );
    assertNull( service.getConnectionByName( "Sales", false ).getPassword() );
  }

  @Test
  public void theConsoleEditorSavesWithoutRetypingButNotElsewhere() throws Exception {
    JDBCDatasourceResource jdbc = new JDBCDatasourceResource( impl ) { };
    DatabaseConnection unchanged = sent();
    unchanged.setPassword( "" );
    assertEquals( 204, jdbc.addOrUpdate( "Sales", unchanged ).getStatus() );
    assertEquals( SAVED, unchanged.getPassword() );

    for ( Map.Entry<String, Consumer<DatabaseConnection>> move : moves().entrySet() ) {
      DatabaseConnection moved = sent();
      move.getValue().accept( moved );
      Response r = jdbc.addOrUpdate( "Sales", moved );
      assertEquals( move.getKey(), 422, r.getStatus() );
      assertFalse( String.valueOf( r.getEntity() ).contains( SAVED ) );
    }
    DatabaseConnection retyped = sent();
    retyped.setHostname( "elsewhere.example" );
    retyped.setPassword( "typed" );
    assertEquals( 204, jdbc.addOrUpdate( "Sales", retyped ).getStatus() );
    assertEquals( "typed", retyped.getPassword() );
  }

  @Test
  public void theWizardEditorSavesWithoutRetypingButNotElsewhere() throws Exception {
    ConnectionService service = new ConnectionService( impl, null, UtilHtmlSanitizer.getInstance() );
    // what the wizard gets (masked: no password) and sends back
    IDatabaseConnection got = service.getConnectionByName( "Sales", true );
    WebApplicationException ok = assertThrows( WebApplicationException.class, () -> service.updateConnection( got ) );
    assertEquals( 200, ok.getResponse().getStatus() );
    assertEquals( SAVED, got.getPassword() );

    DatabaseConnection moved = sent();
    moved.setHostname( "elsewhere.example" );
    WebApplicationException refused = assertThrows( WebApplicationException.class, () -> service.updateConnection( moved ) );
    assertEquals( 422, refused.getResponse().getStatus() );
    verify( impl, never() ).updateConnection( moved );
  }

  @Test
  public void aConnectionTestDoesNotTakeTheSavedPasswordElsewhere() throws Exception {
    ConnectionService service = new ConnectionService( impl, null, UtilHtmlSanitizer.getInstance() );
    DatabaseConnection moved = sent();
    moved.setHostname( "elsewhere.example" );
    assertThrows( WebApplicationException.class, () -> service.testConnection( moved ) );
    verify( impl, never() ).testConnection( any() );
    assertTrue( moved.getPassword() == null || moved.getPassword().isEmpty() );
  }
}
