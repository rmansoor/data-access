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
import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.di.core.plugins.DatabasePluginType;
import org.pentaho.di.core.plugins.PluginRegistry;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.lineage.Lineage;
import org.pentaho.platform.dataaccess.dataset.lineage.LineageFiles;
import org.pentaho.platform.dataaccess.dataset.lineage.LineageIndex;
import org.pentaho.platform.dataaccess.dataset.lineage.PublishedFields;
import org.pentaho.platform.dataaccess.dataset.model.DatasetModelGenerator;
import org.pentaho.platform.dataaccess.dataset.model.DatasetModelGeneratorTest;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.model.PhysicalSource;
import org.pentaho.platform.dataaccess.dataset.model.PublishedIds;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-80: which reports use a dataset; delete and breaking edits name them first. */
public class LineageTest {

  /** The repository's report files, as the scan sees them. */
  static final class Files implements LineageFiles {
    final Map<String, byte[]> content = new TreeMap<>();
    final Map<String, Long> changed = new TreeMap<>();
    final Set<String> hidden = new HashSet<>();
    int reads;

    void put( String path, String text ) {
      put( path, text.getBytes( StandardCharsets.UTF_8 ) );
    }

    void put( String path, byte[] bytes ) {
      content.put( path, bytes );
      changed.merge( path, 1L, Long::sum );
    }

    final Map<String, Long> sizes = new TreeMap<>();

    @Override
    public List<File> list() {
      return content.keySet().stream().map( p -> new File( p, changed.get( p ), null, sizes.getOrDefault( p, 0L ) ) )
        .collect( Collectors.toList() );
    }

    @Override
    public byte[] read( String path ) {
      reads++;
      return content.get( path );
    }

    @Override
    public boolean visible( String path ) {
      return !hidden.contains( path );
    }
  }

  private Connection db;
  private DatasetService service;
  private final Files files = new Files();
  private final Lineage lineage = new Lineage( files, new LineageIndex.InMemory() );
  private final DatasetJson json = new DatasetJson();

