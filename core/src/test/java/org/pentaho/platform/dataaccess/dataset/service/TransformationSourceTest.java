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
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.DatasetValidator;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.source.CsvSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.DatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.Sample;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.platform.dataaccess.dataset.source.TransformationRunner;

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-78: a dataset fed by a PDI transformation, run on each load. */
public class TransformationSourceTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private final DatasetJson json = new DatasetJson();

  private static byte[] ktr( String name ) throws IOException {
    try ( InputStream in = TransformationSourceTest.class.getResourceAsStream( name ) ) {
      return in.readAllBytes();
    }
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:ktr" + UUID.randomUUID(), "SA", "" );
    DatasetFiles files = new DatasetFiles( () -> folder.getRoot().toPath().resolve( "uploads" ), 10 * 1024 * 1024 );
    CsvSourceAdapter csv = new CsvSourceAdapter( files::locate, SourceLimits.standard() );
    org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider connections = TestConnections.pooled( db, "Staging" );
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Staging", () -> null );
    AtomicLong clock = new AtomicLong( 1_800_000_000_000L );
    CsvStager stager = new CsvStager( csv, connections, config::connection, config::schema, 1_000_000, clock::incrementAndGet );
    Map<String, byte[]> repo = Map.of( "/public/etl/orders.ktr", ktr( "orders.ktr" ), "/public/etl/broken.ktr", ktr( "broken.ktr" ) );
    SourceAdapters sources = new SourceAdapters( List.of( csv ), stager, files ).withStaging( config, connections )
      .withPublisher( new InMemoryModelPublisher() ).withTransformations( new TransformationRunner.Kettle(), path -> {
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

  private DatasetDefinition fedBy( String ktr ) {
    return json.read( "{\"schemaVersion\":1,\"id\":\"orders\",\"name\":\"Orders\",\"source\":{\"type\":\"FILE\",\"file\":{\"format\":\"CSV\","
      + "\"remote\":{\"transformation\":\"" + ktr + "\",\"step\":\"Out\",\"parameters\":{\"TAG\":\"q4\"}}}},"
      + "\"columns\":[{\"name\":\"region\",\"sourceName\":\"region\",\"type\":\"STRING\"},{\"name\":\"amount\",\"sourceName\":\"amount\","
      + "\"type\":\"DECIMAL\"},{\"name\":\"day\",\"sourceName\":\"day\",\"type\":\"TIMESTAMP\"},{\"name\":\"tag\",\"sourceName\":\"tag\","
      + "\"type\":\"STRING\"}]}" );
  }

  @Test
  public void describesTheStepsAndParametersToChooseFrom() {
    TransformationRunner.Described d = service.describeTransformation( "/public/etl/orders.ktr" );
    assertEquals( List.of( "Out", "Param", "Rows" ), d.steps );
    assertEquals( Map.of( "TAG", "none" ), d.parameters );
  }

  @Test
  public void eachLoadRunsTheTransformationWithItsParametersAndKeepsItsLog() {
    StoredDataset s = service.create( fedBy( "/public/etl/orders.ktr" ) );
    assertEquals( List.of(), new DatasetValidator().validate( s.getDefinition() ) );
    DatasetService.Pulled p = service.pull( "orders", s.getVersion(), false );
    assertEquals( Long.valueOf( 3 ), p.file.getRows() );
    assertNotNull( p.file.getRunLog() );
    Sample sample = service.sample( "orders", 10, null );
    assertEquals( List.of( "region", "amount", "day", "tag" ), sample.getColumns().stream().map( c -> c.getName() ).collect( Collectors.toList() ) );
    List<Object> first = sample.getRows().get( 0 );
    assertEquals( "EMEA", first.get( 0 ) );
    assertEquals( "10.5", String.valueOf( first.get( 1 ) ) );
    assertTrue( String.valueOf( first.get( 2 ) ), String.valueOf( first.get( 2 ) ).startsWith( "2026-12-01" ) );
    assertEquals( "q4", first.get( 3 ) );
    assertEquals( "NA, East", sample.getRows().get( 1 ).get( 0 ) );

    s = service.stage( "orders", p.dataset.getVersion() ).getDataset();
    DatasetRefresh loaded = service.refreshes( "orders" ).get( 0 );
    assertEquals( Long.valueOf( 3 ), loaded.getRows() );
    assertEquals( p.file.getRunLog(), loaded.getRunLog() );
    RunLogs.RunLog log = service.runLog( "orders", loaded.getRunLog() );
    assertTrue( log.ok );
    assertEquals( "/public/etl/orders.ktr", log.transformation );

    // A scheduled reload runs it again.
    DatasetRefresh again = service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE );
    assertEquals( Long.valueOf( 3 ), again.getRows() );
    assertTrue( !again.getRunLog().equals( loaded.getRunLog() ) );
  }

  @Test
  public void aFailedRunIsAFailedRefreshWithItsLog() {
    service.create( fedBy( "/public/etl/orders.ktr" ) );
    StoredDataset s = service.pull( "orders", service.get( "orders" ).getVersion(), false ).dataset;
    service.stage( "orders", s.getVersion() );
    DatasetDefinition d = service.get( "orders" ).getDefinition();
    d.getSource().getFile().getRemote().setTransformation( "/public/etl/broken.ktr" );
    service.update( "orders", d, service.get( "orders" ).getVersion() );
    try {
      service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE );
      fail();
    } catch ( DatasetApiException e ) {
      assertTrue( e.getMessage(), e.getMessage().startsWith( "The transformation /public/etl/broken.ktr failed" ) );
    }
    DatasetRefresh failed = service.refreshes( "orders" ).get( 0 );
    assertEquals( DatasetRefresh.State.FAILED, failed.getState() );
    assertEquals( DatasetRefresh.Trigger.SCHEDULE, failed.getTrigger() );
    RunLogs.RunLog log = service.runLog( "orders", failed.getRunLog() );
    assertTrue( !log.ok );
    // The step that stops it (Abort here; in tests its plugin is missing, which fails the run as well) is in the log.
    assertTrue( log.log, log.log.contains( "ERROR" ) );
    // The dataset keeps its last good table.
    assertNotNull( service.get( "orders" ).getDefinition().getSource().getFile().getStagingTable() );
  }

  @Test
  public void theValidatorSaysWhatATransformationSourceNeeds() {
    DatasetDefinition d = fedBy( "etl/orders.txt" );
    d.getSource().getFile().getRemote().setStep( " " );
    Map<String, String> problems = new DatasetValidator().validate( d ).stream()
      .collect( Collectors.toMap( DatasetProblem::getPath, DatasetProblem::getMessage ) );
    assertEquals( "must be a transformation's path in the repository, such as /public/etl/orders.ktr",
      problems.get( "source.file.remote.transformation" ) );
    assertEquals( "is required: the step whose rows the dataset reads", problems.get( "source.file.remote.step" ) );
  }
}
