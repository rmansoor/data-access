/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.helix.connector.spi.SourceConnector;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorReader;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService;
import org.pentaho.platform.dataaccess.connector.NativeConnectionStore;
import org.pentaho.platform.dataaccess.connector.NativeConnectors;
import org.pentaho.platform.dataaccess.connector.NativeDatasetReader;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileFormat;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.NativeTable;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RemoteSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.Report;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.State;
import org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection;
import org.pentaho.platform.dataaccess.dataset.source.RowsSample;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * CWBA-1055, end to end: an API on a local HTTP server, read the old way (the API connection and the file pipeline's
 * JSON rows) and through the real REST connector, then moved and read again. The connector isn't published, so this
 * runs only when {@code -Dhelix.rest.jar=<connector-rest.jar>} names a build of it, and is skipped otherwise.
 */
public class ApiConnectionMoveRestTest {
  private static final String TOKEN = "e2e-bearer-0d5c";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  private HttpServer http;
  private final List<String> seen = new ArrayList<>();
  private final InMemoryDatasetStore store = new InMemoryDatasetStore();
  private final List<ApiConnection> apis = new ArrayList<>();
  private final List<String> audit = new ArrayList<>();
  private NativeConnectionService svc;
  private NativeDatasetReader reader;
  private URLClassLoader loader;
  private ApiConnectionMove move;

  @Before
  public void setUp() throws Exception {
    String jar = System.getProperty( "helix.rest.jar" );
    Assume.assumeTrue( "no REST connector jar given (-Dhelix.rest.jar)", jar != null && new File( jar ).isFile() );
    http = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    http.createContext( "/v1/", ex -> {
      seen.add( ex.getRequestURI().toString() );
      String auth = ex.getRequestHeaders().getFirst( "Authorization" );
      String path = ex.getRequestURI().getPath();
      byte[] body;
      int code = 200;
      if ( !( "Bearer " + TOKEN ).equals( auth ) ) {
        code = 401;
        body = "{\"error\":\"sign in\"}".getBytes( StandardCharsets.UTF_8 );
      } else if ( path.equals( "/v1/orders" ) ) {
        String status = ex.getRequestURI().getQuery();
        body = ( "{\"data\":[" + "{\"id\":1,\"total\":1.5,\"customer\":{\"city\":\"Oslo\"},\"status\":\"" + status + "\"},"
          + "{\"id\":2,\"total\":30,\"customer\":{\"city\":\"Lima\"},\"status\":\"" + status + "\"}]}" )
          .getBytes( StandardCharsets.UTF_8 );
      } else if ( path.equals( "/v1/rates" ) ) {
        body = "[{\"code\":\"EUR\",\"rate\":1.08},{\"code\":\"GBP\",\"rate\":1.27},{\"code\":\"JPY\",\"rate\":0.0067}]"
          .getBytes( StandardCharsets.UTF_8 );
      } else {
        code = 404;
        body = "{}".getBytes( StandardCharsets.UTF_8 );
      }
      ex.getResponseHeaders().add( "Content-Type", "application/json" );
      ex.sendResponseHeaders( code, body.length );
      try ( OutputStream out = ex.getResponseBody() ) {
        out.write( body );
      }
    } );
    http.start();

    loader = new URLClassLoader( new URL[] { new File( jar ).toURI().toURL() }, getClass().getClassLoader() );
    ConnectorDescriptor descriptor;
    try ( InputStream in = loader.getResourceAsStream( "connector/rest/connector.json" ) ) {
      descriptor = ConnectorReader.read( in, "connector-rest" );
    }
    SourceConnector rest = (SourceConnector) loader.loadClass( descriptor.nativeImpl().factoryClass() )
      .getDeclaredConstructor().newInstance();
    NativeConnectors connectors = new NativeConnectors() {
      @Override
      public Optional<Found> find( String id ) {
        return "rest".equals( id ) ? Optional.of( new Found( descriptor, rest ) ) : Optional.empty();
      }

      @Override
      public List<ConnectorDescriptor> all() {
        return List.of( descriptor );
      }
    };
    svc = new NativeConnectionService( new NativeConnectionStore.InMemory(),
      new CloudSecrets( () -> folder.getRoot().toPath().resolve( "secrets.key" ) ), connectors, () -> true,
      () -> "admin", u -> List.of( "Administrator" ), "Administrator", audit::add,
      Clock.fixed( Instant.parse( "2026-12-26T10:00:00Z" ), ZoneOffset.UTC ) );
    reader = new NativeDatasetReader( () -> "admin", () -> svc, 1_000_000 );

    String base = "http://127.0.0.1:" + http.getAddress().getPort() + "/v1";
    apis.add( new ApiConnection( "Shop", base, Map.of( "Authorization", "Bearer " + TOKEN ) ) );
    dataset( "orders", "ann", "/orders?status=open", "data" );
    dataset( "rates", "bob", "/rates", null );
    move = new ApiConnectionMove( environment(), new AtomicReference<>() );
  }

