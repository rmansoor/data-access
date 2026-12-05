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
package org.pentaho.platform.dataaccess.dataset.lineage;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** CWBA-80: what report files read, from the Steel Wheels samples and Studio's JSON. */
public class ReportScannerTest {

  private static byte[] sample( String name ) throws Exception {
    try ( InputStream in = ReportScannerTest.class.getResourceAsStream( name ) ) {
      return in.readAllBytes();
    }
  }

  private static String describe( List<ReportReference> refs ) {
    return refs.stream().map( r -> r.getKind() + " " + r.getName() + ( r.getModel() == null ? "" : "/" + r.getModel() ) + " " + r.getFields() )
      .collect( Collectors.joining( "; " ) );
  }

  @Test
  public void anInteractiveReportReadsItsDomainModelAndColumns() throws Exception {
    ReportScanner.Found f = ReportScanner.scan( "/public/Product Line Sales.prpti", sample( "product-line-sales.prpti" ) );
    assertEquals( 1, f.references.size() );
    ReportReference r = f.references.get( 0 );
    assertEquals( ReportReference.Kind.DOMAIN, r.getKind() );
    assertEquals( "steel-wheels/metadata.xmi", r.getName() );
    assertEquals( "BV_ORDERS", r.getModel() );
    assertTrue( r.getFields().toString(), r.getFields().containsAll( Set.of( "BC_PRODUCTS_PRODUCTLINE", "BC_CUSTOMER_W_TER_TERRITORY",
      "BC_ORDERS_ORDERNUMBER", "BC_ORDERDETAILS_TOTAL" ) ) );
    assertTrue( r.reads( ReportReference.Kind.DOMAIN, "steel-wheels/metadata" ) );
  }

  @Test
  public void reportsReadCatalogsAnalyzerItsCubeAndMembers() throws Exception {
    assertEquals( "CATALOG SteelWheels []", describe( ReportScanner.scan( "/a/Top Customers.prpt", sample( "top-customers.prpt" ) ).references ) );
    // SQL only: no dataset.
    assertEquals( "", describe( ReportScanner.scan( "/a/Income.prpt", sample( "income-statement.prpt" ) ).references ) );
    assertEquals( "CATALOG SteelWheels/SteelWheelsSales [[Measures].[Sales], [Product].[Product], [Time].[Years]]",
      describe( ReportScanner.scan( "/a/x.xanalyzer", sample( "product-sales-by-year.xanalyzer" ) ).references ) );
    assertEquals( "CATALOG SteelWheels []", describe( ReportScanner.scan( "/a/x.cda", sample( "ctools-dashboard.cda" ) ).references ) );
  }

  @Test
  public void studioFilesAndDashboardsNameWhatTheyShow() {
    String board = "{\"widgets\":[{\"source\":{\"type\":\"olap\",\"catalog\":\"Orders\",\"cube\":\"Orders\"}},"
      + "{\"source\":{\"type\":\"meta\",\"domain\":\"orders.xmi\",\"model\":\"MODEL_1\"}},{\"report\":\"/public/Sales/by country.xview\"}]}";
    ReportScanner.Found f = ReportScanner.scan( "/public/board.xboard", board.getBytes( StandardCharsets.UTF_8 ) );
    assertEquals( "CATALOG Orders/Orders []; DOMAIN orders.xmi/MODEL_1 []", describe( f.references ) );
    assertEquals( Set.of( "/public/Sales/by country.xview" ), f.uses );

    String dash = "<dashboard><widget><path>/public/Steel Wheels/Sales.xanalyzer</path></widget>"
      + "<mql>&lt;mql&gt;&lt;domain_id&gt;orders.xmi&lt;/domain_id&gt;&lt;model_id&gt;MODEL_1&lt;/model_id&gt;&lt;column&gt;LC_X&lt;/column&gt;&lt;/mql&gt;</mql></dashboard>";
    f = ReportScanner.scan( "/public/d.xdash", dash.getBytes( StandardCharsets.UTF_8 ) );
    assertEquals( "DOMAIN orders.xmi/MODEL_1 [LC_X]", describe( f.references ) );
    assertEquals( Set.of( "/public/Steel Wheels/Sales.xanalyzer" ), f.uses );
    // Not what its name says: nothing.
    assertEquals( 0, ReportScanner.scan( "/x.prpt", "not a zip".getBytes( StandardCharsets.UTF_8 ) ).references.size() );
  }

