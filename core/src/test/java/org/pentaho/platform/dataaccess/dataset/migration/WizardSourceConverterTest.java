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

package org.pentaho.platform.dataaccess.dataset.migration;

import org.junit.Test;
import org.pentaho.metadata.model.Category;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.concept.types.LocalizedString;
import org.pentaho.metadata.util.MondrianModelExporter;
import org.pentaho.metadata.util.XmiParser;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetValidator;
import org.pentaho.platform.dataaccess.dataset.migration.WizardSourceConverter.Conversion;
import org.pentaho.platform.dataaccess.dataset.migration.WizardSourceConverter.Kind;

import java.io.FileInputStream;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-64: Data Source Wizard sources as dataset definitions. The corpus is the wizard's own published
 * domains in src/test/resources: a CSV upload, a SQL query, joined tables (a chain) and a star schema.
 */
public class WizardSourceConverterTest {

  static final String[] CORPUS = { "Sample_CSV", "Sample_SQL_Query", "Sample_DB_Table_Joins", "Sample_Star_Schema" };

  static Domain sample( String name ) throws Exception {
    try ( FileInputStream in = new FileInputStream( "src/test/resources/" + name + ".xmi" ) ) {
      return new XmiParser().parseXmi( in );
    }
  }

  static Conversion convert( String name ) throws Exception {
    return convert( name, sample( name ) );
  }

  static Conversion convert( String name, Domain d ) {
    return new WizardSourceConverter().convert( name + ".xmi", d );
  }

  /** The wizard's Mondrian schema, exported from its analysis model as the wizard did. */
  static String originalMondrian( Domain d ) throws Exception {
    LogicalModel olap = WizardSourceConverter.analysisModel( d, WizardSourceConverter.wizardModel( d ) );
    if ( olap == null || olap.getProperty( "MondrianCatalogRef" ) == null ) {
      return null;
    }
    return new MondrianModelExporter( olap, "en_US" ).createMondrianModelXML();
  }

  static RepublishCheck.Result republish( Domain original, DatasetDefinition d ) throws Exception {
    return RepublishCheck.check( original, originalMondrian( original ), copy( d ) );
  }

  static DatasetDefinition copy( DatasetDefinition d ) {
    DatasetJson json = new DatasetJson();
    return json.read( json.write( d ) );
  }

  static Column column( DatasetDefinition d, String name ) {
    return d.getColumns().stream().filter( c -> c.getName().equals( name ) ).findFirst()
      .orElseThrow( () -> new AssertionError( "no column " + name ) );
  }

  @Test
  public void csvSourceKeepsTheFileHowItWasReadAndTheIdsReportsUse() throws Exception {
    Conversion c = convert( "Sample_CSV" );
    assertEquals( Kind.CSV, c.getKind() );
    DatasetDefinition d = c.getDefinition();
    assertEquals( "Sample CSV", d.getName() );
    assertEquals( SourceType.FILE, d.getSource().getType() );
    assertEquals( "Hibernate", d.getSource().getConnection() ); // where the wizard staged it
    DatasetDefinition.FileSource f = d.getSource().getFile();
    assertEquals( "sales_data_sample.csv", f.getOriginalName() );
    assertEquals( "sample_csv", f.getStagingTable() );
    assertEquals( "ISO-8859-1", f.getEncoding() );
    assertEquals( ",", f.getDelimiter() );
    assertTrue( f.isHeaderRow() );
    assertNotNull( f.getPath() );
    assertEquals( 25, f.getStagedColumns().size() );
    assertEquals( 25, d.getColumns().size() );
    assertEquals( ColumnType.INTEGER, column( d, "ORDERNUMBER" ).getType() );
    assertEquals( ColumnType.DECIMAL, column( d, "PRICEEACH" ).getType() );
    assertEquals( ColumnType.TIMESTAMP, column( d, "ORDERDATE" ).getType() );
    assertEquals( "MONTH ID", column( d, "MONTH_ID" ).getLabel() );
    DatasetDefinition.LegacyIds l = d.getLegacy();
    assertEquals( "Sample_CSV.xmi", l.getDomainId() );
    assertEquals( "MODEL_1", l.getModelId() );
    assertEquals( "Sample CSV", l.getCatalogName() );
    assertEquals( "CSV", l.getUpgradedFrom() );
    assertEquals( 1, l.getCategoryIds().size() );
    assertEquals( "Sample csv", l.getCategoryIds().get( 0 ).getId() );
    assertEquals( 25, l.getColumnIds().size() );
    assertEquals( 25, d.getModel().getDimensions().size() );
    assertEquals( 9, d.getModel().getMeasures().size() );
    assertTrue( c.getNotes().isEmpty() );
  }

