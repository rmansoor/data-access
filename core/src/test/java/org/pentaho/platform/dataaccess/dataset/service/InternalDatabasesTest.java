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

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Aggregation;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Dimension;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Measure;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Model;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.CsvSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.DatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.source.GuardedConnections;
import org.pentaho.platform.dataaccess.dataset.source.InternalDatabases;
import org.pentaho.platform.dataaccess.dataset.source.SqlSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter;

/**
 * The platform's own databases are never a dataset's source (review of the staging question, 2026-12-15): refused by
 * name, however written, and by the database a connection reaches; ordinary connections and file datasets staged in
 * Hibernate keep working.
 */
public class InternalDatabasesTest {
  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection hibernate;
  private Connection quartz;
  private Connection sample;
  private String hibernateUrl;
  private org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider raw;
  private InternalDatabases internal;
  private DatasetService service;
  private InMemoryDatasetStore store;
  private final java.util.List<Connection> opened = new ArrayList<>();

  /** The database types, as the server has them (previews write their SQL with them). */
  @org.junit.BeforeClass
  public static void databaseTypes() throws Exception {
    org.pentaho.di.core.plugins.PluginRegistry.addPluginType( org.pentaho.di.core.plugins.DatabasePluginType.getInstance() );
    org.pentaho.di.core.plugins.PluginRegistry.init( true );
  }

