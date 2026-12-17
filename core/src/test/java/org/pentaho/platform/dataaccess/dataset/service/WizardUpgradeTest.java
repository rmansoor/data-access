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

import org.junit.Before;
import org.junit.Test;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.util.XmiParser;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.migration.WizardSourceConverter;
import org.pentaho.platform.dataaccess.dataset.migration.WizardSources;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService.WizardSource;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-64: upgrading Data Source Wizard sources to datasets. */
public class WizardUpgradeTest {

  private InMemoryDatasetStore store;
  private WizardSources.InMemory wizard;
  private boolean manage = true;
  private boolean admin = true;
  private String user = "admin";
  private DatasetService service;
  private InMemoryModelPublisher publisher;

  static Domain parse( String xmi ) throws Exception {
    return new XmiParser().parseXmi( new ByteArrayInputStream( xmi.getBytes( StandardCharsets.UTF_8 ) ) );
  }

  static String file( String name ) throws Exception {
    return Files.readString( Path.of( "src/test/resources/" + name + ".xmi" ) );
  }

  @Before
  public void setUp() throws Exception {
    store = new InMemoryDatasetStore();
    wizard = new WizardSources.InMemory();
    for ( String name : new String[] { "Sample_CSV", "Sample_SQL_Query", "Sample_DB_Table_Joins", "Sample_Star_Schema", "SampleDataOlap" } ) {
      String xmi = file( name );
      wizard.add( name + ".xmi", parse( xmi ), xmi );
    }
    // a wizard source whose saved state was damaged
    String broken = file( "Sample_SQL_Query" );
    Domain b = parse( broken );
    WizardSourceConverter.wizardModel( b ).setProperty( "datasourceModel", "<not-the-wizard/>" );
    wizard.add( "Broken.xmi", b, broken );
    wizard.addSchema( "Sample CSV", "<Schema name=\"Sample CSV\"/>" );
    publisher = new InMemoryModelPublisher();
    service = new DatasetService( store, new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return manage;
      }

      @Override
      public boolean canAdminister() {
        return admin;
      }
    }, () -> user, new InMemoryDatasetSharing( () -> user, List::of ), SourceAdapters.none().withWizardSources( wizard ).withPublisher( publisher ) );
  }

  private Map<String, WizardSource> listed() {
    return service.wizardSources().stream().collect( Collectors.toMap( WizardSource::getDomainId, w -> w ) );
  }

  @Test
  public void listsWizardSourcesOnlyWithWhetherTheyCanBeUpgraded() {
    Map<String, WizardSource> list = listed();
    assertEquals( List.of( "Broken.xmi", "Sample_CSV.xmi", "Sample_DB_Table_Joins.xmi", "Sample_SQL_Query.xmi", "Sample_Star_Schema.xmi" ),
      list.keySet().stream().sorted().collect( Collectors.toList() ) );
    assertEquals( WizardSource.Status.READY, list.get( "Sample_CSV.xmi" ).getStatus() );
    assertEquals( WizardSourceConverter.Kind.CSV, list.get( "Sample_CSV.xmi" ).getKind() );
    assertEquals( WizardSource.Status.UNREADABLE, list.get( "Broken.xmi" ).getStatus() );
    assertNotNull( list.get( "Broken.xmi" ).getReason() );
  }

  @Test
  public void previewStoresNothing() {
    DatasetService.WizardPreview p = service.wizardSource( "Sample_SQL_Query.xmi" );
    assertTrue( p.getConversion().isReadable() );
    assertNull( p.getCheck().getUnpublishable() );
    assertNull( p.getDatasetId() );
    assertTrue( store.list().isEmpty() );
    // a chain of joins (a snowflake) publishes since CWBA-73
    assertNull( service.wizardSource( "Sample_DB_Table_Joins.xmi" ).getCheck().getUnpublishable() );
  }

  @Test
  public void upgradeStoresTheDefinitionAndKeepsTheOriginal() throws Exception {
    // this server can't load the file again: an administrator keeps the wizard's table after seeing its name
    DatasetService.Upgrade u = service.upgrade( "Sample_CSV.xmi", "sample_csv" );
    assertTrue( u.isCreated() );
    DatasetDefinition d = u.getDataset().getDefinition();
    assertEquals( "sample-csv", d.getId() );
    assertEquals( "admin", d.getOwner() );
    // server-managed fields survive (create() clears them for client requests)
    assertEquals( "Sample_CSV.xmi", d.getLegacy().getDomainId() );
    assertEquals( "CSV", d.getLegacy().getUpgradedFrom() );
    assertNotNull( d.getLegacy().getUpgradedAt() );
    assertEquals( 25, d.getLegacy().getColumnIds().size() );
    assertEquals( "sample_csv", d.getSource().getFile().getStagingTable() );
    assertEquals( "sample_csv", d.getSource().getFile().getKeptTable() );
    assertEquals( 25, d.getSource().getFile().getStagedColumns().size() );
    assertEquals( "Hibernate", d.getSource().getConnection() );

    Map<String, byte[]> zip = unzip( service.wizardOriginal( "sample-csv" ) );
    assertEquals( List.of( "Sample_CSV.mondrian.xml", "Sample_CSV.xmi" ), zip.keySet().stream().sorted().collect( Collectors.toList() ) );
    assertArrayEquals( file( "Sample_CSV" ).getBytes( StandardCharsets.UTF_8 ), zip.get( "Sample_CSV.xmi" ) );

    WizardSource listed = listed().get( "Sample_CSV.xmi" );
    assertEquals( WizardSource.Status.UPGRADED, listed.getStatus() );
    assertEquals( "sample-csv", listed.getDatasetId() );
    assertEquals( "sample-csv", service.wizardSource( "Sample_CSV.xmi" ).getDatasetId() );
  }

  /** CWBA-194: the original files hold the source's data or SQL, so only those who may change the dataset get them. */
  @Test
  public void theOriginalFilesAreForThoseWhoMayChangeTheDataset() {
    service.upgrade( "Sample_CSV.xmi", "sample_csv" );
    admin = false; // administrators see every dataset; this is about sharing
    assertTrue( service.wizardOriginal( "sample-csv" ).length > 0 );
    // Shared with joe to use, not to change: he sees the dataset, but not its original files.
    service.setSharing( "sample-csv", DatasetShare.restricted( List.of(
      new DatasetShare.Entry( "joe", DatasetShare.RecipientType.USER, DatasetShare.Access.READ ) ) ), service.getSharing( "sample-csv" ).tag() );
    user = "joe";
    assertEquals( "sample-csv", service.get( "sample-csv" ).getDefinition().getId() );
    expectForbidden();
    // Nor does anyone without the permission to manage datasets.
    user = "admin";
    manage = false;
    expectForbidden();
  }

  private void expectForbidden() {
    try {
      service.wizardOriginal( "sample-csv" );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
  }

  @Test
  public void upgradingAgainReturnsTheSameDataset() {
    String id = service.upgradeWizardSource( "Sample_Star_Schema.xmi" ).getDefinition().getId();
    DatasetService.Upgrade again = service.upgrade( "Sample_Star_Schema.xmi" );
    assertFalse( again.isCreated() );
    assertEquals( id, again.getDataset().getDefinition().getId() );
    assertEquals( 1, store.list().size() );
  }

  @Test
  public void anUpgradeThatFailedHalfwayFinishesWhenRetried() {
    wizard.failNextKeep( new IllegalStateException( "repository unavailable" ) );
    try {
      service.upgrade( "Sample_SQL_Query.xmi" );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.INTERNAL, e.getCode() );
      assertTrue( e.getMessage(), e.getMessage().contains( "upgrade the source again" ) );
    }
    assertEquals( 1, store.list().size() );
    assertFalse( wizard.original( "sample-sql-query" ).isPresent() );
    DatasetService.Upgrade retried = service.upgrade( "Sample_SQL_Query.xmi" );
    assertFalse( retried.isCreated() );
    assertTrue( wizard.original( "sample-sql-query" ).isPresent() );
    assertEquals( 1, store.list().size() );
  }

  @Test
  public void aSourceThatCantBeReadIsLeftAsItIs() throws Exception {
    Domain before = wizard.domain( "Broken.xmi" );
    String state = (String) WizardSourceConverter.wizardModel( before ).getProperty( "datasourceModel" );
    try {
      service.upgrade( "Broken.xmi" );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
      assertTrue( e.getMessage(), e.getMessage().contains( "left as it is" ) );
    }
    assertTrue( store.list().isEmpty() );
    assertEquals( state, WizardSourceConverter.wizardModel( wizard.domain( "Broken.xmi" ) ).getProperty( "datasourceModel" ) );
  }

  @Test
  public void unknownSourcesAndPermissions() {
    for ( String id : new String[] { "Nope.xmi", "SampleDataOlap.xmi" } ) {
      try {
        service.upgrade( id );
        fail( id );
      } catch ( DatasetApiException e ) {
        assertEquals( id, DatasetApiException.Code.NOT_FOUND, e.getCode() );
      }
    }
    try {
      service.wizardOriginal( "sample-csv" );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.NOT_FOUND, e.getCode() );
    }
    manage = false;
    try {
      service.wizardSources();
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
  }

  @Test
  public void deletingAnUpgradeThatWasNeverPublishedLeavesTheSourceAlone() {
    // stands in for what the wizard published
    publisher.domains.put( "Sample_Star_Schema.xmi", "<original/>" );
    publisher.catalogs.put( "star", "<Schema name=\"star\"/>" );
    StoredDataset s = service.upgradeWizardSource( "Sample_Star_Schema.xmi" );
    assertNull( s.getDefinition().getLegacy().getPublishedAt() );
    service.delete( s.getDefinition().getId(), s.getVersion() );
    assertEquals( "<original/>", publisher.domains.get( "Sample_Star_Schema.xmi" ) );
    assertEquals( "<Schema name=\"star\"/>", publisher.catalogs.get( "star" ) );
  }

  @Test
  public void aPublishedUpgradeOwnsTheSourcesIdsFromThen() {
    StoredDataset s = service.upgradeWizardSource( "Sample_Star_Schema.xmi" );
    String id = s.getDefinition().getId();
    service.publish( id, s.getVersion() );
    StoredDataset published = service.get( id );
    assertNotNull( published.getDefinition().getLegacy().getPublishedAt() );
    assertTrue( publisher.domains.containsKey( "Sample_Star_Schema.xmi" ) );
    assertTrue( publisher.catalogs.containsKey( "star" ) );
    service.delete( id, published.getVersion() );
    assertFalse( publisher.domains.containsKey( "Sample_Star_Schema.xmi" ) );
    assertFalse( publisher.catalogs.containsKey( "star" ) );
  }

  @Test
  public void upgradeKeepsTheCatalogTheServerHas() throws Exception {
    // as on a server: publishing the XMI wrote the real catalog name on an analysis model, the reporting model keeps a stale one
    String xmi = file( "Sample_Star_Schema" );
    Domain d = parse( xmi );
    LogicalModel reporting = WizardSourceConverter.wizardModel( d );
    reporting.setProperty( "MondrianCatalogRef", "stale" );
    LogicalModel olap = new LogicalModel();
    olap.setId( reporting.getId() + "_OLAP" );
    olap.setProperty( "MondrianCatalogRef", "Star Copy" );
    olap.setProperty( "olap_cubes", reporting.getProperty( "olap_cubes" ) );
    olap.setProperty( "olap_dimensions", reporting.getProperty( "olap_dimensions" ) );
    d.addLogicalModel( olap );
    wizard.add( "Star_Copy.xmi", d, xmi );
    wizard.addSchema( "star", "<Schema name=\"star\"/>" );
    // only the name the source goes by has a catalog: it is the one kept
    assertEquals( "star", service.wizardSource( "Star_Copy.xmi" ).getConversion().getDefinition().getLegacy().getCatalogName() );
    wizard.addSchema( "Star Copy", "<Schema name=\"Star Copy\"/>" );
    DatasetDefinition up = service.upgradeWizardSource( "Star_Copy.xmi" ).getDefinition();
    assertEquals( "Star Copy", up.getLegacy().getCatalogName() );
    assertTrue( unzip( service.wizardOriginal( up.getId() ) ).containsKey( "Star_Copy.mondrian.xml" ) );
    // the catalog is replaced in place, and its cube keeps the name Analyzer reports use
    assertEquals( "star", up.getLegacy().getCubeName() );
    service.publish( up.getId(), service.get( up.getId() ).getVersion() );
    String schema = publisher.catalogs.get( "Star Copy" );
    assertTrue( schema, schema.contains( "<Cube name=\"star\"" ) );
    // the source's measures named no format (Mondrian's default); they don't take the fields' report format ("#")
    assertTrue( schema, schema.contains( "<Measure name=\"TOTALPRICE\" column=\"TOTALPRICE\" aggregator=\"sum\"/>" ) );
    assertFalse( publisher.catalogs.containsKey( "star" ) );
  }

  static Map<String, byte[]> unzip( byte[] zip ) throws Exception {
    Map<String, byte[]> out = new java.util.HashMap<>();
    try ( ZipInputStream in = new ZipInputStream( new ByteArrayInputStream( zip ) ) ) {
      for ( ZipEntry e; ( e = in.getNextEntry() ) != null; ) {
        out.put( e.getName(), in.readAllBytes() );
      }
    }
    return out;
  }

  /** Review of the internal-database guard: a wizard CSV's table name isn't trusted when its file can't be loaded again. */
  @Test
  public void aWizardTableIsKeptOnlyByAnAdministratorWhoNamedIt() {
    admin = false;
    try {
      service.upgrade( "Sample_CSV.xmi", "sample_csv" );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
      assertFalse( "the table's name is for administrators", e.getMessage().contains( "sample_csv" ) );
    }
    assertTrue( "nothing left behind", store.load( "sample-csv" ).isEmpty() );
    admin = true;
    try {
      service.upgrade( "Sample_CSV.xmi" );
      fail();
    } catch ( DatasetApiException e ) {
      assertTrue( e.getMessage(), e.getMessage().contains( "\"sample_csv\"" ) );
    }
    assertTrue( store.load( "sample-csv" ).isEmpty() );
    assertEquals( "sample_csv", service.upgrade( "Sample_CSV.xmi", "sample_csv" ).getDataset().getDefinition().getSource().getFile().getKeptTable() );
  }

  @Test
  public void thePlatformsOwnTablesAreNeverKept() {
    for ( String t : List.of( "DATASOURCE", "PUBLIC.DATASOURCE", "QRTZ_JOB_DETAILS", "pentaho_users", "AUDIT_LOG", "INFORMATION_SCHEMA.TABLES",
      "ds_other_dataset_1a2b3c4d" ) ) {
      assertTrue( t, DatasetService.platformTable( "sample-csv", t ) );
    }
    assertFalse( DatasetService.platformTable( "sample-csv", "sample_csv" ) );
    assertFalse( DatasetService.platformTable( "sample-csv", "ds_sample_csv_1a2b3c4d" ) );
  }

  /** An older upgrade: the wizard's table recorded, keptTable never set (as on servers upgraded before the check). */
  private StoredDataset olderUpgrade( String table ) {
    StoredDataset s = service.upgrade( "Sample_CSV.xmi", "sample_csv" ).getDataset();
    DatasetDefinition old = new org.pentaho.platform.dataaccess.dataset.DatasetJson().read( new org.pentaho.platform.dataaccess.dataset.DatasetJson()
      .write( s.getDefinition() ) );
    old.getSource().getFile().setKeptTable( null );
    old.getSource().getFile().setStagingTable( table );
    return store.update( old, s.getVersion() );
  }

  private String publishRefusal( StoredDataset s ) {
    try {
      service.publish( "sample-csv", s.getVersion() );
      return null;
    } catch ( DatasetApiException e ) {
      return e.getMessage();
    }
  }

  @Test
  public void anOlderWizardUpgradeStopsWithAWayOutUntilAnAdministratorKeepsItsTable() {
    StoredDataset s = olderUpgrade( "sample_csv" );
    admin = false;
    String why = publishRefusal( s );
    assertTrue( why, why != null && why.contains( "Data Source Wizard" ) && why.contains( "Load the file again" ) && !why.contains( "sample_csv" ) );
    try {
      service.keepWizardTable( "sample-csv", "sample_csv" );
      fail( "only administrators keep a table" );
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
    admin = true;
    assertTrue( publishRefusal( s ).contains( "\"sample_csv\"" ) );
    try {
      service.keepWizardTable( "sample-csv", "orders" );
      fail( "only the table its record names" );
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
    }
    StoredDataset kept = service.keepWizardTable( "sample-csv", "sample_csv" );
    assertEquals( "sample_csv", kept.getDefinition().getSource().getFile().getKeptTable() );
    String after = publishRefusal( kept );
    assertTrue( after, after == null || !after.contains( "Data Source Wizard" ) );
  }

  @Test
  public void anOlderRecordNamingAPlatformTableIsNeverKept() {
    StoredDataset s = olderUpgrade( "DATASOURCE" );
    assertTrue( publishRefusal( s ).contains( "Data Source Wizard" ) );
    try {
      service.keepWizardTable( "sample-csv", "DATASOURCE" );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
    assertNull( service.get( "sample-csv" ).getDefinition().getSource().getFile().getKeptTable() );
  }
}