  @Test
  public void sqlSourceKeepsItsConnectionAndQuery() throws Exception {
    Conversion c = convert( "Sample_SQL_Query" );
    DatasetDefinition d = c.getDefinition();
    assertEquals( Kind.SQL, c.getKind() );
    assertEquals( SourceType.SQL, d.getSource().getType() );
    assertEquals( "SampleData", d.getSource().getConnection() );
    assertEquals( "select * from products", d.getSource().getSql() );
    assertEquals( 9, d.getColumns().size() );
    assertEquals( "bc_PRODUCTCODE", d.getLegacy().getColumnIds().get( 0 ).getId() );
    assertEquals( List.of( "BUYPRICE", "MSRP", "QUANTITYINSTOCK" ),
      d.getModel().getMeasures().stream().map( DatasetDefinition.Measure::getName ).collect( java.util.stream.Collectors.toList() ) );
  }

  @Test
  public void joinedTablesKeepTheirTablesJoinsAndCategories() throws Exception {
    DatasetDefinition chain = convert( "Sample_DB_Table_Joins" ).getDefinition();
    assertEquals( SourceType.TABLES, chain.getSource().getType() );
    assertEquals( List.of( "ORDERS", "ORDERDETAILS", "CUSTOMER_W_TER", "PRODUCTS" ), chain.getSource().getTables() );
    assertEquals( 3, chain.getRelationships().size() );
    assertEquals( "CUSTOMER W TER", chain.getLegacy().getCategoryIds().get( 2 ).getId() );
    // a column two tables share is named after its table; its label stays the wizard's
    assertEquals( "ORDERS", column( chain, "ORDERS.ORDERNUMBER" ).getTable() );
    assertEquals( "ORDERNUMBER", column( chain, "ORDERS.ORDERNUMBER" ).getSourceName() );

    Conversion star = convert( "Sample_Star_Schema" );
    DatasetDefinition d = star.getDefinition();
    assertEquals( "star", d.getName() );
    // the reporting joins only, not the analysis model's copies over the same tables
    assertEquals( 4, d.getRelationships().size() );
    d.getRelationships().forEach( r -> assertEquals( "ORDERFACT", r.getFromTable() ) );
    assertEquals( 5, d.getModel().getDimensions().size() );
    assertEquals( 14, d.getModel().getMeasures().size() );
  }

  @Test
  public void definitionsAreValid() throws Exception {
    for ( String name : CORPUS ) {
      DatasetDefinition d = copy( convert( name ).getDefinition() );
      d.setId( "x" );
      assertEquals( name, List.of(), new DatasetValidator().validate( d ) );
    }
  }

  /** The acceptance criterion: publishing the upgraded dataset keeps every name saved reports use. */
  @Test
  public void republishingKeepsWhatSavedReportsName() throws Exception {
    for ( String name : new String[] { "Sample_CSV", "Sample_SQL_Query", "Sample_Star_Schema" } ) {
      Domain original = sample( name );
      RepublishCheck.Result r = republish( original, convert( name, original ).getDefinition() );
      assertNull( name, r.getUnpublishable() );
      assertEquals( name, List.of(), r.getDifferences() );
    }
    // a chain of joins isn't a star: the dataset is kept, but can't be published until the joins are changed
    Domain chain = sample( "Sample_DB_Table_Joins" );
    RepublishCheck.Result r = republish( chain, convert( "Sample_DB_Table_Joins", chain ).getDefinition() );
    assertNotNull( r.getUnpublishable() );
    assertTrue( r.getUnpublishable(), r.getUnpublishable().contains( "star" ) );
  }

  /** Control: without the wizard's ids the generator names fields its own way, and the check sees it. */
  @Test
  public void withoutTheWizardsIdsSavedReportsWouldBreak() throws Exception {
    Domain original = sample( "Sample_SQL_Query" );
    DatasetDefinition d = copy( convert( "Sample_SQL_Query", original ).getDefinition() );
    d.getLegacy().getColumnIds().clear();
    d.getLegacy().getCategoryIds().clear();
    List<String> diffs = republish( original, d ).getDifferences();
    assertFalse( diffs.isEmpty() );
    assertTrue( diffs.toString(), diffs.stream().anyMatch( x -> x.contains( "Sample_SQL_Query" ) ) );
  }

