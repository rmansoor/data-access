/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.wizard.service.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.DatabaseType;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.database.model.IDatabaseType;
import org.pentaho.platform.dataaccess.datasource.connection.DefaultDatabaseConnectionList;
import org.pentaho.platform.dataaccess.datasource.connection.DefaultDatabaseConnectionPoolParameterList;
import org.pentaho.platform.dataaccess.datasource.connection.DefaultDatabaseDialectList;
import org.pentaho.platform.dataaccess.datasource.connection.DefaultDatabaseTypesList;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public class PentahoJAXBContextResolverTest {

  private final PentahoJAXBContextResolver resolver = new PentahoJAXBContextResolver();

  private DatabaseConnection connection() {
    DatabaseConnection c = new DatabaseConnection();
    c.setName( "pg" );
    c.setHostname( "localhost" );
    c.setDatabasePort( "5432" );
    c.setUsingConnectionPool( true );
    c.setInitialPoolSize( 5 );
    c.setMaximumPoolSize( 20 );
    c.setAccessType( DatabaseAccessType.NATIVE );
    c.setSQLServerInstance( "inst" );
    c.setDatabaseType( new DatabaseType( "PostgreSQL", "POSTGRESQL",
      DatabaseAccessType.getList( DatabaseAccessType.NATIVE ), 5432, "http://help" ) );
    return c;
  }

  @Test
  public void servesOnlyTheSixTypes() {
    assertNotNull( resolver.getContext( DatabaseConnection.class ) );
    assertNotNull( resolver.getContext( DatabaseType.class ) );
    assertNotNull( resolver.getContext( DefaultDatabaseConnectionList.class ) );
    assertNotNull( resolver.getContext( DefaultDatabaseDialectList.class ) );
    assertNotNull( resolver.getContext( DefaultDatabaseTypesList.class ) );
    assertNotNull( resolver.getContext( DefaultDatabaseConnectionPoolParameterList.class ) );
    assertNull( resolver.getContext( String.class ) );
    assertNull( resolver.getContext( IDatabaseConnection.class ) );
  }

  @Test
  public void connectionListRoundTrips() throws Exception {
    ObjectMapper mapper = resolver.getContext( DefaultDatabaseConnectionList.class );
    DefaultDatabaseConnectionList list = new DefaultDatabaseConnectionList();
    List<IDatabaseConnection> conns = new ArrayList<>();
    conns.add( connection() );
    list.setDatabaseConnections( conns );

    String json = mapper.writeValueAsString( list );
    JsonNode root = mapper.readTree( json );
    assertTrue( root.has( "databaseConnections" ) );
    assertEquals( 1, root.size() );
    JsonNode arr = root.get( "databaseConnections" );
    assertTrue( arr.isArray() );
    assertEquals( 1, arr.size() );
    JsonNode c = arr.get( 0 );
    assertEquals( "pg", c.get( "name" ).asText() );
    assertTrue( c.get( "usingConnectionPool" ).isBoolean() );
    assertTrue( c.get( "initialPoolSize" ).isNumber() );
    assertEquals( 20, c.get( "maximumPoolSize" ).intValue() );
    assertEquals( "NATIVE", c.get( "accessType" ).asText() );
    assertEquals( "inst", c.get( "SQLServerInstance" ).asText() );
    assertTrue( c.get( "databaseType" ).get( "defaultDatabasePort" ).isNumber() );
    assertTrue( c.get( "databaseType" ).get( "supportedAccessTypes" ).isArray() );
    assertTrue( !c.has( "password" ) );

    DefaultDatabaseConnectionList back = mapper.readValue( json, DefaultDatabaseConnectionList.class );
    assertEquals( 1, back.getDatabaseConnections().size() );
    IDatabaseConnection b = back.getDatabaseConnections().get( 0 );
    assertEquals( "pg", b.getName() );
    assertEquals( 20, b.getMaximumPoolSize() );
    assertTrue( b.isUsingConnectionPool() );
    assertEquals( 5432, b.getDatabaseType().getDefaultDatabasePort() );
  }

  @Test
  public void singleConnectionHasNoRootKey() throws Exception {
    ObjectMapper mapper = resolver.getContext( DatabaseConnection.class );
    JsonNode root = mapper.readTree( mapper.writeValueAsString( connection() ) );
    assertEquals( "pg", root.get( "name" ).asText() );
    assertTrue( !root.has( "databaseConnection" ) );
    DatabaseConnection back = mapper.readValue( mapper.writeValueAsString( connection() ), DatabaseConnection.class );
    assertEquals( "localhost", back.getHostname() );
    assertEquals( "PostgreSQL", back.getDatabaseType().getName() );
  }

  @Test
  public void oneTypeListIsArray() throws Exception {
    ObjectMapper mapper = resolver.getContext( DefaultDatabaseTypesList.class );
    DefaultDatabaseTypesList list = new DefaultDatabaseTypesList();
    List<IDatabaseType> types = new ArrayList<>();
    types.add( new DatabaseType( "PostgreSQL", "POSTGRESQL",
      DatabaseAccessType.getList( DatabaseAccessType.NATIVE ), 5432, "http://help" ) );
    list.setDbTypes( types );

    String json = mapper.writeValueAsString( list );
    JsonNode root = mapper.readTree( json );
    assertEquals( 1, root.size() );
    assertTrue( root.get( "dbTypes" ).isArray() );
    assertEquals( 1, root.get( "dbTypes" ).size() );
    assertTrue( root.get( "dbTypes" ).get( 0 ).get( "defaultDatabasePort" ).isNumber() );
    assertEquals( 1, mapper.readValue( json, DefaultDatabaseTypesList.class ).getDbTypes().size() );
  }
}