  @BeforeClass
  public static void databaseTypes() throws Exception {
    PluginRegistry.addPluginType( DatabasePluginType.getInstance() );
    PluginRegistry.init( true );
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:lineage" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE TABLE CUSTOMER_W_TER (CUSTOMERNUMBER INTEGER PRIMARY KEY, COUNTRY VARCHAR(30))" );
      st.execute( "CREATE TABLE ORDERFACT (ORDERNUMBER INTEGER, CUSTOMERNUMBER INTEGER, TOTALPRICE DECIMAL(10,2), STATUS VARCHAR(15))" );
      st.execute( "INSERT INTO CUSTOMER_W_TER VALUES (1, 'France'), (2, 'USA')" );
      st.execute( "INSERT INTO ORDERFACT VALUES (10, 1, 100.00, 'Shipped'), (11, 2, 50.00, 'On Hold')" );
    }
    service = new DatasetService( new InMemoryDatasetStore(), new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true;
      }
    }, () -> "admin", new InMemoryDatasetSharing( () -> "admin", List::of ),
      new SourceAdapters( new ArrayList<>( List.of( new TablesSourceAdapter( TestConnections.pooled( db, "SampleData" ), SourceLimits.standard() ) ) ) )
        .withPublisher( new InMemoryModelPublisher() ).withLineage( lineage ) );
  }

  @After
  public void tearDown() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "SHUTDOWN" );
    }
  }

  private DatasetDefinition orders() {
    return json.read( "{\"schemaVersion\":1,\"id\":\"orders\",\"name\":\"Orders\",\"source\":{\"type\":\"TABLES\",\"connection\":\"SampleData\","
      + "\"tables\":[\"ORDERFACT\",\"CUSTOMER_W_TER\"]},\"columns\":["
      + "{\"name\":\"sales\",\"table\":\"ORDERFACT\",\"sourceName\":\"TOTALPRICE\",\"type\":\"DECIMAL\"},"
      + "{\"name\":\"status\",\"table\":\"ORDERFACT\",\"sourceName\":\"STATUS\",\"type\":\"STRING\"},"
      + "{\"name\":\"country\",\"table\":\"CUSTOMER_W_TER\",\"sourceName\":\"COUNTRY\",\"type\":\"STRING\"}],"
      + "\"relationships\":[{\"fromTable\":\"ORDERFACT\",\"fromColumn\":\"CUSTOMERNUMBER\",\"toTable\":\"CUSTOMER_W_TER\","
      + "\"toColumn\":\"CUSTOMERNUMBER\",\"joinType\":\"INNER\",\"cardinality\":\"MANY_TO_ONE\"}],"
      + "\"model\":{\"dimensions\":[{\"name\":\"Country\",\"levels\":[\"country\"]},{\"name\":\"Status\",\"levels\":[\"status\"]}],"
      + "\"measures\":[{\"name\":\"Sales\",\"column\":\"sales\",\"aggregation\":\"SUM\"}]}}" );
  }

  /** An interactive report (a zip) selecting {@code column} from the domain. */
  private static byte[] pir( String domainId, String column ) throws Exception {
    String mql = "<mql><domain_id>" + domainId + "</domain_id><model_id>MODEL_1</model_id><selections><selection><table>CAT</table>"
      + "<column>" + column + "</column></selection></selections></mql>";
    String ds = "<data:pmd-datasource xmlns:data=\"http://reporting.pentaho.org/namespaces/datasources/pmd\"><data:config domain=\""
      + domainId + "\"/><data:query name=\"default\">" + mql.replace( "&", "&amp;" ).replace( "<", "&lt;" ).replace( ">", "&gt;" )
      + "</data:query></data:pmd-datasource>";
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try ( ZipOutputStream zip = new ZipOutputStream( out ) ) {
      zip.putNextEntry( new ZipEntry( "datasources/pmd-ds.xml" ) );
      zip.write( ds.getBytes( StandardCharsets.UTF_8 ) );
      zip.closeEntry();
    }
    return out.toByteArray();
  }

  private static String analyzer( String catalog, String... formulas ) {
    StringBuilder b = new StringBuilder( "<reportRecord><report cube=\"" + catalog + "\" catalog=\"" + catalog + "\"><measures>" );
    for ( String f : formulas ) {
      b.append( "<measure formula=\"" ).append( f ).append( "\"/>" );
    }
    return b.append( "</measures></report></reportRecord>" ).toString();
  }

  /** The logical column id reports select for a dataset column. */
  private String columnId( DatasetDefinition d, String suffix ) {
    DatasetModelGenerator.Generated g = new DatasetModelGenerator().generate( d,
      PhysicalSource.of( d, "SampleData", DatasetModelGeneratorTest.dataSource( "SampleData" ) ), PublishedIds.of( d ) );
    return PublishedFields.of( g ).stream().filter( f -> !f.startsWith( "[" ) && f.endsWith( suffix ) ).findFirst().orElseThrow();
  }

  /** Published, with four reports on it: a PIR, an Analyzer view, a dashboard showing the view, one the caller can't open. */
  private DatasetDefinition publishedWithReports() throws Exception {
    service.create( orders() );
    service.publish( "orders", service.get( "orders" ).getVersion() );
    DatasetDefinition d = service.get( "orders" ).getDefinition();
    String status = columnId( d, "STATUS" );
    files.put( "/public/Sales/Status report.prpti", pir( "orders.xmi", status ) );
    files.put( "/public/Sales/By country.xanalyzer", analyzer( "Orders", "[Measures].[Sales]", "[Country].[country]" ) );
    files.put( "/public/Sales/Board.xdash", "<dashboard><path>/public/Sales/By country.xanalyzer</path></dashboard>" );
    files.put( "/home/pat/Mine.xanalyzer", analyzer( "Orders", "[Measures].[Sales]" ) );
    files.hidden.add( "/home/pat/Mine.xanalyzer" );
    // Other data: not this dataset's.
    files.put( "/public/Steel Wheels/Other.xanalyzer", analyzer( "SteelWheels", "[Measures].[Sales]" ) );
    return d;
  }

  @Test
  public void showsWhatFeedsTheDatasetAndTheReportsThatUseIt() throws Exception {
    publishedWithReports();
    DatasetService.LineageView v = service.lineage( "orders", true );
    assertEquals( "SampleData", v.upstream.connection );
    assertEquals( List.of( "ORDERFACT", "CUSTOMER_W_TER" ), v.upstream.tables );
    assertEquals( "orders.xmi", v.domainId );
    assertEquals( "Orders", v.catalogName );
    assertEquals( List.of( "/public/Sales/Board.xdash", "/public/Sales/By country.xanalyzer", "/public/Sales/Status report.prpti" ),
      v.downstream.stream().map( Lineage.Report::getPath ).collect( Collectors.toList() ) );
    assertEquals( "/public/Sales/By country.xanalyzer", v.downstream.get( 0 ).getVia() );
    assertEquals( 1, v.hidden );
    assertEquals( Integer.valueOf( 5 ), v.scanned );
  }

  @Test
  public void deletingADatasetReportsUseNeedsConfirming() throws Exception {
    publishedWithReports();
    try {
      service.delete( "orders", service.get( "orders" ).getVersion(), false );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.IN_USE, e.getCode() );
      assertTrue( e.getMessage(), e.getMessage().startsWith( "4 reports use this dataset" ) );
      assertEquals( List.of( "/public/Sales/Board.xdash", "/public/Sales/By country.xanalyzer", "/public/Sales/Status report.prpti", "" ),
        e.getProblems().stream().map( p -> p.getPath() ).collect( Collectors.toList() ) );
      assertEquals( "1 report you can't open uses this dataset", e.getProblems().get( 3 ).getMessage() );
    }
    service.delete( "orders", service.get( "orders" ).getVersion(), true );
    assertNull( service.list().stream().filter( s -> "orders".equals( s.getDefinition().getId() ) ).findFirst().orElse( null ) );
  }

  @Test
  public void aDatasetNoReportUsesIsDeletedWithoutAsking() {
    service.create( orders() );
    service.publish( "orders", service.get( "orders" ).getVersion() );
    service.delete( "orders", service.get( "orders" ).getVersion(), false );
  }

  @Test
  public void aBreakingEditNamesTheReportsItBreaks() throws Exception {
    DatasetDefinition d = publishedWithReports();
    lineage.refresh();
    // Dropping the Country dimension breaks the Analyzer view and the dashboard showing it; the PIR reads status only.
    DatasetDefinition noCountry = json.read( json.write( d ) );
    noCountry.getModel().getDimensions().removeIf( x -> x.getName().equals( "Country" ) );
    DatasetService.Impact impact = service.impact( "orders", noCountry );
    assertTrue( impact.removed.toString(), impact.removed.contains( "[Country].[country]" ) );
    assertEquals( List.of( "/public/Sales/By country.xanalyzer", "/public/Sales/Board.xdash" ),
      impact.affected.stream().map( a -> a.path ).collect( Collectors.toList() ) );
    assertEquals( List.of( "[Country].[country]" ), impact.affected.get( 0 ).missing );
    assertEquals( "/public/Sales/By country.xanalyzer", impact.affected.get( 1 ).via );

    // Hiding the status column breaks the PIR.
    DatasetDefinition noStatus = json.read( json.write( d ) );
    noStatus.getModel().getDimensions().removeIf( x -> x.getName().equals( "Status" ) );
    noStatus.getColumns().stream().filter( c -> c.getName().equals( "status" ) ).forEach( c -> c.setHidden( true ) );
    assertEquals( List.of( "/public/Sales/Status report.prpti" ),
      service.impact( "orders", noStatus ).affected.stream().map( a -> a.path ).collect( Collectors.toList() ) );

    // A label change breaks nothing.
    DatasetDefinition relabelled = json.read( json.write( d ) );
    relabelled.getColumns().get( 0 ).setLabel( "Revenue" );
    assertEquals( List.of(), service.impact( "orders", relabelled ).affected );
  }

  @Test
  public void aScanReadsOnlyWhatChanged() throws Exception {
    publishedWithReports();
    LineageIndex first = lineage.refresh();
    assertEquals( 5, first.getRead() );
    assertEquals( 0, lineage.refresh().getRead() );
    files.put( "/public/Sales/By country.xanalyzer", analyzer( "Orders", "[Measures].[Sales]" ) );
    files.content.remove( "/public/Sales/Board.xdash" );
    LineageIndex third = lineage.refresh();
    assertEquals( 1, third.getRead() );
    assertEquals( 4, third.getScanned() );
    // The PIR, the changed view, and the one the caller can't open (the service hides it); the dashboard is gone.
    assertEquals( 3, lineage.downstream( "orders.xmi", "Orders" ).size() );
  }

  @Test
  public void tenThousandFilesScanInWellUnderTenMinutes() throws Exception {
    byte[] report = pir( "orders.xmi", "LC_STATUS" );
    for ( int i = 0; i < 10_000; i++ ) {
      switch ( i % 4 ) {
        case 0:
          files.put( "/public/f" + i + ".prpti", report );
          break;
        case 1:
          files.put( "/public/f" + i + ".xanalyzer", analyzer( i % 8 == 1 ? "Orders" : "Other", "[Measures].[Sales]", "[Country].[country]" ) );
          break;
        case 2:
          files.put( "/public/f" + i + ".xdash", "<dashboard><path>/public/f" + ( i - 1 ) + ".xanalyzer</path></dashboard>" );
          break;
        default:
          files.put( "/public/f" + i + ".xview", "{\"catalog\":\"Orders\",\"cube\":\"Orders\"}" );
      }
    }
    long start = System.nanoTime();
    LineageIndex index = lineage.refresh();
    long millis = ( System.nanoTime() - start ) / 1_000_000;
    assertEquals( 10_000, index.getRead() );
    assertTrue( "took " + millis + " ms", millis < 60_000 );
    // 2,500 PIRs + 1,250 views on Orders + 2,500 xview + the 1,250 dashboards showing an Orders view.
    assertEquals( 7_500, lineage.downstream( "orders.xmi", "Orders" ).size() );
    System.out.println( "Lineage: 10,000 files scanned in " + millis + " ms" );
  }

  @Test
  public void aTimeBoxedScanLeavesWhatItDidntReadForTheNextOne() {
    files.put( "/a/1.xanalyzer", "<report catalog=\"One\"/>" );
    files.put( "/a/2.xanalyzer", "<report catalog=\"Two\"/>" );
    LineageIndex partial = lineage.refresh( java.time.Duration.ofMillis( -1 ) );
    assertEquals( 2, partial.getPending() );
    assertEquals( 0, files.reads );
    LineageIndex full = lineage.refresh();
    assertEquals( 0, full.getPending() );
    assertEquals( 2, full.getFiles().size() );
  }

  @Test
  public void aReportTooLargeToReadIsSkippedAndNamed() {
    files.put( "/a/huge.prpt", new byte[ 0 ] );
    files.sizes.put( "/a/huge.prpt", Lineage.MAX_FILE_BYTES + 1 );
    files.put( "/a/1.xanalyzer", "<report catalog=\"One\"/>" );
    LineageIndex index = lineage.refresh();
    assertEquals( List.of( "/a/huge.prpt" ), index.getSkipped() );
    assertEquals( 1, files.reads );
    assertEquals( "still named on the next scan", List.of( "/a/huge.prpt" ), lineage.refresh().getSkipped() );
  }
}
