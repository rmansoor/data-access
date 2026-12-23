/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset.service;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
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
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.model.DatasetPreview;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.service.DatasetShare.Access;
import org.pentaho.platform.dataaccess.dataset.service.DatasetShare.Entry;
import org.pentaho.platform.dataaccess.dataset.service.DatasetShare.RecipientType;
import org.pentaho.platform.dataaccess.dataset.source.CsvSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.DatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;

import java.io.ByteArrayInputStream;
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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-828: a file dataset's previews before its first save read a draft table of its first rows, made for one user and
 * one HTTP session only, never shown to anyone else, and always cleaned up.
 */
public class DraftTablesTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private String user = "suzy";
  private boolean admin;
  private final AtomicLong now = new AtomicLong( 1_800_000_000_000L );
  private InMemoryDatasetSharing sharing;
  private DatasetService service;
  private CsvStager stager;
  private final DatasetJson json = new DatasetJson();

  @BeforeClass
  public static void databaseTypes() {
    org.pentaho.di.core.plugins.PluginRegistry.addPluginType( org.pentaho.di.core.plugins.DatabasePluginType.getInstance() );
    try {
      org.pentaho.di.core.plugins.PluginRegistry.init( true );
    } catch ( org.pentaho.di.core.exception.KettlePluginException e ) {
      throw new IllegalStateException( e );
    }
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:draft" + UUID.randomUUID(), "SA", "" );
    org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider staging = TestConnections.pooled( db, "Staging" );
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Staging", () -> null );
    DatasetFiles files = new DatasetFiles( () -> folder.getRoot().toPath().resolve( "uploads" ), 10 * 1024 * 1024 );
    CsvSourceAdapter csv = new CsvSourceAdapter( files::locate, SourceLimits.standard() );
    stager = new CsvStager( csv, staging, config::connection, config::schema, 1_000_000, new AtomicLong( 1_800_000_000_000L )::incrementAndGet );
    sharing = new InMemoryDatasetSharing( () -> user, List::of );
    service = new DatasetService( new InMemoryDatasetStore(), new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true;
      }

      @Override
      public boolean canAdminister() {
        return admin;
      }
    }, () -> user, sharing, new SourceAdapters( List.of( csv ), stager, files ).withStaging( config, staging )
      .withPublisher( new InMemoryModelPublisher() ) );
    service.drafts = new DraftTables( now::get );
  }

  @After
  public void tearDown() throws Exception {
    service.drafts.clear();
    db.close();
  }

  // ------------------------------------------------------------------------------------------------

  @Test
  public void previewsTheFirstRowsBeforeTheFirstSave() throws Exception {
    StoredDataset s = sales( "region,amount\nEast,10\nWest,20\nEast,5\n" );
    DatasetService.DraftTable t = service.prepareDraftTable( "sales", "s1" );
    assertTrue( t.isReady() );
    assertFalse( t.isLoaded() );
    assertEquals( 3, t.getRows() );
    assertFalse( t.isCapped() );
    assertEquals( List.of( "one draft table, of the draft shape" ), drafts().size() == 1 && CsvStager.isDraftTable( drafts().get( 0 ) )
      ? List.of( "one draft table, of the draft shape" ) : drafts() );
    assertTrue( "no real load happened", loaded().isEmpty() );

    String rows = String.valueOf( service.preview( "sales", null, byRegion(), "s1" ).getRows() );
    assertTrue( rows, rows.contains( "East" ) && rows.contains( "15" ) && rows.contains( "West" ) );
    // a draft from the editor reads the same table; it can't point the preview anywhere else
    DatasetDefinition draft = copy( s.getDefinition() );
    draft.setDescription( "edited, not saved" );
    rows = String.valueOf( service.preview( "sales", draft, byRegion(), "s1" ).getRows() );
    assertTrue( rows, rows.contains( "West" ) );
    // the answer never names the table
    assertFalse( json.write( s.getDefinition() ).contains( "dsp_" ) );
    assertNull( service.get( "sales" ).getDefinition().getSource().getFile().getStagingTable() );
  }

  @Test
  public void anotherUserIsRefusedEvenWhenAllowedToReadTheDataset() throws Exception {
    sales( "region,amount\nEast,10\n" );
    service.prepareDraftTable( "sales", "s1" );
    sharing.set( "sales", DatasetShare.restricted( List.of( new Entry( "joe", RecipientType.USER, Access.WRITE ) ) ) );
    user = "joe";
    notLoaded( () -> service.preview( "sales", null, byRegion(), "s1" ) );
    // an administrator, who may read every draft, is refused too: the table is suzy's
    user = "admin";
    admin = true;
    notLoaded( () -> service.preview( "sales", null, byRegion(), "s1" ) );
  }

  @Test
  public void anotherSessionOrNoSessionIsRefused() throws Exception {
    sales( "region,amount\nEast,10\n" );
    service.prepareDraftTable( "sales", "s1" );
    notLoaded( () -> service.preview( "sales", null, byRegion(), "s2" ) );
    notLoaded( () -> service.preview( "sales", null, byRegion(), null ) );
    notLoaded( () -> service.preview( "sales", null, byRegion() ) );
  }

  @Test
  public void aForgedDraftTableNameIsRefused() throws Exception {
    StoredDataset s = sales( "region,amount\nEast,10\n" );
    service.prepareDraftTable( "sales", "s1" );
    String table = drafts().get( 0 );
    // another session names the table outright in its draft: the server's fields replace it, and the registry refuses it
    DatasetDefinition draft = copy( s.getDefinition() );
    draft.getSource().setConnection( "Staging" );
    draft.getSource().getFile().setStagingTable( table );
    notLoaded( () -> service.preview( "sales", draft, byRegion(), "s2" ) );
  }

  @Test
  public void withoutASessionNoTableIsMadeAndTheReasonSaysToSave() throws Exception {
    sales( "region,amount\nEast,10\n" );
    DatasetService.DraftTable t = service.prepareDraftTable( "sales", null );
    assertFalse( t.isReady() );
    assertEquals( DatasetService.NOT_LOADED, t.getReason() );
    assertTrue( drafts().isEmpty() );
  }

  @Test
  public void stopsAtTheFirstThousandRows() throws Exception {
    StringBuilder csv = new StringBuilder( "region,amount\n" );
    for ( int i = 0; i < 2500; i++ ) {
      csv.append( i % 2 == 0 ? "East" : "West" ).append( ',' ).append( 1 ).append( '\n' );
    }
    sales( csv.toString() );
    DatasetService.DraftTable t = service.prepareDraftTable( "sales", "s1" );
    assertTrue( t.isReady() );
    assertTrue( t.isCapped() );
    assertEquals( DraftTables.ROW_CAP, t.getRows() );
    assertEquals( DraftTables.ROW_CAP, t.getCap() );
    assertEquals( DraftTables.ROW_CAP, count( drafts().get( 0 ) ) );
  }

  @Test
  public void stopsAtTheCharacterCap() throws Exception {
    sales( "region,amount\nEast,10\nWest,20\nNorth,30\n" );
    DatasetDefinition.Source source = service.get( "sales" ).getDefinition().getSource();
    org.pentaho.platform.dataaccess.dataset.source.StagedTable t =
      stager.stageDraft( List.of( source ), service.get( "sales" ).getDefinition().getColumns(), 1000, 6 );
    assertTrue( t.isCapped() );
    assertTrue( "stopped before the third row: " + t.getRows(), t.getRows() < 3 );
    stager.dropDraft( t.getConnection(), t.getTable() );
  }

  @Test
  public void cancelDropsTheTable() throws Exception {
    sales( "region,amount\nEast,10\n" );
    service.prepareDraftTable( "sales", "s1" );
    user = "joe";
    service.dropDraftTable( "sales", "s1" ); // joe's cancel doesn't drop suzy's table
    assertEquals( 1, drafts().size() );
    user = "suzy";
    service.dropDraftTable( "sales", "s1" );
    assertTrue( drafts().isEmpty() );
    assertEquals( 0, service.drafts.size() );
  }

  @Test
  public void idleTablesAreDroppedAfterThirtyMinutes() throws Exception {
    sales( "region,amount\nEast,10\n" );
    service.prepareDraftTable( "sales", "s1" );
    now.addAndGet( DraftTables.IDLE_MILLIS - 1000 );
    service.preview( "sales", null, byRegion(), "s1" ); // using it keeps it
    now.addAndGet( DraftTables.IDLE_MILLIS - 1000 );
    assertEquals( 0, service.drafts.sweepIdle() );
    assertEquals( 1, drafts().size() );
    now.addAndGet( 2000 );
    assertEquals( 1, service.drafts.sweepIdle() );
    assertTrue( drafts().isEmpty() );
    notLoaded( () -> service.preview( "sales", null, byRegion(), "s1" ) );
  }

  @Test
  public void aRestartDropsOnlyDraftTablesNeverLoadedOnes() throws Exception {
    StoredDataset s = sales( "region,amount\nEast,10\n" );
    service.stage( "sales", s.getVersion() ); // a real load: ds_...
    sales2();
    service.prepareDraftTable( "other", "s1" );
    try ( Statement st = db.createStatement() ) {
      // names that are close but aren't draft tables
      st.execute( "CREATE TABLE DSP_NOTHEX0000ZZ (X INT)" );
      st.execute( "CREATE TABLE DSP_0123456789AB_X (X INT)" );
      st.execute( "CREATE TABLE MYDSP_0123456789AB (X INT)" );
    }
    List<String> loaded = loaded();
    assertEquals( 1, loaded.size() );
    assertEquals( 1, drafts().size() );

    // a restart: the registry is gone, the tables are not
    service.drafts = new DraftTables( now::get );
    assertEquals( 1, service.dropLeftDraftTables() );
    assertTrue( drafts().isEmpty() );
    assertEquals( "the real load's table is untouched", loaded, loaded() );
    List<String> all = tables( "%" );
    assertTrue( all.toString(), all.containsAll( List.of( "DSP_NOTHEX0000ZZ", "DSP_0123456789AB_X", "MYDSP_0123456789AB" ) ) );
  }

  @Test
  public void loadingDeletingOrChangingTheFileDropsTheDraftTable() throws Exception {
    StoredDataset s = sales( "region,amount\nEast,10\n" );
    service.prepareDraftTable( "sales", "s1" );
    String first = drafts().get( 0 );
    // a new file: the old table goes and the next preparation reads the new file
    s = service.uploadFile( "sales", service.get( "sales" ).getVersion(), "sales.csv",
      new ByteArrayInputStream( "region,amount\nNorth,7\n".getBytes( StandardCharsets.UTF_8 ) ) );
    notLoaded( () -> service.preview( "sales", null, byRegion(), "s1" ) );
    assertTrue( drafts().isEmpty() );
    service.prepareDraftTable( "sales", "s1" );
    assertFalse( drafts().contains( first ) );
    String rows = String.valueOf( service.preview( "sales", null, byRegion(), "s1" ).getRows() );
    assertTrue( rows, rows.contains( "North" ) );
    // loading drops it; the preview then reads the loaded table
    service.stage( "sales", s.getVersion() );
    assertTrue( drafts().isEmpty() );
    assertTrue( service.prepareDraftTable( "sales", "s1" ).isLoaded() );
    // deleting drops it too
    sales2();
    service.prepareDraftTable( "other", "s1" );
    assertEquals( 1, drafts().size() );
    service.delete( "other", service.get( "other" ).getVersion() );
    assertTrue( drafts().isEmpty() );
  }

  @Test
  public void endingTheSessionDropsItsTables() throws Exception {
    sales( "region,amount\nEast,10\n" );
    sales2();
    service.prepareDraftTable( "sales", "s1" );
    service.prepareDraftTable( "other", "s1" );
    service.prepareDraftTable( "sales", "s2" );
    assertEquals( 3, drafts().size() );
    service.drafts.removeSession( "s1" );
    assertEquals( 1, drafts().size() );
  }

  @Test
  public void keepsAtMostTwentyDroppingTheLongestUnused() throws Exception {
    sales( "region,amount\nEast,10\n" );
    for ( int i = 0; i < DraftTables.MAX_TABLES + 3; i++ ) {
      now.incrementAndGet();
      service.prepareDraftTable( "sales", "session" + i );
    }
    assertEquals( DraftTables.MAX_TABLES, drafts().size() );
    assertEquals( DraftTables.MAX_TABLES, service.drafts.size() );
    notLoaded( () -> service.preview( "sales", null, byRegion(), "session0" ) );
    String rows = String.valueOf( service.preview( "sales", null, byRegion(), "session" + ( DraftTables.MAX_TABLES + 2 ) ).getRows() );
    assertTrue( rows, rows.contains( "East" ) );
  }

  @Test
  public void onlyDraftShapedNamesAreDropped() {
    assertTrue( CsvStager.isDraftTable( "dsp_0123456789ab" ) );
    assertTrue( CsvStager.isDraftTable( "STAGING.DSP_0123456789AB" ) );
    assertFalse( CsvStager.isDraftTable( "ds_sales_abc123" ) );
    assertFalse( CsvStager.isDraftTable( "dsp_0123456789ab_x" ) );
    assertFalse( CsvStager.isDraftTable( "dsp_0123456789a" ) );
    assertFalse( CsvStager.isDraftTable( "mydsp_0123456789ab" ) );
    assertFalse( CsvStager.isDraftTable( null ) );
  }

  // ------------------------------------------------------------------------------------------------

  private StoredDataset sales( String csv ) {
    return dataset( "Sales", csv );
  }

  private StoredDataset sales2() {
    return dataset( "Other", "region,amount\nSouth,1\n" );
  }

  private StoredDataset dataset( String name, String csv ) {
    DatasetDefinition d = new DatasetDefinition();
    d.setName( name );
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
    return service.uploadFile( s.getDefinition().getId(), s.getVersion(), name.toLowerCase() + ".csv",
      new ByteArrayInputStream( csv.getBytes( StandardCharsets.UTF_8 ) ) );
  }

  private static Column column( String name, ColumnType type ) {
    Column c = new Column();
    c.setName( name );
    c.setSourceName( name );
    c.setType( type );
    return c;
  }

  private DatasetDefinition copy( DatasetDefinition d ) {
    return json.read( json.write( d ) );
  }

  private static DatasetPreview.Request byRegion() {
    DatasetPreview.Request r = new DatasetPreview.Request();
    r.setFields( List.of( "region" ) );
    r.setMeasures( List.of( "Amount" ) );
    return r;
  }

  private static void notLoaded( Runnable call ) {
    try {
      call.run();
      fail( "expected the not-loaded answer" );
    } catch ( DatasetApiException e ) {
      assertEquals( Code.VALIDATION_FAILED, e.getCode() );
      assertEquals( DatasetService.DRAFT_TABLE, e.getPath() );
      assertEquals( DatasetService.NOT_LOADED, e.getMessage() );
    }
  }

  private List<String> drafts() throws Exception {
    return tables( "DSP_%" ).stream().filter( CsvStager::isDraftTable ).collect( java.util.stream.Collectors.toList() );
  }

  private List<String> loaded() throws Exception {
    return tables( "DS\\_%" ).stream().filter( n -> !n.startsWith( "DSP_" ) ).collect( java.util.stream.Collectors.toList() );
  }

  private List<String> tables( String pattern ) throws Exception {
    List<String> names = new ArrayList<>();
    try ( ResultSet rs = db.getMetaData().getTables( null, null, pattern, new String[] { "TABLE" } ) ) {
      while ( rs.next() ) {
        names.add( rs.getString( "TABLE_NAME" ) );
      }
    }
    return names;
  }

  private long count( String table ) throws Exception {
    try ( Statement st = db.createStatement(); ResultSet rs = st.executeQuery( "SELECT COUNT(*) FROM " + table ) ) {
      rs.next();
      return rs.getLong( 1 );
    }
  }
}