  @Test
  public void mdxNamesOfASchema() {
    String schema = "<Schema name=\"S\"><Dimension name=\"Time\"><Hierarchy><Level name=\"Year\"/></Hierarchy></Dimension>"
      + "<Cube name=\"C\"><DimensionUsage name=\"Ordered\" source=\"Time\"/><Dimension name=\"Place\"><Hierarchy name=\"Geo\">"
      + "<Level name=\"Country\"/></Hierarchy></Dimension><Measure name=\"Sales\"/>"
      + "<CalculatedMember name=\"Margin\" dimension=\"Measures\"/></Cube></Schema>";
    assertEquals( Set.of( "[Ordered].[Year]", "[Place.Geo].[Country]", "[Measures].[Sales]", "[Measures].[Margin]" ),
      PublishedFields.mdx( schema ) );
  }

  private static byte[] prpt( String datasourceXml, int extraEntries ) throws Exception {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    try ( java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream( out ) ) {
      for ( int i = 0; i < extraEntries; i++ ) {
        z.putNextEntry( new java.util.zip.ZipEntry( "filler/" + i + ".txt" ) );
        z.closeEntry();
      }
      z.putNextEntry( new java.util.zip.ZipEntry( "datasources/pmd-ds.xml" ) );
      z.write( datasourceXml.getBytes( StandardCharsets.UTF_8 ) );
      z.closeEntry();
    }
    return out.toByteArray();
  }

  @Test
  public void escapedValuesAreDecodedSoADeleteIsStillGuarded() throws Exception {
    // MQL escaped inside the datasource XML: "A&B" is written &amp;amp; there.
    String mql = "&lt;mql&gt;&lt;domain_id&gt;Steel&amp;amp;Wheels/metadata.xmi&lt;/domain_id&gt;&lt;model_id&gt;BV&amp;amp;1&lt;/model_id&gt;"
      + "&lt;column&gt;BC_A&amp;amp;B&lt;/column&gt;&lt;/mql&gt;";
    assertEquals( "DOMAIN Steel&Wheels/metadata.xmi/BV&1 [BC_A&B]",
      describe( ReportScanner.scan( "/a/x.prpti", prpt( "<data><query>" + mql + "</query></data>", 0 ) ).references ) );
    // The same query in CDATA, its value escaped once.
    String cdata = "<data><query><![CDATA[<mql><domain_id>Steel&amp;Wheels/metadata.xmi</domain_id></mql>]]></query></data>";
    assertEquals( "DOMAIN Steel&Wheels/metadata.xmi []", describe( ReportScanner.scan( "/a/y.prpti", prpt( cdata, 0 ) ).references ) );
    // Single quotes, a numeric entity.
    assertEquals( "CATALOG Steel&Wheels/Sales []",
      describe( ReportScanner.scan( "/a/x.xanalyzer", "<report catalog='Steel&#38;Wheels' cube='Sales'/>".getBytes( StandardCharsets.UTF_8 ) )
        .references ) );
    assertEquals( "DOMAIN A&B []", describe( ReportScanner.scan( "/a/z.prpti", prpt( "<x domain='A&amp;amp;B'/>", 0 ) ).references ) );
    // A Mondrian URL in a CDA file, then in an olap4j connection string (';' separates).
    assertEquals( "CATALOG Steel&Wheels []", describe( ReportScanner.scan( "/a/x.cda",
      "<CDADescriptor><Catalog>mondrian:/Steel&amp;Wheels</Catalog></CDADescriptor>".getBytes( StandardCharsets.UTF_8 ) ).references ) );
    assertEquals( "CATALOG Steel&Wheels []", describe( ReportScanner.scan( "/a/w.prpt",
      prpt( "<c url=\"jdbc:mondrian:Catalog=mondrian:/Steel&amp;amp;Wheels;JdbcDrivers=x\"/>", 0 ) ).references ) );
  }

  @Test
  public void aZipWithTooManyEntriesIsReadNoFurther() throws Exception {
    byte[] crafted = prpt( "<x domain='Late'/>", ReportScanner.MAX_ENTRIES + 5 );
    long start = System.nanoTime();
    assertEquals( "", describe( ReportScanner.scan( "/a/crafted.prpt", crafted ).references ) );
    assertTrue( System.nanoTime() - start < 10_000_000_000L );
    assertEquals( "DOMAIN Late []", describe( ReportScanner.scan( "/a/fine.prpt", prpt( "<x domain='Late'/>", 10 ) ).references ) );
  }
}
