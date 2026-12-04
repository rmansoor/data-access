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

import com.sun.net.httpserver.HttpServer;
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
import org.pentaho.platform.dataaccess.dataset.source.ApiConnections;
import org.pentaho.platform.dataaccess.dataset.source.CsvSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.DatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;
import org.pentaho.platform.dataaccess.dataset.source.Sample;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-77: files from cloud storage (a VFS connection) and REST endpoints (an API connection). */
public class RemoteSourcesTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private Path lake;
  private boolean admin = true;
  private final ApiConnections.InMemory apis = new ApiConnections.InMemory();
  private final DatasetJson json = new DatasetJson();

  /** A VFS connection named "lake" over a local folder, as an S3 bucket would be read. */
  private final class Lake implements RemoteFiles {
    @Override
    public List<Connection> connections() {
      return List.of( new Connection( "lake", "s3" ) );
    }

    @Override
    public List<Found> list( String connection, String folder, String pattern ) throws IOException {
      if ( !"lake".equals( connection ) ) {
        throw new IOException( "No connection " + connection );
      }
      java.util.regex.Pattern p = RemoteFiles.glob( pattern );
      try ( Stream<Path> s = Files.list( lake.resolve( folder ) ) ) {
        List<Found> out = new ArrayList<>();
        for ( Path f : s.collect( Collectors.toList() ) ) {
          if ( p.matcher( f.getFileName().toString() ).matches() ) {
            out.add( new Found( f.getFileName().toString(), Files.getLastModifiedTime( f ).toInstant(), Files.size( f ) ) );
          }
        }
        out.sort( NEWEST );
        return out;
      }
    }

    @Override
    public InputStream open( String connection, String folder, String name ) throws IOException {
      return Files.newInputStream( lake.resolve( folder ).resolve( name ) );
    }

    @Override
    public void save( String type, String name, Map<String, String> properties, boolean test ) {
      saved.put( name, type + " " + properties );
    }
  }

  private final Map<String, String> saved = new LinkedHashMap<>();

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:remote" + UUID.randomUUID(), "SA", "" );
    lake = folder.newFolder( "lake" ).toPath();
    Files.createDirectories( lake.resolve( "sales/daily" ) );
    DatasetFiles files = new DatasetFiles( () -> folder.getRoot().toPath().resolve( "uploads" ), 10 * 1024 * 1024 );
    CsvSourceAdapter csv = new CsvSourceAdapter( files::locate, SourceLimits.standard() );
    org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider connections = TestConnections.pooled( db, "Staging" );
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Staging", () -> null );
    AtomicLong clock = new AtomicLong( 1_800_000_000_000L );
    CsvStager stager = new CsvStager( csv, connections, config::connection, config::schema, 1_000_000, clock::incrementAndGet );
    SourceAdapters sources = new SourceAdapters( List.of( csv ), stager, files ).withStaging( config, connections )
      .withPublisher( new InMemoryModelPublisher() ).withRemote( new Lake() ).withApiConnections( apis );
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
    }, () -> "suzy", new InMemoryDatasetSharing( () -> "suzy", List::of ), sources );
  }

  @After
  public void tearDown() throws Exception {
    db.close();
  }

  private void drop( String name, String text, String modified ) throws IOException {
    Path f = lake.resolve( "sales/daily" ).resolve( name );
    Files.writeString( f, text );
    Files.setLastModifiedTime( f, FileTime.from( Instant.parse( modified ) ) );
  }

  private DatasetDefinition remote( String remote, String format, String jsonPath ) {
    return json.read( "{\"schemaVersion\":1,\"id\":\"orders\",\"name\":\"Orders\",\"source\":{\"type\":\"FILE\",\"file\":{\"format\":\""
      + format + "\",\"headerRow\":true," + ( jsonPath == null ? "" : "\"jsonPath\":\"" + jsonPath + "\"," ) + "\"remote\":" + remote + "}},"
      + "\"columns\":[{\"name\":\"region\",\"sourceName\":\"region\",\"type\":\"STRING\"},{\"name\":\"amount\",\"sourceName\":\"amount\","
      + "\"type\":\"DECIMAL\"}]}" );
  }

  private long stagedRows( StoredDataset s ) throws Exception {
    try ( Statement st = db.createStatement();
          ResultSet rs = st.executeQuery( "SELECT COUNT(*) FROM \"" + s.getDefinition().getSource().getFile().getStagingTable() + "\"" ) ) {
      rs.next();
      return rs.getLong( 1 );
    }
  }

  @Test
  public void eachRefreshReadsTheNewestFileMatchingThePatternInTheFolder() throws Exception {
    drop( "orders-2026-12-01.csv", "region,amount\nEMEA,10\n", "2026-12-01T06:00:00Z" );
    drop( "orders-2026-12-02.csv", "region,amount\nEMEA,10\nNA,20\n", "2026-12-02T06:00:00Z" );
    drop( "notes.csv", "region,amount\nX,1\nY,2\nZ,3\n", "2026-12-03T06:00:00Z" );
    StoredDataset s = service.create( remote( "{\"connection\":\"lake\",\"folder\":\"sales/daily\",\"pattern\":\"orders-*.csv\"}", "CSV", null ) );
    assertEquals( List.of(), new DatasetValidator().validate( s.getDefinition() ) );

    DatasetService.Pulled p = service.pull( "orders", s.getVersion(), false );
    assertEquals( "orders-2026-12-02.csv", p.file.getName() );
    assertEquals( "2026-12-02T06:00:00Z", p.file.getModified() );
    s = service.stage( "orders", p.dataset.getVersion() ).getDataset();
    assertEquals( 2, stagedRows( s ) );

    // A scheduled reload with onlyNew: nothing newer, nothing loaded.
    DatasetDefinition d = service.get( "orders" ).getDefinition();
    d.getSource().getFile().getRemote().setOnlyNew( true );
    service.update( "orders", d, service.get( "orders" ).getVersion() );
    assertNull( service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ) );

    // A newer file arrives: the reload reads it.
    drop( "orders-2026-12-03.csv", "region,amount\nEMEA,10\nNA,20\nAPAC,30\n", "2026-12-03T07:00:00Z" );
    DatasetRefresh r = service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE );
    assertEquals( 3L, r.getRows().longValue() );
    s = service.get( "orders" );
    assertEquals( "orders-2026-12-03.csv", s.getDefinition().getSource().getFile().getRemote().getLastFile().getName() );
    assertEquals( 3, stagedRows( s ) );
  }

  @Test
  public void aRestEndpointThroughANamedApiConnectionWithItsSecretKeptOut() throws Exception {
    HttpServer server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    AtomicReference<String> auth = new AtomicReference<>();
    server.createContext( "/api/v1/orders", ex -> {
      auth.set( ex.getRequestHeaders().getFirst( "Authorization" ) );
      byte[] b = "{\"data\":{\"orders\":[{\"region\":\"EMEA\",\"amount\":10.5},{\"region\":\"NA\",\"amount\":20}]}}".getBytes( StandardCharsets.UTF_8 );
      ex.getResponseHeaders().add( "Content-Type", "application/json" );
      ex.sendResponseHeaders( 200, b.length );
      ex.getResponseBody().write( b );
      ex.close();
    } );
    server.start();
    try {
      String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/api";
      service.setApiConnections( List.of( new ApiConnections.ApiConnection( "shop", base, Map.of( "Authorization", "Bearer s3cr3t" ) ) ) );
      assertEquals( List.of( "Authorization" ), service.apiConnections().get( 0 ).getHeaders() );

      StoredDataset s = service.create( remote( "{\"apiConnection\":\"shop\",\"url\":\"/v1/orders?status=open\"}", "JSON", "data.orders[*]" ) );
      DatasetService.Pulled p = service.pull( "orders", s.getVersion(), false );
      assertEquals( "Bearer s3cr3t", auth.get() );
      assertEquals( DatasetDefinition.FileFormat.JSON, p.dataset.getDefinition().getSource().getFile().getFormat() );
      Sample sample = service.sample( "orders", 10, null );
      assertEquals( "[[EMEA, 10.5], [NA, 20]]", sample.getRows().toString() );
      s = service.stage( "orders", p.dataset.getVersion() ).getDataset();
      assertEquals( 2, stagedRows( s ) );

      // No secret anywhere in the definition or its export; which file was fetched isn't exported either.
      assertFalse( json.write( s.getDefinition() ).contains( "s3cr3t" ) );
      String exported = json.write( DatasetPackage.portable( s.getDefinition(), json ) );
      assertFalse( exported, exported.contains( "s3cr3t" ) );
      assertFalse( exported, exported.contains( "lastFile" ) );
      assertTrue( exported, exported.contains( "\"apiConnection\" : \"shop\"" ) || exported.contains( "\"apiConnection\":\"shop\"" ) );

      // Paths can't leave the connection.
      DatasetDefinition escape = service.get( "orders" ).getDefinition();
      escape.getSource().getFile().getRemote().setUrl( "/../admin" );
      service.update( "orders", escape, service.get( "orders" ).getVersion() );
      try {
        service.pull( "orders", service.get( "orders" ).getVersion(), false );
        fail();
      } catch ( DatasetApiException e ) {
        assertTrue( e.getMessage(), e.getMessage().contains( "leaves the API connection shop" ) );
      }
    } finally {
      server.stop( 0 );
    }
  }

  @Test
  public void aRemoteFileNeedsOneKindOfConnection() {
    Map<String, String> problems = new LinkedHashMap<>();
    for ( DatasetProblem p : new DatasetValidator().validate( remote( "{\"connection\":\"lake\",\"apiConnection\":\"shop\"}", "CSV", null ) ) ) {
      problems.put( p.getPath(), p.getMessage() );
    }
    assertEquals( "needs one of a file connection, an API connection or a transformation", problems.get( "source.file.remote" ) );
    problems.clear();
    for ( DatasetProblem p : new DatasetValidator().validate( remote( "{\"apiConnection\":\"shop\",\"url\":\"https://evil.example/x\"}", "JSON",
      "a..b" ) ) ) {
      problems.put( p.getPath(), p.getMessage() );
    }
    assertEquals( "must be a path under the API connection's address, such as /v1/orders", problems.get( "source.file.remote.url" ) );
    assertEquals( "\"a..b\" isn't a path such as data.items[*] or orders[*].lines[*]", problems.get( "source.file.jsonPath" ) );
  }

  @Test
  public void apiConnectionSecretsAreKeptWhenNotSentAgainAndOnlyAdministratorsChangeThem() {
    service.setApiConnections( List.of( new ApiConnections.ApiConnection( "shop", "https://shop.example/api", Map.of( "X-Key", "k1" ) ) ) );
    Map<String, String> keep = new LinkedHashMap<>();
    keep.put( "X-Key", null );
    service.setApiConnections( List.of( new ApiConnections.ApiConnection( "shop", "https://shop.example/api/v2", keep ) ) );
    assertEquals( "https://shop.example/api/v2", service.apiConnections().get( 0 ).getBaseUrl() );
    try {
      service.setApiConnections( List.of( new ApiConnections.ApiConnection( "bad", "ftp://x", Map.of() ) ) );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( "[0].baseUrl", e.getPath() );
    }
    admin = false;
    try {
      service.setApiConnections( List.of() );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
  }

  @Test
  public void administratorsCreateFileConnectionsThroughPdi() {
    service.saveFileConnection( "s3", "lake 2", Map.of( "endpoint", "http://127.0.0.1:9900" ), true );
    assertEquals( "s3 {endpoint=http://127.0.0.1:9900}", saved.get( "lake 2" ) );
    try {
      service.saveFileConnection( "s3", "../etc", Map.of(), true );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( "name", e.getPath() );
    }
    admin = false;
    try {
      service.saveFileConnection( "s3", "lake 3", Map.of(), true );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
  }
}