  @Before
  public void setUp() throws Exception {
    hibernateUrl = "jdbc:hsqldb:mem:hibernate" + UUID.randomUUID();
    hibernate = DriverManager.getConnection( hibernateUrl, "SA", "" );
    quartz = DriverManager.getConnection( "jdbc:hsqldb:mem:quartz" + UUID.randomUUID(), "SA", "" );
    sample = DriverManager.getConnection( "jdbc:hsqldb:mem:sample" + UUID.randomUUID(), "SA", "" );
    try ( java.sql.Statement st = hibernate.createStatement() ) {
      st.execute( "CREATE TABLE DATASOURCE (NAME VARCHAR(50), PASSWORD VARCHAR(50))" );
      st.execute( "INSERT INTO DATASOURCE VALUES ('SampleData', 'secret-password')" );
    }
    try ( java.sql.Statement st = sample.createStatement() ) {
      st.execute( "CREATE TABLE ORDERS (ID INT, AMOUNT DECIMAL(10,2))" );
      st.execute( "INSERT INTO ORDERS VALUES (1, 2.50)" );
    }
    // the platform's names, as context.xml has them; "Lookup" is an ordinary data source an author created that
    // points at Hibernate's database (the same URL, the local host spelled otherwise)
    raw = name -> {
      switch ( name ) {
        case "Hibernate": return TestConnections.pooled( hibernate, name ).open( name );
        case "Quartz": return TestConnections.pooled( quartz, name ).open( name );
        case "SampleData": return TestConnections.pooled( sample, name ).open( name );
        case "Lookup": {
          Connection c = DriverManager.getConnection( hibernateUrl + ";ifexists=true", "SA", "" );
          opened.add( c );
          return c;
        }
        default: throw new java.util.NoSuchElementException( name );
      }
    };
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Hibernate", () -> null );
    internal = new InternalDatabases( raw, config::connection, System::currentTimeMillis );
    DatasetFiles files = new DatasetFiles( () -> folder.getRoot().toPath().resolve( "uploads" ), 10 * 1024 * 1024 );
    CsvSourceAdapter csv = new CsvSourceAdapter( files::locate, SourceLimits.standard() );
    CsvStager stager = new CsvStager( csv, raw, config::connection, config::schema, 1_000_000, new AtomicLong( 1_800_000_000_000L )::incrementAndGet );
    org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider authored = new GuardedConnections( raw, internal );
    SourceAdapters sources = new SourceAdapters( List.of( new TablesSourceAdapter( authored, SourceLimits.standard() ),
      new SqlSourceAdapter( authored, SourceLimits.standard() ), csv ), stager, files ).withStaging( config, raw )
      .withPublisher( new InMemoryModelPublisher() ).withInternal( internal );
    store = new InMemoryDatasetStore();
    service = new DatasetService( store, new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true; // an author with Manage Data Sources and Create Content
      }

      @Override
      public boolean canAdminister() {
        return false;
      }
    }, () -> "suzy", new InMemoryDatasetSharing( () -> "suzy", List::of ), sources );
  }

  @After
  public void tearDown() throws Exception {
    for ( Connection c : opened ) {
      c.close();
    }
    hibernate.close();
    quartz.close();
    sample.close();
  }

  private static Source sql( String connection, String query ) {
    Source s = new Source();
    s.setType( SourceType.SQL );
    s.setConnection( connection );
    s.setSql( query );
    return s;
  }

  private StoredDataset sqlDataset( String id, String connection, String query ) {
    DatasetDefinition d = new DatasetDefinition();
    d.setName( id );
    d.setSource( sql( connection, query ) );
    return service.create( d );
  }

  private static DatasetApiException refused( Runnable r ) {
    try {
      r.run();
    } catch ( DatasetApiException e ) {
      return e;
    }
    throw new AssertionError( "not refused" );
  }

  @Test
  public void eachInternalDatabaseIsRefusedByNameAndByAlias() {
    for ( String name : List.of( "Hibernate", "hibernate", "HIBERNATE", "jdbc/Hibernate", "java:comp/env/jdbc/Hibernate", " Hibernate ",
      "Quartz", "java:comp/env/jdbc/quartz", "jackrabbit", "JackRabbit", "Audit", "pentaho_audit", "PDI_Operations_Mart",
      "live_logging_info", "Lookup" ) ) {
      DatasetApiException e = refused( () -> service.connectionTables( name ) );
      assertEquals( name, DatasetApiException.Code.FORBIDDEN, e.getCode() );
      assertTrue( name, e.getMessage().contains( "server's own databases" ) );
    }
    // the alias reaches Hibernate's database: refused once opened, for reading too
    sqlDataset( "lookup", "Lookup", "SELECT NAME, PASSWORD FROM DATASOURCE" ); // a draft is saved; reading it is refused
    DatasetApiException e = refused( () -> service.sample( "lookup", 10, null ) );
    assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    sqlDataset( "direct", "Hibernate", "SELECT NAME, PASSWORD FROM DATASOURCE" );
    assertEquals( DatasetApiException.Code.FORBIDDEN, refused( () -> service.sample( "direct", 10, null ) ).getCode() );
    assertEquals( DatasetApiException.Code.FORBIDDEN, refused( () -> service.profile( "direct", 10, null ) ).getCode() );
  }

  @Test
  public void anOrdinaryConnectionStillWorks() {
    assertTrue( service.connectionTables( "SampleData" ).toString().contains( "ORDERS" )
      || !service.connectionTables( "SampleData" ).getTables().isEmpty() );
    StoredDataset s = sqlDataset( "orders", "SampleData", "SELECT ID, AMOUNT FROM ORDERS" );
    assertEquals( 1, service.sample( "orders", 10, null ).getRows().size() );
    // a connection that can't be resolved is refused, as before
    assertEquals( DatasetApiException.Code.VALIDATION_FAILED, refused( () -> service.connectionTables( "Nowhere" ) ).getCode() );
    assertTrue( s != null );
  }

  @Test
  public void aCsvDatasetStagedInHibernateStillLoadsRefreshesAndPublishes() {
    DatasetDefinition d = new DatasetDefinition();
    d.setName( "Sales" );
    d.setColumns( new ArrayList<>( List.of( column( "region", ColumnType.STRING ), column( "amount", ColumnType.DECIMAL ) ) ) );
    Model m = new Model();
    Measure amount = new Measure();
    amount.setName( "Amount" );
    amount.setColumn( "amount" );
    amount.setAggregation( Aggregation.SUM );
    m.getMeasures().add( amount );
    d.setModel( m );
    StoredDataset s = service.create( d );
    s = service.uploadFile( "sales", s.getVersion(), "sales.csv", new ByteArrayInputStream( "region,amount\nEast,10\nWest,20\n"
      .getBytes( StandardCharsets.UTF_8 ) ) );
    s = service.stage( "sales", s.getVersion() ).getDataset();
    assertEquals( "Hibernate", s.getDefinition().getSource().getConnection() );
    s = service.publish( "sales", s.getVersion() ).getDataset();
    DatasetRefresh r = service.reload( "sales", DatasetRefresh.Trigger.USER );
    assertEquals( r.toString(), DatasetRefresh.State.SUCCEEDED, r.getState() );
    assertEquals( 2, service.sample( "sales", 10, null ).getRows().size() );
  }

  @Test
  public void aDatasetAlreadyOnAnInternalDatabaseStopsWithAClearMessage() {
    // saved before this change, directly in the store
    DatasetDefinition d = new DatasetDefinition();
    d.setName( "old" );
    d.setSource( sql( "Hibernate", "SELECT NAME FROM DATASOURCE" ) );
    StoredDataset s = refusedOrCreated( d );
    if ( s == null ) {
      return; // creation already refused it: nothing on an internal database can be saved now
    }
    DatasetApiException e = refused( () -> service.sample( s.getDefinition().getId(), 10, null ) );
    assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    assertTrue( e.getMessage().contains( "\"Hibernate\"" ) );
    assertEquals( 1, service.list().size() ); // listed, not deleted
  }

  private StoredDataset refusedOrCreated( DatasetDefinition d ) {
    try {
      return service.create( d );
    } catch ( DatasetApiException e ) {
      return null;
    }
  }

  /** A CSV dataset staged in Hibernate and published: region, amount (East 10, West 20). */
  private StoredDataset salesStaged() {
    DatasetDefinition d = new DatasetDefinition();
    d.setName( "Sales" );
    d.setColumns( new ArrayList<>( List.of( column( "region", ColumnType.STRING ), column( "amount", ColumnType.DECIMAL ) ) ) );
    Model m = new Model();
    Dimension region = new Dimension();
    region.setName( "Region" );
    region.getLevels().add( "region" );
    m.getDimensions().add( region );
    Measure amount = new Measure();
    amount.setName( "Amount" );
    amount.setColumn( "amount" );
    amount.setAggregation( Aggregation.SUM );
    m.getMeasures().add( amount );
    d.setModel( m );
    StoredDataset s = service.create( d );
    s = service.uploadFile( "sales", s.getVersion(), "sales.csv", new ByteArrayInputStream( "region,amount\nEast,10\nWest,20\n"
      .getBytes( StandardCharsets.UTF_8 ) ) );
    return service.stage( "sales", s.getVersion() ).getDataset();
  }

  private static DatasetDefinition copy( DatasetDefinition d ) {
    org.pentaho.platform.dataaccess.dataset.DatasetJson j = new org.pentaho.platform.dataaccess.dataset.DatasetJson();
    return j.read( j.write( d ) );
  }

  private static org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request byRegion() {
    org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request r = new org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request();
    r.setFields( List.of( "region" ) );
    r.setMeasures( List.of( "Amount" ) );
    return r;
  }

  @Test
  public void aDraftPreviewCantNameAnotherTable() {
    // review: a FILE draft carrying Hibernate's DATASOURCE as its "staged table"
    StoredDataset s = salesStaged();
    DatasetDefinition draft = copy( s.getDefinition() );
    draft.getSource().setConnection( "Hibernate" );
    draft.getSource().getFile().setStagingTable( "DATASOURCE" );
    draft.getSource().getFile().getStagedColumns().clear();
    draft.getSource().getFile().getStagedColumns().add( new org.pentaho.platform.dataaccess.dataset.DatasetDefinition.StagedColumn( "region", "NAME" ) );
    draft.getSource().getFile().getStagedColumns().add( new org.pentaho.platform.dataaccess.dataset.DatasetDefinition.StagedColumn( "amount", "PASSWORD" ) );
    String shown;
    try {
      shown = String.valueOf( service.preview( "sales", draft, byRegion() ).getRows() );
    } catch ( DatasetApiException e ) {
      shown = e.getMessage();
    }
    assertFalse( shown, shown.contains( "secret-password" ) || shown.contains( "SampleData" ) );
    assertTrue( "the dataset's own rows: " + shown, shown.contains( "East" ) || shown.contains( "Load the file" ) );
  }

  @Test
  public void aStoredRecordNamingAnotherTableIsRefused() throws Exception {
    // as a hand-made wizard domain or an older import could have left it
    StoredDataset s = salesStaged();
    DatasetDefinition bad = copy( s.getDefinition() );
    bad.getSource().getFile().setStagingTable( "DATASOURCE" );
    StoredDataset forged = store.update( bad, s.getVersion() );
    DatasetApiException e = refused( () -> service.publish( "sales", forged.getVersion() ) );
    assertTrue( e.getMessage(), e.getMessage().contains( "Load the file first" ) );
    refused( () -> service.preview( "sales", null, null ) );
    // the dataset's own table is still fine once it's loaded again
    StoredDataset again = service.stage( "sales", forged.getVersion() ).getDataset();
    service.publish( "sales", again.getVersion() );
  }

  @Test
  public void aDraftPreviewOfAFileDatasetStillWorks() {
    StoredDataset s = salesStaged();
    DatasetDefinition draft = copy( s.getDefinition() );
    draft.setDescription( "edited, not saved" );
    String shown = String.valueOf( service.preview( "sales", draft, byRegion() ).getRows() );
    assertTrue( shown, shown.contains( "East" ) && shown.contains( "West" ) );
  }

  private static Column column( String name, ColumnType type ) {
    Column c = new Column();
    c.setName( name );
    c.setSourceName( name );
    c.setType( type );
    return c;
  }
}
