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
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.DatasetValidator;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider;
import org.pentaho.platform.dataaccess.dataset.source.CsvSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.DataServices;
import org.pentaho.platform.dataaccess.dataset.source.DatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.Sample;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.SqlSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.platform.dataaccess.dataset.source.TransformationRunner;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-197: a transformation queried live through a PDI data service. Here the data service is an HSQLDB table named as
 * the transient service is, read through a connection named as the Data Services connection would be.
 */
public class LiveTransformationTest {

  private static final String DS = "Data Services";
  private static final String SERVICE = DataServices.serviceName( "/public/etl/orders.ktr", "Out" );

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private InMemoryModelPublisher publisher;
  private final DatasetJson json = new DatasetJson();

  private static byte[] ktr( String name ) throws IOException {
    try ( InputStream in = LiveTransformationTest.class.getResourceAsStream( name ) ) {
      return in.readAllBytes();
    }
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:live" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE TABLE \"" + SERVICE + "\" (\"region\" VARCHAR(20), \"amount\" DECIMAL(10,2))" );
      st.execute( "INSERT INTO \"" + SERVICE + "\" VALUES ('EMEA', 10.50), ('NA', 4.00), ('EMEA', 2.25)" );
    }
    DatasetFiles files = new DatasetFiles( () -> folder.getRoot().toPath().resolve( "uploads" ), 10 * 1024 * 1024 );
    CsvSourceAdapter csv = new CsvSourceAdapter( files::locate, SourceLimits.standard() );
    ConnectionProvider staging = TestConnections.pooled( db, "Staging" );
    ConnectionProvider live = TestConnections.pooled( db, DS );
    ConnectionProvider connections = n -> DS.equals( n ) ? live.open( n ) : staging.open( n );
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Staging", () -> null );
    AtomicLong clock = new AtomicLong( 1_800_000_000_000L );
    CsvStager stager = new CsvStager( csv, connections, config::connection, config::schema, 1_000_000, clock::incrementAndGet );
    Map<String, byte[]> repo = Map.of( "/public/etl/orders.ktr", ktr( "orders.ktr" ) );
    publisher = new InMemoryModelPublisher();
    SourceAdapters sources = new SourceAdapters( List.of( csv, new SqlSourceAdapter( connections, SourceLimits.standard() ) ), stager, files )
      .withStaging( config, connections ).withPublisher( publisher ).withTransformations( new TransformationRunner.Kettle(), path -> {
        byte[] b = repo.get( path );
        if ( b == null ) {
          throw new IOException( "No transformation you can open is at " + path );
        }
        return b;
      } );
    service = new DatasetService( new InMemoryDatasetStore(), new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true;
      }
    }, () -> "suzy", new InMemoryDatasetSharing( () -> "suzy", List::of ), sources );
  }

  @After
  public void tearDown() throws Exception {
    db.close();
  }

  private DatasetDefinition live( String extra ) {
    return json.read( "{\"schemaVersion\":1,\"id\":\"orders\",\"name\":\"Orders\",\"source\":{\"type\":\"FILE\",\"connection\":\"Elsewhere\","
      + "\"file\":{\"format\":\"CSV\",\"remote\":{\"transformation\":\"/public/etl/orders.ktr\",\"step\":\"Out\",\"dataServiceConnection\":\""
      + DS + "\"" + extra + "}}},\"columns\":[{\"name\":\"Region\",\"sourceName\":\"region\",\"type\":\"STRING\"},{\"name\":\"Amount\","
      + "\"sourceName\":\"amount\",\"type\":\"DECIMAL\"}],\"model\":{\"measures\":[{\"name\":\"Total\",\"column\":\"Amount\",\"aggregation\":\"SUM\"}],"
      + "\"dimensions\":[{\"name\":\"Region\",\"levels\":[\"Region\"]}]}}" );
  }

  private static List<String> paths( List<DatasetProblem> problems ) {
    return problems.stream().map( DatasetProblem::getPath ).collect( Collectors.toList() );
  }

  @Test
  public void namesTheStepAsPdiNamesATransientDataService() {
    String[] parts = SERVICE.substring( "transient:".length() ).split( ":" );
    assertEquals( "/public/etl/orders", new String( Base64.getDecoder().decode( parts[ 0 ] ), StandardCharsets.UTF_8 ) );
    assertEquals( "Out", new String( Base64.getDecoder().decode( parts[ 1 ] ), StandardCharsets.UTF_8 ) );
    assertEquals( 2, parts.length );
  }

  @Test
  public void readsTheDataServiceThroughItsConnectionWithNothingStaged() {
    StoredDataset s = service.create( live( "" ) );
    DatasetDefinition.Source src = s.getDefinition().getSource();
    assertEquals( "the data service's connection, not one a client named", DS, src.getConnection() );
    assertNull( src.getFile().getStagingTable() );
    assertEquals( List.of(), new DatasetValidator().validate( s.getDefinition() ) );

    Sample sample = service.sample( "orders", 10, null );
    assertEquals( List.of( "region", "amount" ), sample.getColumns().stream().map( c -> c.getName() ).collect( Collectors.toList() ) );
    assertEquals( 3, sample.getRows().size() );
    assertEquals( "EMEA", sample.getRows().get( 0 ).get( 0 ) );
    assertEquals( 2, service.profile( "orders", 100, null ).getColumns().size() );
  }

  @Test
  public void publishesAModelWhoseTableIsTheDataService() throws Exception {
    StoredDataset s = service.create( live( "" ) );
    service.publish( "orders", s.getVersion() );
    String schema = publisher.catalogs.values().iterator().next();
    assertTrue( schema, schema.contains( "name=\"" + SERVICE + "\"" ) );
    // Mondrian can't count members through a data service (no subqueries): each level says roughly how many.
    assertTrue( schema, schema.contains( "<Level approxRowCount=\"100\" " ) );
    assertFalse( schema, schema.matches( "(?s).*<Level (?![^>]*approxRowCount).*" ) );
    assertEquals( DS, publisher.catalogConnections.values().iterator().next() );
    String xmi = publisher.domains.values().iterator().next();
    assertTrue( "the metadata model reads the data service too", xmi.contains( SERVICE ) );
    // What Analyzer's SQL against that schema reads: the service, grouped (the data service answers it in PDI).
    try ( Statement st = db.createStatement(); ResultSet rs = st.executeQuery( "SELECT \"t\".\"region\", SUM(\"t\".\"amount\") FROM \""
      + SERVICE + "\" AS \"t\" GROUP BY \"t\".\"region\" ORDER BY 1" ) ) {
      assertTrue( rs.next() );
      assertEquals( "EMEA", rs.getString( 1 ) );
      assertEquals( "12.75", rs.getBigDecimal( 2 ).toPlainString() );
    }
  }

  @Test
  public void aLiveDatasetIsNeitherFetchedLoadedNorReloaded() {
    StoredDataset s = service.create( live( "" ) );
    for ( Runnable r : List.<Runnable>of(
      () -> service.pull( "orders", s.getVersion(), false ),
      () -> service.stage( "orders", s.getVersion() ),
      () -> service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ) ) ) {
      try {
        r.run();
        fail( "a live dataset was loaded" );
      } catch ( DatasetApiException e ) {
        assertEquals( "source.file.remote.dataServiceConnection", e.getPath() );
        assertTrue( e.getMessage(), e.getMessage().contains( "live" ) );
      }
    }
  }

  @Test
  public void refusesWhatALiveServiceCantHonour() {
    // Parameters: a published model can't pass them to the data service.
    assertTrue( paths( new DatasetValidator().validate( live( ",\"parameters\":{\"TAG\":\"q4\"}" ) ) )
      .contains( "source.file.remote.parameters" ) );
    // A schedule: there is nothing to reload.
    DatasetDefinition scheduled = live( "" );
    DatasetDefinition.Refresh refresh = json.read( "{\"schemaVersion\":1,\"id\":\"x\",\"name\":\"x\",\"refresh\":{\"mode\":\"SCHEDULED\","
      + "\"cron\":\"0 0 2 * * ?\"}}" ).getRefresh();
    scheduled.setRefresh( refresh );
    assertTrue( paths( new DatasetValidator().validate( scheduled ) ).contains( "refresh.mode" ) );
    // A data service connection without a transformation.
    DatasetDefinition api = json.read( "{\"schemaVersion\":1,\"id\":\"a\",\"name\":\"A\",\"source\":{\"type\":\"FILE\",\"file\":{\"format\":\"JSON\","
      + "\"remote\":{\"apiConnection\":\"shop\",\"url\":\"/v1/orders\",\"dataServiceConnection\":\"" + DS + "\"}}}}" );
    assertTrue( paths( new DatasetValidator().validate( api ) ).contains( "source.file.remote.dataServiceConnection" ) );
  }

  @Test
  public void goingLiveDropsTheStagedTableAndGoingBackStagesAgain() throws Exception {
    DatasetDefinition staged = live( "" );
    staged.getSource().getFile().getRemote().setDataServiceConnection( null );
    StoredDataset s = service.create( staged );
    DatasetService.Pulled p = service.pull( "orders", s.getVersion(), false );
    s = service.stage( "orders", p.dataset.getVersion() ).getDataset();
    String table = s.getDefinition().getSource().getFile().getStagingTable();
    assertEquals( "Staging", s.getDefinition().getSource().getConnection() );
    assertTrue( exists( table ) );

    DatasetDefinition goLive = json.read( json.write( s.getDefinition() ) );
    goLive.getSource().getFile().getRemote().setDataServiceConnection( DS );
    s = service.update( "orders", goLive, s.getVersion() );
    assertEquals( DS, s.getDefinition().getSource().getConnection() );
    assertNull( s.getDefinition().getSource().getFile().getStagingTable() );
    assertFalse( "its last load's table is dropped", exists( table ) );

    DatasetDefinition back = json.read( json.write( s.getDefinition() ) );
    back.getSource().getFile().getRemote().setDataServiceConnection( null );
    s = service.update( "orders", back, s.getVersion() );
    assertNull( "loaded again into staging, not the data service's connection", s.getDefinition().getSource().getConnection() );
    p = service.pull( "orders", s.getVersion(), false );
    s = service.stage( "orders", p.dataset.getVersion() ).getDataset();
    assertEquals( "Staging", s.getDefinition().getSource().getConnection() );
  }

  private boolean exists( String table ) throws Exception {
    try ( ResultSet rs = db.getMetaData().getTables( null, null, table, null ) ) {
      return rs.next();
    }
  }
}