  @After
  public void tearDown() throws IOException {
    if ( http != null ) {
      http.stop( 0 );
    }
    if ( loader != null ) {
      loader.close();
    }
  }

  private void dataset( String id, String owner, String url, String jsonPath ) {
    DatasetDefinition d = new DatasetDefinition();
    d.setId( id );
    d.setName( id );
    d.setOwner( owner );
    DatasetDefinition.Source s = new DatasetDefinition.Source();
    s.setType( SourceType.FILE );
    FileSource f = new FileSource();
    f.setFormat( FileFormat.JSON );
    f.setJsonPath( jsonPath );
    RemoteSource r = new RemoteSource();
    r.setApiConnection( "Shop" );
    r.setUrl( url );
    f.setRemote( r );
    s.setFile( f );
    d.setSource( s );
    store.create( d );
  }

  /** As the server wires it (DatasetService.apiConnectionMove), on the real reads. */
  private ApiConnectionMove.Environment environment() {
    return new ApiConnectionMove.Environment() {
      @Override
      public List<StoredDataset> list() {
        return store.list();
      }

      @Override
      public Optional<StoredDataset> load( String id ) {
        return store.load( id );
      }

      @Override
      public StoredDataset update( DatasetDefinition d, String expectedVersion ) {
        return store.update( d, expectedVersion );
      }

      @Override
      public List<ApiConnection> apiConnections() {
        return new ArrayList<>( apis );
      }

      @Override
      public void setApiConnections( List<ApiConnection> connections ) {
        apis.clear();
        apis.addAll( connections );
      }

      @Override
      public boolean restInstalled() {
        return true;
      }

      @Override
      public Set<String> connectionNames() {
        Set<String> out = new java.util.HashSet<>();
        svc.list().forEach( v -> out.add( v.name ) );
        return out;
      }

      @Override
      public long maxBytes() {
        return 10L * 1024 * 1024;
      }

      @Override
      public RowsSample readOld( ApiConnection c, String url, String jsonPath, int keep ) throws IOException {
        return ApiConnectionMove.readThroughApi( c, url, jsonPath, keep, maxBytes() );
      }

      @Override
      public RowsSample readNew( NativeConnectionService.Request r, NativeTable table, int keep ) {
        return svc.trial( r, "move check", session -> reader.sample( session, table, keep ) );
      }

      @Override
      public void create( NativeConnectionService.Request r ) {
        svc.create( r );
      }

      @Override
      public void delete( String connection ) {
        svc.list().stream().filter( v -> v.name.equals( connection ) ).findFirst()
          .ifPresent( v -> svc.delete( v.id, true ) );
      }

      @Override
      public void deleteFile( String path ) {
      }

      @Override
      public String user() {
        return "admin";
      }

      @Override
      public void audit( String line ) {
        audit.add( line );
      }

      @Override
      public void pause( long millis ) {
        // no pause against a local server
      }

      @Override
      public long now() {
        return System.currentTimeMillis();
      }
    };
  }

  @Test
  public void theRestConnectorReadsWhatTheApiConnectionReadAndTheDatasetsMove() throws Exception {
    Report check = move.runNow( State.CHECKING );
    for ( ApiConnectionMove.DatasetItem d : check.getDatasets() ) {
      assertEquals( d.getId() + ": " + d.getDetail(), ApiConnectionMove.Result.SAME, d.getResult() );
    }
    assertTrue( svc.list().isEmpty() ); // a check makes nothing

    Report moved = move.runNow( State.MOVING );
    assertEquals( 2, moved.getMoved() );
    NativeConnectionService.View c = svc.list().get( 0 );
    assertEquals( "Shop", c.name );
    assertEquals( Integer.valueOf( 120 ), c.timeoutSeconds );

    // the moved datasets read through the REST connection, as their owners
    for ( String id : List.of( "orders", "rates" ) ) {
      DatasetDefinition d = store.load( id ).get().getDefinition();
      RemoteSource r = d.getSource().getFile().getRemote();
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      long rows = reader.load( r, d.getOwner(), d.getName(), out, 1024 * 1024 );
      assertEquals( id.equals( "orders" ) ? 2 : 3, rows );
      if ( id.equals( "orders" ) ) {
        String csv = out.toString( StandardCharsets.UTF_8 );
        assertTrue( csv, csv.startsWith( "\"id\",\"total\",\"customer.city\",\"status\"" ) );
        assertTrue( csv, csv.contains( "\"Oslo\"" ) && csv.contains( "status=open" ) );
      }
    }
    assertTrue( seen.contains( "/v1/orders?status=open" ) );

    // undo puts them back and removes the connection; the old way still reads
    assertEquals( 2, move.undo() );
    assertTrue( svc.list().isEmpty() );
    assertEquals( "Shop", store.load( "orders" ).get().getDefinition().getSource().getFile().getRemote()
      .getApiConnection() );
    for ( String line : audit ) {
      assertFalse( line, line.contains( TOKEN ) );
    }
  }
}