  /** Changes made in the modeler after the wizard: names, formats, hidden fields. */
  @Test
  public void modelerCustomizationsAreCaptured() throws Exception {
    Domain original = sample( "Sample_SQL_Query" );
    LogicalModel reporting = WizardSourceConverter.wizardModel( original );
    Category cat = reporting.getCategories().get( 0 );
    LogicalColumn msrp = cat.getLogicalColumns().stream().filter( lc -> lc.getId().equals( "bc_MSRP" ) ).findFirst().get();
    msrp.setName( new LocalizedString( "en_US", "List price" ) );
    msrp.setProperty( "mask", "$#,##0.00" );
    LogicalColumn vendor = cat.getLogicalColumns().stream().filter( lc -> lc.getId().equals( "bc_PRODUCTVENDOR" ) ).findFirst().get();
    cat.getLogicalColumns().remove( vendor );

    Conversion c = convert( "Sample_SQL_Query", original );
    DatasetDefinition d = c.getDefinition();
    assertEquals( "List price", column( d, "MSRP" ).getLabel() );
    assertEquals( "$#,##0.00", column( d, "MSRP" ).getFormat() );
    // taken out of the reporting model, but a dimension's level: kept, and said so
    assertFalse( column( d, "PRODUCTVENDOR" ).isHidden() );
    assertTrue( c.getNotes().toString(), c.getNotes().stream().anyMatch( n -> n.startsWith( "Field \"PRODUCTVENDOR\"" ) ) );
    // the analysis model's level still says MSRP: publishing names it after the field, and both places say so
    assertTrue( c.getNotes().toString(), c.getNotes().stream().anyMatch( n -> n.startsWith( "Level \"MSRP\"" ) ) );
    List<String> diffs = republish( original, d ).getDifferences();
    assertTrue( diffs.toString(), diffs.stream().anyMatch( x -> x.startsWith( "Level \"MSRP > MSRP\"" ) ) );
    // every field the wizard's category offered is still there
    assertTrue( diffs.toString(), diffs.stream().noneMatch( x -> x.startsWith( "Field" ) ) );
    assertEquals( diffs.toString(), 1, diffs.size() );
  }

  /** A field taken out of the reporting model that the analysis model doesn't use either is hidden. */
  @Test
  public void fieldsNothingOffersAreHidden() throws Exception {
    Domain original = sample( "Sample_DB_Table_Joins" ); // no analysis model
    Category orders = WizardSourceConverter.wizardModel( original ).getCategories().get( 0 );
    orders.getLogicalColumns().removeIf( lc -> lc.getId().equals( "LC_ORDERS_COMMENTS" ) );
    DatasetDefinition d = convert( "Sample_DB_Table_Joins", original ).getDefinition();
    assertTrue( column( d, "COMMENTS" ).isHidden() );
    assertFalse( column( d, "ORDERDATE" ).isHidden() );
  }

  @Test
  public void stateThatCantBeReadIsReportedNotThrown() throws Exception {
    String[] states = {
      "",
      "not xml",
      // a class outside the wizard's allow-list: XStream refuses it
      "<org.pentaho.platform.dataaccess.datasource.wizard.models.DatasourceDTO><csvModelInfo class=\"java.lang.ProcessBuilder\">"
        + "<command><string>touch</string></command></csvModelInfo></org.pentaho.platform.dataaccess.datasource.wizard.models.DatasourceDTO>"
    };
    for ( String state : states ) {
      Domain d = sample( "Sample_SQL_Query" );
      WizardSourceConverter.wizardModel( d ).setProperty( "datasourceModel", state );
      Conversion c = convert( "Sample_SQL_Query", d );
      assertFalse( state, c.isReadable() );
      assertNotNull( state, c.getUnreadable() );
      assertEquals( Kind.SQL, c.getKind() );
    }
  }

  @Test
  public void onlyWizardSourcesAreConverted() throws Exception {
    Domain other = sample( "SampleDataOlap" );
    assertNull( WizardSourceConverter.kind( other ) );
    try {
      new WizardSourceConverter().convert( "SampleDataOlap.xmi", other );
      fail();
    } catch ( IllegalArgumentException expected ) {
      // not a wizard source
    }
  }

