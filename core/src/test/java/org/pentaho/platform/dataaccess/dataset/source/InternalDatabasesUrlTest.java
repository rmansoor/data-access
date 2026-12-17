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

package org.pentaho.platform.dataaccess.dataset.source;

import org.junit.Test;

import java.net.InetAddress;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/** Equal addresses of one database compare equal (review of the internal-database guard). */
public class InternalDatabasesUrlTest {

  private static String db( String url ) {
    return InternalDatabases.database( url );
  }

  @Test
  public void hsqldbFormsOfOneServerAndDatabaseAreOne() throws Exception {
    String base = db( "jdbc:hsqldb:hsql://localhost:9001/hibernate" );
    assertEquals( base, db( "jdbc:hsqldb:hsql://localhost/hibernate" ) );
    assertEquals( base, db( "jdbc:HSQLDB:hsql://127.0.0.1:9001/Hibernate;ifexists=true" ) );
    assertEquals( base, db( "jdbc:hsqldb:hsqls://localhost:554/hibernate" ) );
    assertEquals( base, db( "jdbc:hsqldb:http://localhost:8080/hibernate" ) );
    assertEquals( base, db( "jdbc:hsqldb:hsql://[::1]:9001/hibernate" ) );
    // this computer's own name and network address
    InetAddress me = InetAddress.getLocalHost();
    assertEquals( base, db( "jdbc:hsqldb:hsql://" + me.getHostName() + ":9001/hibernate" ) );
    assertEquals( base, db( "jdbc:hsqldb:hsql://" + me.getHostAddress() + "/hibernate" ) );
    assertNotEquals( base, db( "jdbc:hsqldb:hsql://localhost:9001/sampledata" ) );
  }

  @Test
  public void otherDatabasesCompareByAddressEffectivePortAndName() {
    String pg = db( "jdbc:postgresql://localhost/hibernate" );
    assertEquals( pg, db( "jdbc:postgresql://127.0.0.1:5432/hibernate?ssl=false" ) );
    assertNotEquals( pg, db( "jdbc:postgresql://localhost:5433/hibernate" ) );
    assertNotEquals( pg, db( "jdbc:postgresql://localhost/quartz" ) );
    assertEquals( db( "jdbc:mysql://localhost/hibernate" ), db( "jdbc:mysql://127.0.0.1:3306/hibernate" ) );
    assertEquals( db( "jdbc:sqlserver://localhost;databaseName=hibernate" ), db( "jdbc:sqlserver://127.0.0.1:1433;databaseName=hibernate" ) );
    assertNotEquals( db( "jdbc:sqlserver://localhost;databaseName=hibernate" ), db( "jdbc:sqlserver://localhost;databaseName=sales" ) );
    assertEquals( db( "jdbc:oracle:thin:@localhost:1521:orcl" ), db( "jdbc:oracle:thin:@127.0.0.1:1521/orcl" ) );
    assertEquals( db( "jdbc:hsqldb:mem:x" ), db( "jdbc:hsqldb:mem:x;shutdown=true" ) );
  }

  @Test
  public void aConnectionThatCantBeOpenedForAMomentKeepsTheLastKnownDatabase() throws Exception {
    String url = "jdbc:hsqldb:mem:lastknown" + UUID.randomUUID();
    try ( Connection hib = DriverManager.getConnection( url, "SA", "" ) ) {
      AtomicBoolean down = new AtomicBoolean();
      AtomicLong clock = new AtomicLong( 0 );
      ConnectionProvider raw = name -> {
        if ( "Hibernate".equals( name ) && !down.get() ) {
          return TestConnections.pooled( hib, name ).open( name );
        }
        if ( "Alias".equals( name ) ) {
          return TestConnections.pooled( hib, name ).open( name );
        }
        throw new java.util.NoSuchElementException( name );
      };
      InternalDatabases internal = new InternalDatabases( raw, () -> null, clock::get );
      assertTrue( internal.reason( "Alias" ) != null );
      down.set( true );
      clock.addAndGet( 120_000 ); // learned again: Hibernate can't be opened now
      assertTrue( "still refused", internal.reason( "Alias" ) != null );
    }
  }

  /** The platform looks at saved connections first; the internal names still mean the server's own databases. */
  @Test
  public void aSavedConnectionWithAnInternalNameChangesNothing() throws Exception {
    String own = "jdbc:hsqldb:mem:own" + UUID.randomUUID();
    String other = "jdbc:hsqldb:mem:other" + UUID.randomUUID();
    ConnectionProvider server = name -> {
      if ( "Hibernate".equals( name ) ) {
        return DriverManager.getConnection( own, "SA", "" );
      }
      throw new java.util.NoSuchElementException( name );
    };
    java.util.Map<String, String> saved = java.util.Map.of( "Hibernate", other, "Sales", own, "Stock", other );
    ConnectionProvider platform = name -> saved.containsKey( name ) ? DriverManager.getConnection( saved.get( name ), "SA", "" )
      : server.open( name );
    InternalDatabases internal = new InternalDatabases( server, platform, () -> null, System::currentTimeMillis );
    assertTrue( internal.reason( "Sales" ) != null );
    assertEquals( null, internal.reason( "Stock" ) );
    assertTrue( "the name itself", internal.reason( "Hibernate" ) != null );
  }

