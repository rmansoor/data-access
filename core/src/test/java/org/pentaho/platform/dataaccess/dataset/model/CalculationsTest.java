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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.metadata.model.Category;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.DatasetValidator;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * CWBA-74: calculated columns and measures reach both tools: Analyzer (Mondrian, queried here with MDX over HSQLDB) and
 * reports (the metadata layer; see DatasetPreviewTest for its SQL).
 */
public class CalculationsTest {

  private static final String GOLDEN = "/org/pentaho/platform/dataaccess/dataset/model/golden/";
  private Connection db;
  private String url;

  @Before
  public void setUp() throws Exception {
    url = "jdbc:hsqldb:mem:calc" + UUID.randomUUID();
    db = DriverManager.getConnection( url, "SA", "" );
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE TABLE ORDERFACT (CUSTOMERNUMBER INTEGER, PRODUCTCODE VARCHAR(10), QUANTITYORDERED INTEGER, "
        + "TOTALPRICE DECIMAL(10,2), STATUS VARCHAR(20))" );
      st.execute( "CREATE TABLE CUSTOMER_W_TER (CUSTOMERNUMBER INTEGER, CUSTOMERNAME VARCHAR(40), COUNTRY VARCHAR(20))" );
      st.execute( "CREATE TABLE PRODUCTS (PRODUCTCODE VARCHAR(10), PRODUCTLINE VARCHAR(20))" );
      st.execute( "INSERT INTO CUSTOMER_W_TER VALUES (1, 'Atelier', 'France'), (2, 'Signal', 'USA')" );
      st.execute( "INSERT INTO PRODUCTS VALUES ('C1', 'Classic Cars'), ('P1', 'Planes')" );
      st.execute( "INSERT INTO ORDERFACT VALUES (1, 'C1', 50, 5000.00, 'Shipped'), (1, 'P1', 10, 300.00, 'Shipped'), "
        + "(2, 'C1', 45, 4050.00, 'On Hold'), (2, 'P1', 5, 100.00, 'Shipped')" );
    }
  }

  @After
  public void tearDown() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "SHUTDOWN" );
    }
  }

  private static DatasetModelGenerator.Generated generate( DatasetDefinition d ) {
    return new DatasetModelGenerator().generate( d, PhysicalSource.of( d, "SampleData",
      DatasetModelGeneratorTest.dataSource( "SampleData" ) ), PublishedIds.of( d ) );
  }

  @Test
  public void theSchemaWorksCalculationsOutAsAnalyzerQueriesThem() throws Exception {
    DatasetDefinition d = DatasetModelGeneratorTest.calculations();
    String schema = generate( d ).getMondrianSchema();
    golden( "calculations-orders.mondrian.xml", schema );

    // The tables are in HSQLDB's PUBLIC schema, as the definition names them.
    mondrian.olap.Connection olap = mondrian.olap.DriverManager.getConnection( "Provider=mondrian;Jdbc=" + url
      + ";JdbcUser=SA;JdbcPassword=;JdbcDrivers=org.hsqldb.jdbc.JDBCDriver;CatalogContent=" + escape( schema ), null );
    try {
      // A calculated measure: sales over quantity, by customer.
      mondrian.olap.Result r = olap.execute( olap.parseQuery( "SELECT {[Measures].[Average price], [Measures].[Line value]} ON COLUMNS, "
        + "{[Customer].[customer].Members} ON ROWS FROM [Orders star]" ) );
      List<String> rows = new ArrayList<>();
      for ( int i = 0; i < r.getAxes()[ 1 ].getPositions().size(); i++ ) {
        rows.add( r.getAxes()[ 1 ].getPositions().get( i ).get( 0 ).getName() + " " + r.getCell( new int[] { 0, i } ).getFormattedValue()
          + " " + r.getCell( new int[] { 1, i } ).getFormattedValue() );
      }
      // Atelier: 5,300 / 60; line value is quantity times price on each row (50 * 5000 + 10 * 300).
      assertEquals( List.of( "Atelier 88.33 253,000.00", "Signal 83.00 182,750.00" ), rows );

      // A calculated column as a level: each order line Large (more than 40) or Small.
      mondrian.olap.Result bySize = olap.execute( olap.parseQuery( "SELECT {[Measures].[Quantity]} ON COLUMNS, "
        + "{[Order size].[Order size].Members} ON ROWS FROM [Orders star]" ) );
      List<String> sizes = new ArrayList<>();
      for ( int i = 0; i < bySize.getAxes()[ 1 ].getPositions().size(); i++ ) {
        sizes.add( bySize.getAxes()[ 1 ].getPositions().get( i ).get( 0 ).getName().trim() + " "
          + ( (Number) bySize.getCell( new int[] { 0, i } ).getValue() ).intValue() );
      }
      assertEquals( List.of( "Large 95", "Small 15" ), sizes );
    } finally {
      olap.close();
    }
  }

  @Test
  public void reportsGetTheCalculatedMeasureAsAFormulaFieldWithItsFormat() {
    DatasetDefinition d = DatasetModelGeneratorTest.calculations();
    DatasetModelGenerator.Generated g = generate( d );
    LogicalModel reporting = g.getDomain().findLogicalModel( g.getIds().getModelId() );
    LogicalColumn calc = null;
    List<String> offered = new ArrayList<>();
    for ( Category c : reporting.getCategories() ) {
      for ( LogicalColumn lc : c.getLogicalColumns() ) {
        offered.add( lc.getId() );
        if ( Calculations.measureColumnId( "Average price" ).equals( lc.getId() ) ) {
          calc = lc;
        }
      }
    }
    assertNotNull( offered.toString(), calc );
    assertEquals( "Average price", calc.getName( "en_US" ) );
    assertEquals( "#,##0.00", calc.getProperty( "mask" ) );
    assertEquals( "Sales per unit", calc.getDescription( "en_US" ) );
    assertEquals( "unit price", calc.getProperty( "synonyms" ) );
    String formula = (String) calc.getProperty( "target_column" );
    assertTrue( formula, formula.matches( "CASE\\(\\[BT_ORDERFACT_ORDERFACT\\.LC_MEASURE_QUANTITY\\] = 0; NULL\\(\\); "
      + "\\(\\[BT_ORDERFACT_ORDERFACT\\.LC_MEASURE_SALES\\] \\* 1\\.0000000000\\) / \\[BT_ORDERFACT_ORDERFACT\\.LC_MEASURE_QUANTITY\\]\\)" ) );
    // The fields it reads total the measures as the model does, and aren't offered to report authors.
    assertTrue( offered.toString(), offered.stream().noneMatch( id -> id.startsWith( "LC_MEASURE_" ) ) );
    // The calculated column is offered, with its description and other names.
    LogicalColumn value = reporting.getCategories().stream().flatMap( c -> c.getLogicalColumns().stream() )
      .filter( lc -> "Line value".equals( lc.getName( "en_US" ) ) ).findFirst().orElse( null );
    assertNotNull( value );
    assertEquals( "Quantity times price", value.getDescription( "en_US" ) );
    assertEquals( "extended price, line total", value.getProperty( "synonyms" ) );
  }

  @Test
  public void anExpressionThatCantBeReadIsFlaggedAtItsField() {
    DatasetDefinition d = DatasetModelGeneratorTest.calculations();
    d.getColumns().stream().filter( c -> "lineValue".equals( c.getName() ) ).findFirst().get().setExpression( "[quantity] * [prise]" );
    d.getModel().getMeasures().get( d.getModel().getMeasures().size() - 1 ).setExpression( "[Sales] / " );
    List<String> problems = new DatasetValidator().validate( d ).stream().map( DatasetProblem::toString ).collect( Collectors.toList() );
    assertTrue( problems.toString(), problems.contains( "columns[6].expression: at 14: [prise] is not a column of this dataset" ) );
    assertTrue( problems.toString(), problems.contains( "model.measures[3].expression: at 11: ends too soon: a value is missing" ) );
  }

  @Test
  public void calculationsReadTheirOwnKindAndOneTable() {
    DatasetDefinition d = DatasetModelGeneratorTest.calculations();
    DatasetDefinition.Column across = new DatasetDefinition.Column();
    across.setName( "label" );
    across.setExpression( "IF([quantity] > 1, [customer], [status])" );
    across.setType( DatasetDefinition.ColumnType.STRING );
    DatasetDefinition.Column ofCalc = new DatasetDefinition.Column();
    ofCalc.setName( "twice" );
    ofCalc.setExpression( "[lineValue] * 2" );
    ofCalc.setType( DatasetDefinition.ColumnType.DECIMAL );
    ofCalc.setSourceName( "TWICE" );
    d.getColumns().addAll( List.of( across, ofCalc ) );
    DatasetDefinition.Measure m = new DatasetDefinition.Measure();
    m.setName( "Ratio" );
    m.setExpression( "[Average price] / [quantity]" );
    m.setAggregation( DatasetDefinition.Aggregation.SUM );
    d.getModel().getMeasures().add( m );
    List<String> problems = new DatasetValidator().validate( d ).stream().map( DatasetProblem::toString ).collect( Collectors.toList() );
    assertTrue( problems.toString(), problems.contains( "columns[8].expression: reads columns of several tables (PUBLIC.ORDERFACT, "
      + "PUBLIC.CUSTOMER_W_TER); a calculated column is worked out on each row of one table" ) );
    assertTrue( problems.toString(), problems.contains( "columns[9].sourceName: is not used by a calculated column; remove it" ) );
    assertTrue( problems.toString(), problems.contains( "columns[9].expression: at 1: [lineValue] is a calculated column; a calculation "
      + "reads the source's columns" ) );
    assertTrue( problems.toString(), problems.contains( "model.measures[4].aggregation: is not used by a calculated measure: it is "
      + "worked out from the other measures' totals" ) );
    assertTrue( problems.toString(), problems.contains( "model.measures[4].expression: at 1: [Average price] is a calculated measure; "
      + "a calculation reads the other measures" ) );
  }

  @Test
  public void withoutCalculationsTheSchemaIsAsBefore() {
    DatasetDefinition d = DatasetModelGeneratorTest.star();
    String schema = generate( d ).getMondrianSchema();
    assertNull( schema, schema.contains( "CalculatedMember" ) ? schema : null );
  }

  private static String escape( String schema ) {
    // In a connect string, a value with ';' or '=' is quoted, its quotes doubled.
    return "'" + schema.replace( "'", "''" ) + "'";
  }

  private static void golden( String name, String actual ) throws Exception {
    String update = System.getProperty( "datasets.golden.update" );
    if ( update != null ) {
      java.nio.file.Path p = java.nio.file.Path.of( update + GOLDEN + name );
      java.nio.file.Files.createDirectories( p.getParent() );
      java.nio.file.Files.writeString( p, actual );
      return;
    }
    try ( InputStream in = CalculationsTest.class.getResourceAsStream( GOLDEN + name ) ) {
      assertNotNull( "golden file " + name + " (generate it with -Ddatasets.golden.update)", in );
      assertEquals( name, new String( in.readAllBytes(), StandardCharsets.UTF_8 ), actual );
    }
  }
}
