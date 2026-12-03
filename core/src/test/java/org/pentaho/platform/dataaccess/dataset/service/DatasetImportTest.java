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
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-81: a dataset exported from one server and imported into another publishes the same files. */
public class DatasetImportTest {

  /** One server: its datasets, sharing, published models and versions, over the same database connection. */
  private static final class Server {
    final DatasetService service;
    final InMemoryModelPublisher published = new InMemoryModelPublisher();
    final DatasetVersions.InMemory versions = new DatasetVersions.InMemory();

    Server( Connection db, String user ) {
      TablesSourceAdapter tables = new TablesSourceAdapter( TestConnections.pooled( db, "SampleData" ), SourceLimits.standard() );
      service = new DatasetService( new InMemoryDatasetStore(), new DatasetPermissions() {
        @Override
        public boolean canView() {
          return true;
        }

        @Override
        public boolean canManage() {
          return true;
        }
      }, () -> user, new InMemoryDatasetSharing( () -> user, List::of ),
        new SourceAdapters( new ArrayList<>( List.of( tables ) ) ).withPublisher( published ).withVersions( versions )
          .withConnections( TestConnections.pooled( db, "SampleData" ) ) );
    }
  }

  private Connection db;
  private Server production;
  private Server staging;
  private final DatasetJson json = new DatasetJson();