  /** The server's own connections come from its JNDI directory, not from the platform's service. */
  @Test
  public void theInternalNamesAreLookedUpInTheServersConfiguration() throws Exception {
    javax.sql.DataSource ds = new org.springframework.jdbc.datasource.DriverManagerDataSource( "jdbc:hsqldb:mem:jndi" + UUID.randomUUID(), "SA", "" );
    try ( org.mockito.MockedStatic<org.pentaho.platform.engine.services.connection.datasource.dbcp.PooledDatasourceHelper> jndi =
            org.mockito.Mockito.mockStatic( org.pentaho.platform.engine.services.connection.datasource.dbcp.PooledDatasourceHelper.class ) ) {
      jndi.when( () -> org.pentaho.platform.engine.services.connection.datasource.dbcp.PooledDatasourceHelper.getJndiDataSource( "Quartz" ) )
        .thenReturn( ds );
      jndi.when( () -> org.pentaho.platform.engine.services.connection.datasource.dbcp.PooledDatasourceHelper.getJndiDataSource( "Audit" ) )
        .thenThrow( new org.pentaho.platform.api.data.DBDatasourceServiceException( "none" ) );
      try ( Connection c = PlatformConnectionProvider.openServerConnection( "Quartz" ) ) {
        assertTrue( c.getMetaData().getURL().startsWith( "jdbc:hsqldb:mem:jndi" ) );
      }
      org.junit.Assert.assertThrows( java.util.NoSuchElementException.class, () -> PlatformConnectionProvider.openServerConnection( "Audit" ) );
    }
  }

  /** An HSQLDB server with an internal and an ordinary database, and every way to write the first one's address. */
  @Test
  public void anInternalDatabaseIsTheSameHoweverItIsOpened() throws Exception {
    java.nio.file.Path dir = java.nio.file.Files.createTempDirectory( "internal" );
    org.hsqldb.Server server = new org.hsqldb.Server();
    server.setSilent( true );
    server.setLogWriter( null );
    server.setErrWriter( null );
    server.setAddress( "127.0.0.1" );
    int port;
    try ( java.net.ServerSocket free = new java.net.ServerSocket( 0 ) ) {
      port = free.getLocalPort();
    }
    server.setPort( port );
    server.setDatabaseName( 0, "hibernate" );
    server.setDatabasePath( 0, "file:" + dir + "/one" );
    server.setDatabaseName( 1, "sales" );
    server.setDatabasePath( 1, "mem:sales" + UUID.randomUUID() );
    server.start();
    try {
      String at = "jdbc:hsqldb:hsql://127.0.0.1:" + port;
      java.util.Map<String, String> urls = new java.util.HashMap<>( java.util.Map.of( "Hibernate", at + "/hibernate", "ordinary", at + "/sales",
        "property", at + "/hibernate;database=sales", "longer", at + "/x/hibernate", "file", "jdbc:hsqldb:file:" + dir + "/one",
        "read only", "jdbc:hsqldb:" + dir + "/../" + dir.getFileName() + "/one;readonly=true" ) );
      ConnectionProvider raw = name -> {
        if ( !urls.containsKey( name ) ) {
          throw new java.util.NoSuchElementException( name );
        }
        return DriverManager.getConnection( urls.get( name ), "SA", "" );
      };
      InternalDatabases internal = new InternalDatabases( raw, () -> null, System::currentTimeMillis );
      for ( String name : urls.keySet() ) {
        assertEquals( name, !"ordinary".equals( name ), internal.modelReason( name ) != null );
        assertEquals( name, !"ordinary".equals( name ), internal.reason( name ) != null );
      }
      for ( String direct : new String[] { at + "/hibernate;database=sales", at + "/x/hibernate", "jdbc:hsqldb:file:" + dir + "/one" } ) {
        assertTrue( direct, internal.urlReason( direct ) != null );
      }
      assertEquals( null, internal.urlReason( at + "/sales" ) );
    } finally {
      server.stop();
    }
  }

  @Test
  public void everyNameAnAddressMayMeanIsCompared() {
    String pg = db( "jdbc:postgresql://localhost/hibernate" );
    assertTrue( InternalDatabases.databases( "jdbc:postgresql://localhost/hib%65rnate" ).contains( pg ) );
    assertTrue( InternalDatabases.databases( "jdbc:postgresql://localhost/sales?database=hibernate" ).contains( pg ) );
    assertTrue( InternalDatabases.databases( "jdbc:postgresql://localhost/hibernate?database=sales" ).contains( pg ) );
    assertEquals( java.util.Set.of(), InternalDatabases.databases( " " ) );
    String ms = db( "jdbc:sqlserver://localhost;databaseName=hibernate" );
    assertEquals( "braces", ms, db( "jdbc:sqlserver://localhost;databaseName={hibernate}" ) );
    assertEquals( ms, db( "jdbc:sqlserver://localhost:1433; databaseName = {Hibernate} ;encrypt=true" ) );
    assertEquals( "a name with a semicolon is one name", db( "jdbc:sqlserver://localhost;databaseName={a;b}" ).replace( "a;b", "hibernate" ), ms );
    for ( String again : new String[] { "jdbc:mysql://db1/sales?host=localhost", "jdbc:postgresql://db1/sales?ssl=true&PGPORT=5433", "jdbc:sqlserver://db1;serverName=db2", "jdbc:sqlserver://db1; portNumber = 1434" } ) {
      assertEquals( again, false, InternalDatabases.readable( again ) );
    }
    assertTrue( InternalDatabases.readable( "jdbc:sqlserver://db1:1433;databaseName=sales;encrypt=true" ) );
  }
}