  /** A source published from its XMI gets an analysis model whose catalog reference wins over a stale one on the reporting model. */
  @Test
  public void catalogNamesPutTheAnalysisModelsReferenceFirst() throws Exception {
    Domain d = sample( "Sample_Star_Schema" );
    LogicalModel reporting = WizardSourceConverter.wizardModel( d );
    assertEquals( List.of( "star" ), WizardSourceConverter.catalogNames( d, reporting, "star" ) );
    assertEquals( "star", new WizardSourceConverter().convert( "Sample_Star_Schema.xmi", d ).getDefinition().getLegacy().getCubeName() );
    LogicalModel olap = new LogicalModel();
    olap.setId( reporting.getId() + "_OLAP" );
    olap.setProperty( WizardSourceConverter.PROP_CATALOG, "Sample_Star_Schema" );
    d.addLogicalModel( olap );
    assertEquals( List.of( "Sample_Star_Schema", "star", "Star sales" ), WizardSourceConverter.catalogNames( d, reporting, "Star sales" ) );
    assertEquals( "Sample_Star_Schema", new WizardSourceConverter().convert( "Sample_Star_Schema.xmi", d ).getDefinition().getLegacy()
      .getCatalogName() );
  }

  /**
   * As a server stores a source after the Data Source Wizard's import: its analysis model copied again, so the cube's
   * measures and levels point at no column. The published catalog (what Analyzer reports open) still says what they
   * read, and the upgrade takes it from there.
   */
  @Test
  public void aSourceStoredByTheImportTakesItsCubeFromThePublishedCatalog() throws Exception {
    Domain d = sample( "Sample_CSV_published" );
    String catalog = java.nio.file.Files.readString( java.nio.file.Path.of( "src/test/resources/Sample_CSV_published.mondrian.xml" ) );

    Conversion domainOnly = convert( "Sample_CSV", d );
    assertTrue( domainOnly.getNotes().toString(), domainOnly.getNotes().stream().anyMatch( n -> n.contains( "isn't carried over" ) ) );

    Conversion c = new WizardSourceConverter().convert( "Sample_CSV.xmi", d, catalog );
    assertTrue( c.isReadable() );
    assertTrue( c.getNotes().toString(), c.getNotes().stream().noneMatch( n -> n.contains( "isn't carried over" ) ) );
    DatasetDefinition.Model model = c.getDefinition().getModel();
    assertEquals( 9, model.getMeasures().size() );
    DatasetDefinition.Measure sales = model.getMeasures().stream().filter( m -> m.getName().equals( "LC_SAMPLE_CSV_SAMPLE_CSV_OLAP_SALES" ) )
      .findFirst().orElseThrow();
    assertEquals( "SALES", sales.getColumn() );
    assertEquals( DatasetDefinition.Aggregation.SUM, sales.getAggregation() );
    assertTrue( model.getDimensions().stream().anyMatch( x -> x.getName().equals( "COUNTRY" ) && x.getLevels().equals( List.of( "COUNTRY" ) ) ) );
    assertEquals( "Sample CSV", c.getDefinition().getLegacy().getCubeName() );
    // Published again, Analyzer finds the same cube, dimensions, levels and measures.
    RepublishCheck.Result check = RepublishCheck.check( d, catalog, copy( c.getDefinition() ) );
    assertNull( check.getUnpublishable() );
    assertEquals( List.of(), check.getDifferences() );
  }

  @Test
  public void aPublishedCubeReadsMeasuresAndLevelsByName() {
    PublishedCube p = PublishedCube.parse( "<Schema name=\"S\"><Dimension name=\"Shared\"><Hierarchy hasAll=\"true\"><Table name=\"customers\"/>"
      + "<Level name=\"Country\" column=\"COUNTRY\"/></Hierarchy></Dimension>"
      + "<Cube name=\"Sales\"><Table name=\"orders\"/><DimensionUsage name=\"Customer\" source=\"Shared\" foreignKey=\"CUSTNO\"/>"
      + "<Dimension name=\"Status\"><Hierarchy hasAll=\"true\"><Level name=\"Status\" column=\"STATUS\"/></Hierarchy></Dimension>"
      + "<Measure name=\"Units\" column=\"QTY\" aggregator=\"distinct-count\" formatString=\"#,##0\"/></Cube></Schema>" );
    assertEquals( "Sales", p.cubeName );
    assertEquals( "customers", p.levels.get( "Customer" ).get( "Country" ).table );
    assertEquals( "orders", p.levels.get( "Status" ).get( "Status" ).table );
    assertEquals( DatasetDefinition.Aggregation.COUNT_DISTINCT, p.measures.get( "Units" ).aggregation );
    assertEquals( "#,##0", p.measures.get( "Units" ).format );
    assertNull( PublishedCube.parse( "<!DOCTYPE x [<!ENTITY e \"y\">]><Schema/>" ) );
  }
}
