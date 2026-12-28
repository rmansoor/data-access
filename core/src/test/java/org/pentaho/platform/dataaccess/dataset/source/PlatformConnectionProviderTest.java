/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.pentaho.platform.api.data.DBDatasourceServiceException;
import org.pentaho.platform.api.data.IDBDatasourceService;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.DriverNotInitializedException;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** CWBA-1054: "no such connection" and "its driver is missing or fails" are told apart. */
public class PlatformConnectionProviderTest {

  private static final String NOT_INSTALLED = "The connection [ Sales on MonetDB ] needs the JDBC driver "
    + "nl.cwi.monetdb.jdbc.MonetDriver, which isn't installed on this server.";
  private static final String CANT_INITIALIZE = "PooledDatasourceHelper.ERROR_0009 - Unable to pool Data Source "
    + "[ Sales ]. Cannot initialize org.example.Driver.";

  private MockedStatic<PentahoSystem> system;
  private IDBDatasourceService service;
  private final PlatformConnectionProvider provider = new PlatformConnectionProvider();

  @Before
  public void setUp() {
    system = mockStatic( PentahoSystem.class );
    service = mock( IDBDatasourceService.class );
    system.when( () -> PentahoSystem.get( IDBDatasourceService.class ) ).thenReturn( service );
  }

  @After
  public void tearDown() {
    system.close();
  }

  @Test
  public void aMissingConnectionIsNoSuchElement() throws Exception {
    when( service.getDataSource( "Nowhere" ) ).thenThrow( new DBDatasourceServiceException(
      "PooledDatasourceHelper.ERROR_0010 - Cannot find data source with name Nowhere." ) );
    try {
      provider.open( "Nowhere" );
      fail( "expected NoSuchElementException" );
    } catch ( NoSuchElementException e ) {
      assertEquals( "No connection named \"Nowhere\"", e.getMessage() );
    }
  }

  @Test
  public void noDataSourceIsNoSuchElement() throws Exception {
    when( service.getDataSource( "Nowhere" ) ).thenReturn( null );
    try {
      provider.open( "Nowhere" );
      fail( "expected NoSuchElementException" );
    } catch ( NoSuchElementException e ) {
      assertEquals( "No connection named \"Nowhere\"", e.getMessage() );
    }
  }

  /** Pooled: setupPooledDataSource wraps the driver exception and keeps its message (ERROR_0013). */
  @Test
  public void aMissingDriverPassesTheServersMessageThrough() throws Exception {
    DriverNotInitializedException cause = new DriverNotInitializedException( NOT_INSTALLED );
    when( service.getDataSource( "Sales on MonetDB" ) ).thenThrow( new DBDatasourceServiceException( NOT_INSTALLED, cause ) );
    try {
      provider.open( "Sales on MonetDB" );
      fail( "expected DriverUnavailableException" );
    } catch ( DriverUnavailableException e ) {
      assertEquals( NOT_INSTALLED, e.getMessage() );
      assertFalse( e.getMessage().contains( "Exception" ) );
    }
  }

  /** Non-pooled: convert throws the driver exception itself (ERROR_0009, a driver that is there but fails). */
  @Test
  public void aDriverThatFailsPassesTheServersMessageThrough() throws Exception {
    when( service.getDataSource( "Sales" ) ).thenThrow( new DriverNotInitializedException( CANT_INITIALIZE ) );
    try {
      provider.open( "Sales" );
      fail( "expected DriverUnavailableException" );
    } catch ( DriverUnavailableException e ) {
      assertEquals( CANT_INITIALIZE, e.getMessage() );
    }
  }

  /** A missing class wrapped by its own name only gets a plain sentence, not "java.lang.ClassNotFoundException: ...". */
  @Test
  public void aWrappedMissingClassGetsAPlainMessage() throws Exception {
    ClassNotFoundException missing = new ClassNotFoundException( "org.firebirdsql.jdbc.FBDriver" );
    when( service.getDataSource( "Firebird" ) ).thenThrow( new DBDatasourceServiceException( missing ) );
    try {
      provider.open( "Firebird" );
      fail( "expected DriverUnavailableException" );
    } catch ( DriverUnavailableException e ) {
      assertEquals( "The connection \"Firebird\" can't load its JDBC driver, which may not be installed on this server",
        e.getMessage() );
    }
  }

  /** The dataset reader shows the server's message as it is, not "names no connection" or "the database refused". */
  @Test
  public void aDatasetReaderShowsTheDriverMessage() throws Exception {
    DriverNotInitializedException cause = new DriverNotInitializedException( NOT_INSTALLED );
    when( service.getDataSource( "Sales on MonetDB" ) ).thenThrow( new DBDatasourceServiceException( NOT_INSTALLED, cause ) );
    TablesSourceAdapter tables = new TablesSourceAdapter( provider, SourceLimits.standard() );
    try {
      tables.list( "Sales on MonetDB" );
      fail( "expected DatasetApiException" );
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
      assertEquals( NOT_INSTALLED, e.getMessage() );
    }
  }

  /**
   * InternalDatabases' fallback still works with the platform's provider: a missing connection and one whose driver is
   * missing are both left to the caller (null), and an ordinary connection that opens is allowed.
   */
  @Test
  public void internalDatabasesStillFallBack() throws Exception {
    String url = "jdbc:hsqldb:mem:sales" + UUID.randomUUID();
    try ( Connection keep = DriverManager.getConnection( url, "SA", "" ) ) {
      javax.sql.DataSource ds = new org.springframework.jdbc.datasource.DriverManagerDataSource( url, "SA", "" );
      when( service.getDataSource( "Sales" ) ).thenReturn( ds );
      when( service.getDataSource( "Nowhere" ) ).thenThrow( new DBDatasourceServiceException( "not found" ) );
      when( service.getDataSource( "Sales on MonetDB" ) ).thenThrow( new DBDatasourceServiceException( NOT_INSTALLED,
        new DriverNotInitializedException( NOT_INSTALLED ) ) );
      ConnectionProvider server = name -> {
        throw new NoSuchElementException( name );
      };
      InternalDatabases internal = new InternalDatabases( server, provider, () -> null, System::currentTimeMillis );
      assertNull( internal.reason( "Sales" ) );
      assertNull( internal.reason( "Nowhere" ) );
      assertNull( internal.reason( "Sales on MonetDB" ) );
      assertTrue( "the name itself is still refused", internal.reason( "Hibernate" ) != null );
      assertSame( null, internal.modelReason( "Sales" ) );
    }
  }
}
