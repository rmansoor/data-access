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
package org.pentaho.platform.dataaccess.dataset.model;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The Kettle database type a connection's JDBC product name maps to. */
public class PlatformModelPublisherDialectTest {

  @Test
  public void mapsProductNamesToKettleTypes() {
    assertEquals( "GENERIC", PlatformModelPublisher.dialect( null ) );
    assertEquals( "Hypersonic", PlatformModelPublisher.dialect( "HSQL Database Engine" ) );
    assertEquals( "MSSQLNATIVE", PlatformModelPublisher.dialect( "Microsoft SQL Server" ) );
    // CWBA-197: PDI Data Services' thin driver reports "PDI"; its Kettle type is the plugin's.
    assertEquals( "KettleThin", PlatformModelPublisher.dialect( "PDI" ) );
    assertEquals( "PostgreSQL", PlatformModelPublisher.dialect( "PostgreSQL" ) );
  }

  @org.junit.BeforeClass
  public static void databaseTypes() throws Exception {
    org.pentaho.di.core.plugins.PluginRegistry.addPluginType(
      org.pentaho.di.core.plugins.DatabasePluginType.getInstance() );
    org.pentaho.di.core.plugins.PluginRegistry.init( true );
  }

  /** CWBA-645: a database Kettle has no type for, behind a connector plugin, gets the dialect the plugin names. */
  @Test
  public void aConnectorsOwnTypeForADatabaseKettleDoesNotKnow() throws Exception {
    java.util.function.Function<String, java.util.Optional<String>> before = PlatformModelPublisher.connectorTypes;
    java.util.List<String> asked = new java.util.ArrayList<>();
    try {
      PlatformModelPublisher.connectorTypes = url -> {
        asked.add( url );
        return url.startsWith( "jdbc:trino:" ) ? java.util.Optional.of( "POSTGRESQL" ) : java.util.Optional.empty();
      };
      assertEquals( "POSTGRESQL", type( "Trino", "jdbc:trino://h:8443/hive" ) );
      assertEquals( "GENERIC", type( "Unheard Of", "jdbc:unheard:x" ) );
      PlatformModelPublisher.connectorTypes = url -> java.util.Optional.of( "NOT_A_KETTLE_TYPE" );
      assertEquals( "GENERIC", type( "Trino", "jdbc:trino://h:8443/hive" ) );
      // a database Kettle knows keeps its own type: the connector isn't asked
      asked.clear();
      PlatformModelPublisher.connectorTypes = url -> {
        asked.add( url );
        return java.util.Optional.of( "GENERIC" );
      };
      assertEquals( "POSTGRESQL", type( "PostgreSQL", "jdbc:postgresql://h/db" ) );
      assertEquals( java.util.List.of(), asked );
    } finally {
      PlatformModelPublisher.connectorTypes = before;
    }
  }

  private static String type( String product, String url ) {
    java.sql.DatabaseMetaData md = (java.sql.DatabaseMetaData) java.lang.reflect.Proxy.newProxyInstance(
      PlatformModelPublisherDialectTest.class.getClassLoader(), new Class<?>[] { java.sql.DatabaseMetaData.class },
      ( p, m, a ) -> m.getName().equals( "getDatabaseProductName" ) ? product
        : m.getName().equals( "getURL" ) ? url : null );
    java.sql.Connection c = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
      PlatformModelPublisherDialectTest.class.getClassLoader(), new Class<?>[] { java.sql.Connection.class },
      ( p, m, a ) -> m.getName().equals( "getMetaData" ) ? md : null );
    return new PlatformModelPublisher( name -> c ).dataSource( "conn" ).getDialectType();
  }
}
