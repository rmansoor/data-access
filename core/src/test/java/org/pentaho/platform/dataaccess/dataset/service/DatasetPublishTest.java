/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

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
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.LegacyIds;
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
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DatasetPublishTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private InMemoryModelPublisher published;
  private final DatasetVersions.InMemory versionStore = new DatasetVersions.InMemory();
  private boolean failPublish;
  private boolean analysisMissing;

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:pub" + UUID.randomUUID(), "SA", "" );
    DatasetFiles files = new DatasetFiles( () -> folder.getRoot().toPath().resolve( "uploads" ), 1024 * 1024 );
    CsvSourceAdapter csv = new CsvSourceAdapter( files::locate, SourceLimits.standard() );
    org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider connections = TestConnections.pooled( db, "Staging" );
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Staging", () -> null );
    AtomicLong clock = new AtomicLong( 1_800_000_000_000L );
    CsvStager stager = new CsvStager( csv, connections, config::connection, config::schema, 1000, clock::incrementAndGet );
    published = new InMemoryModelPublisher() {
      @Override
      public void publish( String connection, org.pentaho.platform.dataaccess.dataset.model.DatasetModelGenerator.Generated g,
                           boolean domain, boolean catalog ) {
        if ( failPublish ) {
          throw new IllegalStateException( "repository unavailable" );
        }
        super.publish( connection, g, domain, catalog );
      }
    };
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
        return false;
      }
    }, () -> "suzy", new InMemoryDatasetSharing( () -> "suzy", List::of ),
      new SourceAdapters( List.of( csv ), stager, files ).withStaging( config, connections ).withPublisher( published )
        .withVersions( versionStore ).analysisInstalled( () -> !analysisMissing ) );
  }

  @After
  public void tearDown() throws Exception {
    db.close();
  }

  /** "Orders" from a CSV of region and amount, uploaded and loaded, with a model of one dimension and one measure. */
  private StoredDataset loadedOrders() {
    DatasetDefinition d = new DatasetDefinition();
    d.setName( "Orders" );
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
    s = service.uploadFile( s.getDefinition().getId(), s.getVersion(), "orders.csv",
      new ByteArrayInputStream( "region,amount\nEMEA,2.50\nNA,3.75\n".getBytes( StandardCharsets.UTF_8 ) ) );
    return service.stage( s.getDefinition().getId(), s.getVersion() ).getDataset();
  }

  private static Column column( String name, ColumnType type ) {
    Column c = new Column();
    c.setName( name );
    c.setSourceName( name );
    c.setType( type );
    return c;
  }

  /** CWBA-1051: a new dataset's first publish gives a Year level "0"; the author can change it, and later publishes keep theirs. */
  @Test
  public void theFirstPublishShowsYearsAsTheyAreAndLaterOnesKeepTheAuthorsFormat() {
    DatasetDefinition d = new DatasetDefinition();
    d.setName( "Cohorts" );
    d.setColumns( new ArrayList<>( List.of( column( "year", ColumnType.INTEGER ), column( "amount", ColumnType.DECIMAL ) ) ) );
    Model m = new Model();
    Dimension time = new Dimension();
    time.setName( "Time" );
    time.setTime( true );
    time.getLevels().add( "year" );
    m.getDimensions().add( time );
    Measure amount = new Measure();
    amount.setName( "Amount" );
    amount.setColumn( "amount" );
    amount.setAggregation( Aggregation.SUM );
    m.getMeasures().add( amount );
    d.setModel( m );
    StoredDataset s = service.create( d );
    String id = s.getDefinition().getId();
    s = service.uploadFile( id, s.getVersion(), "cohorts.csv",
      new ByteArrayInputStream( "year,amount\n2024,2.50\n2025,3.75\n".getBytes( StandardCharsets.UTF_8 ) ) );
    s = service.stage( id, s.getVersion() ).getDataset();

    DatasetService.Published first = service.publish( id, s.getVersion() );
    DatasetDefinition stored = service.get( id ).getDefinition();
    assertEquals( "0", stored.getColumns().get( 0 ).getFormat() );
    assertNull( stored.getColumns().get( 1 ).getFormat() );
    assertTrue( published.domains.get( first.getIds().getDomainId() ).contains( "body=\"0\" name=\"mask\"" ) );

    // the author prefers separators; publishing again keeps that
    stored.getColumns().get( 0 ).setFormat( "#,##0" );
    s = service.update( id, stored, service.get( id ).getVersion() );
    service.publish( id, s.getVersion() );
    assertEquals( "#,##0", service.get( id ).getDefinition().getColumns().get( 0 ).getFormat() );

    // and clearing it doesn't bring "0" back: only a new dataset's first publish adds it
    stored = service.get( id ).getDefinition();
    stored.getColumns().get( 0 ).setFormat( null );
    s = service.update( id, stored, service.get( id ).getVersion() );
    service.publish( id, s.getVersion() );
    assertNull( service.get( id ).getDefinition().getColumns().get( 0 ).getFormat() );
  }

  @Test
  public void loadingRecordsTheStagedColumns() {
    DatasetDefinition d = loadedOrders().getDefinition();
    List<String> staged = new ArrayList<>();
    d.getSource().getFile().getStagedColumns().forEach( c -> staged.add( c.getSourceName() + "=" + c.getName() ) );
    assertEquals( List.of( "region=REGION", "amount=AMOUNT" ), staged );
  }

  @Test
  public void publishesTheDomainAndCatalogAndKeepsTheIds() {
    StoredDataset s = loadedOrders();
    DatasetService.Published p = service.publish( "orders", s.getVersion() );
    assertEquals( "orders.xmi", p.getIds().getDomainId() );
    assertEquals( "Orders", p.getIds().getCatalogName() );
    assertTrue( p.isAnalysis() );
    assertTrue( published.domains.containsKey( "orders.xmi" ) );
    assertTrue( published.catalogs.get( "Orders" ).contains( "<Table name=\"" + s.getDefinition().getSource().getFile().getStagingTable() + "\"/>" ) );
    assertEquals( "Staging", published.catalogConnections.get( "Orders" ) );

    // The ids are now part of the definition, so the version moved.
    assertNotEquals( s.getVersion(), p.getDataset().getVersion() );
    LegacyIds kept = service.get( "orders" ).getDefinition().getLegacy();
    assertEquals( "orders.xmi", kept.getDomainId() );
    assertEquals( "Orders", kept.getCatalogName() );
  }

  /** CWBA-1036: without the Analysis plugin the metadata model is published and the analysis model isn't, saying why. */
  @Test
  public void withoutTheAnalysisPluginOnlyTheMetadataModelIsPublished() {
    analysisMissing = true;
    StoredDataset s = loadedOrders();
    DatasetService.Published p = service.publish( "orders", s.getVersion() );
    assertTrue( published.domains.containsKey( "orders.xmi" ) );
    assertFalse( published.catalogs.containsKey( "Orders" ) );
    assertFalse( p.isAnalysis() );
    assertTrue( p.getWarnings().contains( DatasetService.NO_ANALYSIS ) );
    // the names stay reserved, so once the plugin is installed the next publish makes the analysis model under them
    assertEquals( "Orders", service.get( "orders" ).getDefinition().getLegacy().getCatalogName() );

    analysisMissing = false;
    DatasetService.Published again = service.publish( "orders", service.get( "orders" ).getVersion() );
    assertTrue( again.isAnalysis() );
    assertTrue( published.catalogs.containsKey( "Orders" ) );
    assertFalse( again.getWarnings().contains( DatasetService.NO_ANALYSIS ) );
  }

  @Test
  public void republishingReplacesTheSameFilesWithTheSameBytes() {
    StoredDataset s = loadedOrders();
    DatasetService.Published first = service.publish( "orders", s.getVersion() );
    String xmi = published.domains.get( "orders.xmi" );
    String schema = published.catalogs.get( "Orders" );
    DatasetService.Published again = service.publish( "orders", first.getDataset().getVersion() );
    assertEquals( "unchanged when the ids were already kept", first.getDataset().getVersion(), again.getDataset().getVersion() );
    assertEquals( xmi, published.domains.get( "orders.xmi" ) );
    assertEquals( schema, published.catalogs.get( "Orders" ) );
    assertEquals( 1, published.domains.size() );
  }

  @Test
  public void renamingDoesntMoveWhatReportsUse() {
    StoredDataset s = loadedOrders();
    s = service.publish( "orders", s.getVersion() ).getDataset();
    DatasetDefinition d = s.getDefinition();
    d.setName( "Orders by region" );
    s = service.update( "orders", d, s.getVersion() );
    service.publish( "orders", s.getVersion() );
    assertEquals( List.of( "Orders" ), new ArrayList<>( published.catalogs.keySet() ) );
  }

  @Test
  public void aFirstPublishDoesntTakeAnotherSourcesNames() {
    published.domains.put( "orders.xmi", "<another data source/>" );
    published.catalogs.put( "Orders", "<another schema/>" );
    StoredDataset s = loadedOrders();
    DatasetService.Published p = service.publish( "orders", s.getVersion() );
    assertEquals( "orders-2.xmi", p.getIds().getDomainId() );
    assertEquals( "Orders (2)", p.getIds().getCatalogName() );
    assertEquals( "<another schema/>", published.catalogs.get( "Orders" ) );
  }

  @Test
  public void clientsCantSetThePublishedIds() {
    StoredDataset s = loadedOrders();
    DatasetDefinition d = s.getDefinition();
    LegacyIds theirs = new LegacyIds();
    theirs.setDomainId( "someone-elses.xmi" );
    theirs.setModelId( "MODEL_1" );
    theirs.setCatalogName( "SteelWheels" );
    d.setLegacy( theirs );
    s = service.update( "orders", d, s.getVersion() );
    assertNull( s.getDefinition().getLegacy() );
    assertEquals( "orders.xmi", service.publish( "orders", s.getVersion() ).getIds().getDomainId() );
    assertFalse( published.catalogs.containsKey( "SteelWheels" ) );
  }

  @Test
  public void aFileMustBeLoadedBeforePublishing() {
    DatasetDefinition d = new DatasetDefinition();
    d.setName( "Draft" );
    d.setColumns( new ArrayList<>( List.of( column( "region", ColumnType.STRING ) ) ) );
    StoredDataset s = service.create( d );
    s = service.uploadFile( "draft", s.getVersion(), "draft.csv",
      new ByteArrayInputStream( "region\nEMEA\n".getBytes( StandardCharsets.UTF_8 ) ) );
    try {
      service.publish( "draft", s.getVersion() );
      fail( "published" );
    } catch ( DatasetApiException e ) {
      assertEquals( Code.VALIDATION_FAILED, e.getCode() );
    }
    assertTrue( published.domains.isEmpty() );
  }

  @Test
  public void anInvalidModelIsntPublished() {
    StoredDataset s = loadedOrders();
    DatasetDefinition d = s.getDefinition();
    // two measures with one name (a measure may share a dimension's name, as in Mondrian)
    DatasetDefinition.Measure twin = new DatasetDefinition.Measure();
    twin.setName( d.getModel().getMeasures().get( 0 ).getName() );
    twin.setColumn( d.getModel().getMeasures().get( 0 ).getColumn() );
    twin.setAggregation( DatasetDefinition.Aggregation.MAXIMUM );
    d.getModel().getMeasures().add( twin );
    s = service.update( "orders", d, s.getVersion() ); // a draft may be invalid
    try {
      service.publish( "orders", s.getVersion() );
      fail( "published" );
    } catch ( DatasetApiException e ) {
      assertEquals( Code.VALIDATION_FAILED, e.getCode() );
      assertEquals( "model.measures[" + ( d.getModel().getMeasures().size() - 1 ) + "].name", e.getPath() );
    }
    assertTrue( published.domains.isEmpty() );
  }

  @Test
  public void aStaleVersionIsRefused() {
    loadedOrders();
    try {
      service.publish( "orders", "1.0" );
      fail( "published" );
    } catch ( DatasetApiException e ) {
      assertEquals( Code.STALE_VERSION, e.getCode() );
    }
  }

  @Test
  public void deletingUnpublishes() {
    StoredDataset s = loadedOrders();
    s = service.publish( "orders", s.getVersion() ).getDataset();
    service.delete( "orders", s.getVersion() );
    assertTrue( published.domains.isEmpty() );
    assertTrue( published.catalogs.isEmpty() );
  }

  @Test
  public void suggestsAModelFromTheKeptColumns() {
    loadedOrders();
    Model m = service.suggestModel( "orders" );
    List<String> measures = new ArrayList<>();
    m.getMeasures().forEach( x -> measures.add( x.getAggregation() + "(" + x.getColumn() + ")" ) );
    assertEquals( List.of( "SUM(amount)" ), measures );
    assertEquals( 2, m.getDimensions().size() );
  }

  /**
   * Report users see a published model only when its metadata security names them (the platform's hasAccess): everyone
   * signed in, as the Data Source Wizard published, or the owner and the people it is shared with.
   */
  @Test
  public void reportsFollowWhoTheDatasetIsSharedWith() {
    StoredDataset orders = loadedOrders();
    String id = orders.getDefinition().getId();
    service.publish( id, service.get( id ).getVersion() );
    String xmi = published.domains.get( id + ".xmi" );
    assertTrue( xmi, xmi.contains( "&lt;name&gt;Authenticated&lt;/name&gt;&lt;/owner&gt; &lt;rights&gt;1&lt;/rights&gt;" ) );

    service.setSharing( id, DatasetShare.restricted( List.of(
      new DatasetShare.Entry( "Sales", DatasetShare.RecipientType.ROLE, DatasetShare.Access.READ ) ) ), service.getSharing( id ).tag() );
    xmi = published.domains.get( id + ".xmi" );
    assertFalse( xmi, xmi.contains( "&lt;name&gt;Authenticated&lt;/name&gt;" ) );
    // Shared to use: read. The owner: every right.
    assertTrue( xmi, xmi.contains( "&lt;type&gt;role&lt;/type&gt;&lt;name&gt;Sales&lt;/name&gt;&lt;/owner&gt; &lt;rights&gt;1&lt;/rights&gt;" ) );
    assertTrue( xmi, xmi.contains( "&lt;type&gt;user&lt;/type&gt;&lt;name&gt;suzy&lt;/name&gt;&lt;/owner&gt; &lt;rights&gt;31&lt;/rights&gt;" ) );

    // Review of #24: when the published model can't follow, the sharing stays as it was, and says so.
    failPublish = true;
    DatasetShare before = service.getSharing( id );
    try {
      service.setSharing( id, DatasetShare.unrestricted(), before.tag() );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
      assertTrue( e.getMessage(), e.getMessage().startsWith( "The sharing was not changed" ) );
    }
    assertTrue( service.getSharing( id ).isRestricted() );
    assertEquals( xmi, published.domains.get( id + ".xmi" ) );
  }

  /**
   * CWBA-76: each publish is a version (who, when, why); two versions compare by what changed; restoring one publishes
   * it again as a new version, generating the same XMI and Mondrian schema as when it was first published.
   */
  @Test
  public void publishesAreVersionsThatCompareAndRestore() {
    String id = loadedOrders().getDefinition().getId();
    service.publish( id, service.get( id ).getVersion(), "First cut", null );
    String firstXmi = published.domains.get( id + ".xmi" );
    String firstSchema = published.catalogs.get( "Orders" );

    // A different total, a description and a format, published.
    DatasetDefinition d = service.get( id ).getDefinition();
    d.getModel().getMeasures().get( 0 ).setAggregation( Aggregation.AVERAGE );
    d.getColumns().get( 1 ).setFormat( "#,##0.00" );
    d.setDescription( "Orders by region" );
    service.update( id, d, service.get( id ).getVersion() );
    service.publish( id, service.get( id ).getVersion(), null, null );
    assertNotEquals( firstSchema, published.catalogs.get( "Orders" ) );

    List<DatasetVersion> versions = service.versions( id );
    assertEquals( List.of( 2, 1 ), versions.stream().map( DatasetVersion::getNumber ).collect( Collectors.toList() ) );
    assertEquals( "suzy", versions.get( 1 ).getAuthor() );
    assertEquals( "First cut", versions.get( 1 ).getNote() );
    assertNull( versions.get( 0 ).getDefinition() ); // lists leave the definitions out
    assertNotNull( service.version( id, 1 ).getDefinition() );

    List<String> changes = service.diff( id, 1, 2 ).stream()
      .map( c -> c.getSection() + " " + c.getKind() + " " + ( c.getName() == null ? "" : c.getName() ) + " " + c.getFields() )
      .collect( Collectors.toList() );
    assertEquals( List.of( "description CHANGED  null", "columns CHANGED amount [format]", "measures CHANGED Amount [aggregation]" ), changes );

    // Against the dataset as it is now: an unsaved-to-publish change shows too.
    d = service.get( id ).getDefinition();
    d.getModel().getMeasures().get( 0 ).setName( "Average amount" );
    service.update( id, d, service.get( id ).getVersion() );
    assertEquals( List.of( "measures REMOVED Amount", "measures ADDED Average amount" ), service.diff( id, 2, null ).stream()
      .map( c -> c.getSection() + " " + c.getKind() + " " + c.getName() ).collect( Collectors.toList() ) );

    // Restore the first: published again, as version 3, exactly as it was.
    DatasetService.Published p = service.restore( id, 1, service.get( id ).getVersion(), null );
    assertEquals( firstXmi, published.domains.get( id + ".xmi" ) );
    assertEquals( firstSchema, published.catalogs.get( "Orders" ) );
    DatasetVersion third = service.versions( id ).get( 0 );
    assertEquals( 3, third.getNumber() );
    assertEquals( Integer.valueOf( 1 ), third.getRestoredFrom() );
    assertEquals( "Restored version 1", third.getNote() );
    assertEquals( List.of(), service.diff( id, 1, 3 ) );
    assertEquals( "Amount", p.getDataset().getDefinition().getModel().getMeasures().get( 0 ).getName() );

    // Restoring needs the version last read, and a version that exists.
    try {
      service.restore( id, 9, service.get( id ).getVersion(), null );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.NOT_FOUND, e.getCode() );
    }
    // Deleting the dataset deletes its versions.
    service.delete( id, service.get( id ).getVersion() );
    assertTrue( versionStore.list( id ).isEmpty() );
  }

  // ------------------------------------------------------------------------------------------------
  // Independent models (CWBA-348)

  @Test
  public void aDetachedCatalogIsntReplacedOrRemoved() {
    StoredDataset s = service.publish( "orders", loadedOrders().getVersion() ).getDataset();
    s = service.detach( "orders", s.getVersion(), DatasetService.Artifact.CATALOG );
    assertNotNull( s.getDefinition().getLegacy().getCatalogDetached() );
    assertEquals( "suzy", s.getDefinition().getLegacy().getCatalogDetached().getBy() );
    assertNull( s.getDefinition().getLegacy().getDomainDetached() );

    // edited in a model designer
    published.catalogs.put( "Orders", "<edited in Studio Models/>" );
    published.domains.put( "orders.xmi", "<stale/>" );
    DatasetService.Published again = service.publish( "orders", s.getVersion() );
    assertEquals( "<edited in Studio Models/>", published.catalogs.get( "Orders" ) );
    assertNotEquals( "the domain is still the dataset's", "<stale/>", published.domains.get( "orders.xmi" ) );
    assertFalse( again.isAnalysis() );
    assertTrue( again.getWarnings().toString(), again.getWarnings().stream().anyMatch( w -> w.contains( "Orders is independent" ) ) );

    // a later change to the dataset keeps it detached
    DatasetDefinition d = again.getDataset().getDefinition();
    d.setDescription( "changed" );
    s = service.update( "orders", d, again.getDataset().getVersion() );
    assertNotNull( service.get( "orders" ).getDefinition().getLegacy().getCatalogDetached() );

    service.delete( "orders", s.getVersion() );
    assertFalse( published.domains.containsKey( "orders.xmi" ) );
    assertEquals( "deleting the dataset leaves an independent model", "<edited in Studio Models/>", published.catalogs.get( "Orders" ) );
  }

  @Test
  public void reattachingLetsTheNextPublishReplaceIt() {
    StoredDataset s = service.publish( "orders", loadedOrders().getVersion() ).getDataset();
    String generated = published.catalogs.get( "Orders" );
    s = service.detach( "orders", s.getVersion(), DatasetService.Artifact.BOTH );
    published.catalogs.put( "Orders", "<edited/>" );
    published.domains.put( "orders.xmi", "<edited/>" );
    s = service.reattach( "orders", s.getVersion(), DatasetService.Artifact.BOTH );
    assertNull( s.getDefinition().getLegacy().getCatalogDetached() );
    assertNull( s.getDefinition().getLegacy().getDomainDetached() );
    service.publish( "orders", s.getVersion() );
    assertEquals( generated, published.catalogs.get( "Orders" ) );
    assertNotEquals( "<edited/>", published.domains.get( "orders.xmi" ) );
  }

  @Test
  public void onlyWhatWasPublishedCanBeDetached() {
    StoredDataset s = loadedOrders();
    DatasetApiException e = assertThrows( DatasetApiException.class, () -> service.detach( "orders", s.getVersion(), DatasetService.Artifact.DOMAIN ) );
    assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
  }

  @Test
  public void detachingNeedsTheCurrentVersionAndAKnownArtifact() {
    StoredDataset s = service.publish( "orders", loadedOrders().getVersion() ).getDataset();
    assertEquals( DatasetApiException.Code.STALE_VERSION,
      assertThrows( DatasetApiException.class, () -> service.detach( "orders", "not-the-version", DatasetService.Artifact.DOMAIN ) ).getCode() );
    assertEquals( DatasetApiException.Code.INVALID_REQUEST,
      assertThrows( DatasetApiException.class, () -> DatasetService.Artifact.parse( "cube" ) ).getCode() );
    assertEquals( DatasetService.Artifact.CATALOG, DatasetService.Artifact.parse( " Catalog " ) );
    // detaching what is detached already changes nothing
    StoredDataset once = service.detach( "orders", s.getVersion(), DatasetService.Artifact.DOMAIN );
    assertEquals( once.getVersion(), service.detach( "orders", once.getVersion(), DatasetService.Artifact.DOMAIN ).getVersion() );
  }
}