  @BeforeClass
  public static void databaseTypes() throws Exception {
    PluginRegistry.addPluginType( DatabasePluginType.getInstance() );
    PluginRegistry.init( true );
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:import" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE TABLE CUSTOMERS (CUSTOMERNUMBER INTEGER, CUSTOMERNAME VARCHAR(40))" );
      st.execute( "CREATE TABLE ORDERFACT (CUSTOMERNUMBER INTEGER, QUANTITYORDERED INTEGER, TOTALPRICE DECIMAL(10,2))" );
    }
    staging = new Server( db, "suzy" );
    production = new Server( db, "admin" );
  }

  @After
  public void tearDown() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "SHUTDOWN" );
    }
  }

  private static final String SALES = "{\"schemaVersion\":1,\"id\":\"sales\",\"name\":\"Sales\",\"description\":\"Orders by customer\","
    + "\"source\":{\"type\":\"TABLES\",\"connection\":\"SampleData\",\"tables\":[\"ORDERFACT\",\"CUSTOMERS\"]},"
    + "\"columns\":["
    + "{\"name\":\"quantity\",\"table\":\"ORDERFACT\",\"sourceName\":\"QUANTITYORDERED\",\"type\":\"INTEGER\"},"
    + "{\"name\":\"sales\",\"table\":\"ORDERFACT\",\"sourceName\":\"TOTALPRICE\",\"type\":\"DECIMAL\"},"
    + "{\"name\":\"customer\",\"table\":\"CUSTOMERS\",\"sourceName\":\"CUSTOMERNAME\",\"type\":\"STRING\"}],"
    + "\"relationships\":[{\"fromTable\":\"ORDERFACT\",\"fromColumn\":\"CUSTOMERNUMBER\",\"toTable\":\"CUSTOMERS\","
    + "\"toColumn\":\"CUSTOMERNUMBER\",\"joinType\":\"INNER\",\"cardinality\":\"MANY_TO_ONE\"}],"
    + "\"model\":{\"dimensions\":[{\"name\":\"Customer\",\"levels\":[\"customer\"]}],"
    + "\"measures\":[{\"name\":\"Sales\",\"column\":\"sales\",\"aggregation\":\"SUM\",\"format\":\"#,##0.00\"}]}}";

  private static Map<String, String> unzip( byte[] zip ) throws Exception {
    Map<String, String> out = new LinkedHashMap<>();
    try ( ZipInputStream in = new ZipInputStream( new ByteArrayInputStream( zip ) ) ) {
      for ( ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry() ) {
        out.put( e.getName(), new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
      }
    }
    return out;
  }

  private static byte[] zip( Map<String, String> files ) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try ( ZipOutputStream z = new ZipOutputStream( out ) ) {
      for ( Map.Entry<String, String> f : files.entrySet() ) {
        z.putNextEntry( new ZipEntry( f.getKey() ) );
        z.write( f.getValue().getBytes( StandardCharsets.UTF_8 ) );
        z.closeEntry();
      }
    }
    return out.toByteArray();
  }

  @Test
  public void exportedFromOneServerAndImportedIntoAnotherItPublishesTheSameFiles() throws Exception {
    DatasetService from = staging.service;
    from.create( json.read( SALES ) );
    from.publish( "sales", from.get( "sales" ).getVersion(), "First cut", null );
    DatasetDefinition d = from.get( "sales" ).getDefinition();
    d.getModel().getMeasures().get( 0 ).setAggregation( DatasetDefinition.Aggregation.AVERAGE );
    from.update( "sales", d, from.get( "sales" ).getVersion() );
    from.publish( "sales", from.get( "sales" ).getVersion(), "Averages", null );

    byte[] zip = from.export( "sales" );
    // The same dataset gives the same bytes: nothing for Git to see.
    assertArrayEquals( zip, from.export( "sales" ) );
    Map<String, String> files = unzip( zip );
    assertEquals( List.of( "dataset.json", "versions.json", "sales.xmi", "Sales.mondrian.xml", "README.md" ), new ArrayList<>( files.keySet() ) );
    DatasetDefinition exported = json.read( files.get( "dataset.json" ) );
    assertNull( "the owner is this server's", exported.getOwner() );
    assertEquals( "sales.xmi", exported.getLegacy().getDomainId() );
    assertEquals( staging.published.domains.get( "sales.xmi" ), files.get( "sales.xmi" ) );
    assertTrue( files.get( "README.md" ), files.get( "README.md" ).contains( "a connection named `SampleData`" ) );

    // Checked first: nothing stored.
    DatasetService.Import check = production.service.importPackage( zip, false, false, null );
    assertFalse( check.isExists() );
    assertFalse( check.isApplied() );
    assertEquals( List.of(), check.getProblems() );
    assertEquals( Integer.valueOf( 2 ), check.getVersions() );
    assertTrue( production.service.list().isEmpty() );

    // Applied and published: the same names, the same files.
    DatasetService.Import done = production.service.importPackage( zip, true, true, null );
    assertTrue( done.isApplied() );
    assertEquals( "sales.xmi", done.getPublished().get( "domainId" ) );
    assertEquals( staging.published.domains.get( "sales.xmi" ), production.published.domains.get( "sales.xmi" ) );
    assertEquals( staging.published.catalogs.get( "Sales" ), production.published.catalogs.get( "Sales" ) );
    assertEquals( "admin", production.service.get( "sales" ).getDefinition().getOwner() );
    // Its history came with it; the import is the next version.
    assertEquals( List.of( "3 Imported", "2 Averages", "1 First cut" ), production.service.versions( "sales" ).stream()
      .map( v -> v.getNumber() + " " + v.getNote() ).collect( Collectors.toList() ) );
    // And exporting it there gives the same definition back.
    assertEquals( files.get( "dataset.json" ), unzip( production.service.export( "sales" ) ).get( "dataset.json" ) );

    // A later change, checked against the copy there: what would change.
    d = from.get( "sales" ).getDefinition();
    d.setDescription( "Orders and averages by customer" );
    from.update( "sales", d, from.get( "sales" ).getVersion() );
    DatasetService.Import later = production.service.importPackage( from.export( "sales" ), false, false, null );
    assertTrue( later.isExists() );
    assertEquals( List.of( "description CHANGED" ), later.getChanges().stream().map( c -> c.getSection() + " " + c.getKind() )
      .collect( Collectors.toList() ) );
  }

  @Test
  public void aMissingConnectionOrAnotherSourcesNamesStopTheImport() throws Exception {
    staging.service.create( json.read( SALES ) );
    staging.service.publish( "sales", staging.service.get( "sales" ).getVersion() );
    Map<String, String> files = unzip( staging.service.export( "sales" ) );

    Map<String, String> elsewhere = new LinkedHashMap<>( files );
    elsewhere.put( "dataset.json", files.get( "dataset.json" ).replace( "\"SampleData\"", "\"Warehouse\"" ) );
    DatasetService.Import missing = production.service.importPackage( zip( elsewhere ), true, true, null );
    assertFalse( missing.isApplied() );
    assertEquals( "source.connection: there is no connection named \"Warehouse\" on this server; create it first (connections are "
      + "exported by name, never with their passwords)", missing.getProblems().get( 0 ).toString() );
    assertTrue( production.service.list().isEmpty() );

    // The domain it publishes under is another data source's here: importing would replace it.
    production.published.domains.put( "sales.xmi", "<another data source/>" );
    DatasetService.Import clash = production.service.importPackage( zip( files ), true, true, null );
    assertFalse( clash.isApplied() );
    assertEquals( "legacy.domainId", clash.getProblems().get( 0 ).getPath() );
    assertEquals( "<another data source/>", production.published.domains.get( "sales.xmi" ) );

    // Neither a package nor a definition: refused.
    try {
      production.service.importPackage( "not json".getBytes( StandardCharsets.UTF_8 ), false, false, null );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.INVALID_DEFINITION, e.getCode() );
    }
  }
}
