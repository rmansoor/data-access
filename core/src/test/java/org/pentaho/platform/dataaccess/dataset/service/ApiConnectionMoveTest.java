/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileFormat;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.NativeTable;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RemoteSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.CantMap;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.DatasetItem;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.Moved;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.Report;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.Result;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.SignIn;
import org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.State;
import org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.source.RowsSample;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-1055: moving datasets on API connections to the REST connector. */
public class ApiConnectionMoveTest {
  private static final String TOKEN = "s3cr3t-t0ken-value";
  private static final String KEY = "k3y-value-never-shown";
  private static final ObjectMapper JSON = new ObjectMapper();

  private final InMemoryDatasetStore store = new InMemoryDatasetStore();
  private final List<ApiConnection> apis = new ArrayList<>();
  private final Map<String, NativeConnectionService.Request> created = new LinkedHashMap<>();
  private final List<String> deleted = new ArrayList<>();
  private final List<String> deletedFiles = new ArrayList<>();
  private final List<String> audit = new ArrayList<>();
  private final List<String> calls = new ArrayList<>();
  private final List<Long> pauses = new ArrayList<>();
  /** What each path answers, the old way and the new way. */
  private final Map<String, RowsSample> oldRows = new HashMap<>();
  private final Map<String, RowsSample> newRows = new HashMap<>();
  private final long[] clock = { 1_800_000_000_000L };
  private boolean rest = true;
  /** How long each read takes on the test clock. */
  private long readMs = 1000;
  /** Runs during each new-way read. */
  private Runnable duringNewRead = () -> { };
  private ApiConnectionMove move;

  @Before
  public void setUp() {
    move = new ApiConnectionMove( new ApiConnectionMove.Environment() {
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
        return rest;
      }

      @Override
      public Set<String> connectionNames() {
        return new HashSet<>( created.keySet() );
      }

      @Override
      public long maxBytes() {
        return 50L * 1024 * 1024;
      }

      @Override
      public RowsSample readOld( ApiConnection c, String url, String jsonPath, int keep ) throws IOException {
        calls.add( "old " + c.getName() + " " + url );
        clock[ 0 ] += readMs;
        RowsSample r = oldRows.get( url );
        if ( r == null ) {
          throw new IOException( "HTTP 500" );
        }
        return r;
      }

      @Override
      public RowsSample readNew( NativeConnectionService.Request r, NativeTable table, int keep ) {
        calls.add( "new " + table.getName() );
        clock[ 0 ] += readMs;
        duringNewRead.run();
        try {
          for ( JsonNode res : JSON.readTree( r.settings.get( "resources" ) ) ) {
            if ( res.get( "name" ).asText().equals( table.getName() ) ) {
              return newRows.get( res.get( "path" ).asText() );
            }
          }
        } catch ( IOException e ) {
          throw new IllegalStateException( e );
        }
        throw new IllegalStateException( "no resource " + table.getName() );
      }

      @Override
      public void create( NativeConnectionService.Request r ) {
        created.put( r.name, r );
      }

      @Override
      public void delete( String connection ) {
        deleted.add( connection );
        created.remove( connection );
      }

      @Override
      public void deleteFile( String path ) {
        deletedFiles.add( path );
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
        pauses.add( millis );
      }

      @Override
      public long now() {
        return clock[ 0 ];
      }
    }, new AtomicReference<>() );
  }

  private static ApiConnection api( String name, String baseUrl, String... headers ) {
    Map<String, String> h = new LinkedHashMap<>();
    for ( int i = 0; i < headers.length; i += 2 ) {
      h.put( headers[ i ], headers[ i + 1 ] );
    }
    return new ApiConnection( name, baseUrl, h );
  }

  private StoredDataset dataset( String id, String owner, String connection, String url, String jsonPath ) {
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
    r.setApiConnection( connection );
    r.setUrl( url );
    f.setRemote( r );
    s.setFile( f );
    d.setSource( s );
    return store.create( d );
  }

  private static RowsSample rows( String... csvRows ) {
    List<String> columns = List.of( csvRows[ 0 ].split( "," ) );
    List<List<String>> out = new ArrayList<>();
    for ( int i = 1; i < csvRows.length; i++ ) {
      out.add( List.of( csvRows[ i ].split( ",", -1 ) ) );
    }
    return new RowsSample( columns, out, out.size() );
  }

  // ---- mapping -------------------------------------------------------------------------------------------------------

  @Test
  public void signInsMapToTheRestConnectorsOwn() throws CantMap {
    assertEquals( SignIn.NONE, ApiConnectionMove.map( api( "a", "https://api.example.com/v1" ) ).signIn );
    ApiConnectionMove.Mapping bearer = ApiConnectionMove.map( api( "b", "https://api.example.com",
      "Authorization", "Bearer " + TOKEN ) );
    assertEquals( SignIn.TOKEN, bearer.signIn );
    assertEquals( TOKEN, bearer.secrets.get( "token" ) );
    String basic = Base64.getEncoder().encodeToString( "ann:pa:ss".getBytes( StandardCharsets.UTF_8 ) );
    ApiConnectionMove.Mapping password = ApiConnectionMove.map( api( "c", "https://api.example.com",
      "Authorization", "Basic " + basic ) );
    assertEquals( SignIn.PASSWORD, password.signIn );
    assertEquals( "ann", password.settings.get( "user" ) );
    assertEquals( "pa:ss", password.secrets.get( "password" ) );
    ApiConnectionMove.Mapping key = ApiConnectionMove.map( api( "d", "https://api.example.com", "X-Api-Key", KEY ) );
    assertEquals( SignIn.API_KEY, key.signIn );
    assertEquals( "X-Api-Key", key.settings.get( "apiKeyHeader" ) );
    assertEquals( KEY, key.secrets.get( "apiKey" ) );
    assertEquals( "https://api.example.com", key.settings.get( "baseUrl" ) );
    // a sign-in over plain http only to this computer
    assertEquals( SignIn.TOKEN, ApiConnectionMove.map( api( "e", "http://localhost:8080",
      "Authorization", "Bearer x" ) ).signIn );
  }

  @Test
  public void whatTheRestConnectorCantSendStaysWithAReason() {
    cant( api( "two", "https://api.example.com", "X-Api-Key", KEY, "X-Tenant", "t1" ), "sends 2 headers" );
    cant( api( "cookie", "https://api.example.com", "Cookie", "session=1" ), "can't send its header Cookie" );
    cant( api( "plain", "http://api.example.com", "X-Api-Key", KEY ), "only over https" );
    cant( api( "ftp", "ftp://files.example.com" ), "isn't an http or https address" );
    cant( api( "query", "https://api.example.com/v1?tenant=1" ), "has a query" );
  }

  private static void cant( ApiConnection c, String why ) {
    try {
      ApiConnectionMove.map( c );
      fail( c.getName() + " should not map" );
    } catch ( CantMap e ) {
      assertTrue( e.getMessage(), e.getMessage().contains( why ) );
      assertFalse( e.getMessage().contains( KEY ) );
    }
  }

  @Test
  public void rowPathsBecomeTheConnectorsSyntax() throws CantMap {
    assertEquals( "$", ApiConnectionMove.rows( null ) );
    assertEquals( "$", ApiConnectionMove.rows( "$" ) );
    assertEquals( "$.data.items", ApiConnectionMove.rows( "data.items" ) );
    assertEquals( "$.data.items", ApiConnectionMove.rows( "$.data.items[*]" ) );
    try {
      ApiConnectionMove.rows( "$.groups[*].members" );
      fail();
    } catch ( CantMap e ) {
      assertTrue( e.getMessage().contains( "can't point at" ) );
    }
  }

  /** CWBA-1064: an answer that is itself the list moves, with its rows at the answer's top. */
  @Test
  public void aTopLevelListIsTheWholeAnswer() throws CantMap {
    for ( String path : List.of( "[*]", "$[*]", "[]", "$[]", " [*] " ) ) {
      assertEquals( path, "$", ApiConnectionMove.rows( path ) );
    }
    for ( String path : List.of( "[*][*]", "$[*][*]", "$[*].items" ) ) {
      try {
        ApiConnectionMove.rows( path );
        fail( path );
      } catch ( CantMap e ) {
        assertTrue( e.getMessage().contains( "can't point at" ) );
      }
    }

    apis.add( api( "Shop", "https://api.example.com" ) );
    dataset( "stock", "bob", "Shop", "/stock", "[*]" );
    Report plan = move.plan();
    assertEquals( Result.NOT_CHECKED, item( plan, "stock" ).getResult() );
    assertEquals( "stock", item( plan, "stock" ).getResource() );

    oldRows.put( "/stock", rows( "sku,onHand", "S1,3", "S2,6" ) );
    newRows.put( "/stock", rows( "sku,onHand", "S1,3", "S2,6" ) );
    Report r = move.runNow( State.MOVING );
    assertEquals( Moved.MOVED, item( r, "stock" ).getMoved() );
    assertTrue( created.get( "Shop" ).settings.get( "resources" ).contains( "\"rows\":\"$\"" ) );
  }

  @Test
  public void pathsAndNamesAreSplitAndKeptApart() {
    ApiConnectionMove.Split s = ApiConnectionMove.split( "/v1/orders%20open?status=open&page=2" );
    assertEquals( "/v1/orders open", s.path() );
    assertEquals( Map.of( "status", "open", "page", "2" ), s.query() );
    Set<String> taken = new HashSet<>();
    assertEquals( "orders", ApiConnectionMove.resourceName( "/v1/orders", taken ) );
    assertEquals( "orders 2", ApiConnectionMove.resourceName( "/v2/orders/", taken ) );
    assertEquals( "Stripe (REST)", ApiConnectionMove.connectionName( "Stripe", Set.of( "stripe" ) ) );
    assertEquals( "Stripe", ApiConnectionMove.connectionName( "Stripe", Set.of() ) );
  }

  // ---- plan ----------------------------------------------------------------------------------------------------------

  @Test
  public void thePlanCountsTheCallsAndCallsNothing() {
    apis.add( api( "Shop", "https://api.example.com", "Authorization", "Bearer " + TOKEN ) );
    apis.add( api( "Two", "https://two.example.com", "X-A", "1", "X-B", "2" ) );
    dataset( "orders", "ann", "Shop", "/orders?status=open", "$.data" );
    dataset( "items", "bob", "Shop", "/items", null );
    dataset( "other", "ann", "Two", "/x", null );
    StoredDataset csv = dataset( "csv", "ann", "Shop", "/export.csv", null );
    csv.getDefinition().getSource().getFile().setFormat( FileFormat.CSV );
    store.update( csv.getDefinition(), csv.getVersion() );

    Report plan = move.plan();
    assertEquals( State.PLAN, plan.getState() );
    assertTrue( calls.isEmpty() );
    assertEquals( 4, plan.getDatasets().size() );
    assertEquals( 6, plan.getCalls() ); // two datasets: the old read, then the REST columns and rows
    assertEquals( Result.CANT_MAP, item( plan, "other" ).getResult() );
    assertTrue( item( plan, "other" ).getDetail().contains( "2 headers" ) );
    assertTrue( item( plan, "csv" ).getDetail().contains( "JSON only" ) );
    assertEquals( List.of( "status" ), item( plan, "orders" ).getQuery() );
    assertEquals( "Shop", plan.getConnections().get( 0 ).getMoveTo() );
    assertEquals( SignIn.TOKEN, plan.getConnections().get( 0 ).getSignIn() );
    assertFalse( plan.getConnections().get( 1 ).isCanMove() );
  }

  @Test
  public void withoutTheRestConnectorNothingCanMove() {
    rest = false;
    apis.add( api( "Shop", "https://api.example.com" ) );
    dataset( "orders", "ann", "Shop", "/orders", null );
    Report plan = move.plan();
    assertFalse( plan.isRestInstalled() );
    assertEquals( Result.CANT_MAP, plan.getDatasets().get( 0 ).getResult() );
    assertEquals( 0, plan.getCalls() );
  }

  // ---- check ---------------------------------------------------------------------------------------------------------

  @Test
  public void aCheckComparesBothReadsOneAtATimeAndChangesNothing() {
    apis.add( api( "Shop", "https://api.example.com", "Authorization", "Bearer " + TOKEN ) );
    dataset( "orders", "ann", "Shop", "/orders", null );
    dataset( "prices", "bob", "Shop", "/prices", null );
    oldRows.put( "/orders", rows( "id,total", "1,1.50", "2,3" ) );
    newRows.put( "/orders", rows( "id,total", "1,1.5", "2,3.00" ) );
    oldRows.put( "/prices", rows( "sku,price", "a,10", "b,secret-price-77" ) );
    newRows.put( "/prices", rows( "sku,price", "a,10", "b,99" ) );

    Report r = move.runNow( State.CHECKING );
    assertEquals( State.DONE, r.getState() );
    assertEquals( Result.SAME, item( r, "orders" ).getResult() );
    assertEquals( "2 rows, 2 columns", item( r, "orders" ).getDetail() );
    assertEquals( Result.DIFFERS, item( r, "prices" ).getResult() );
    assertEquals( "row 2 differs in column price", item( r, "prices" ).getDetail() );
    assertEquals( List.of( "old Shop /orders", "new orders", "old Shop /prices", "new prices" ), calls );
    assertEquals( 3, pauses.size() ); // between each two reads
    assertTrue( created.isEmpty() );
    assertNull( store.load( "orders" ).get().getDefinition().getSource().getFile().getApiMove() );
  }

  @Test
  public void aCheckStopsAtItsTimeLimit() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    for ( int i = 0; i < 3; i++ ) {
      dataset( "d" + i, "ann", "Shop", "/d" + i, null );
      oldRows.put( "/d" + i, rows( "a", "1" ) );
      newRows.put( "/d" + i, rows( "a", "1" ) );
    }
    // the first dataset's two reads use up the run's time
    readMs = ApiConnectionMove.MAX_RUN_MS / 2;
    Report r = move.runNow( State.CHECKING );
    assertTrue( r.isStoppedEarly() );
    assertEquals( 2, calls.size() );
    assertEquals( Result.SAME, item( r, "d0" ).getResult() );
    assertEquals( Result.NOT_CHECKED, item( r, "d2" ).getResult() );
  }

  @Test
  public void aFailedReadIsReportedWithoutStoppingTheRest() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    dataset( "broken", "ann", "Shop", "/broken", null );
    dataset( "fine", "ann", "Shop", "/fine", null );
    oldRows.put( "/fine", rows( "a", "1" ) );
    newRows.put( "/fine", rows( "a", "1" ) );
    Report r = move.runNow( State.CHECKING );
    assertEquals( Result.FAILS, item( r, "broken" ).getResult() );
    assertEquals( Result.SAME, item( r, "fine" ).getResult() );
  }

  // ---- move, undo, finish ------------------------------------------------------------------------------------------

  @Test
  public void aMoveMakesTheConnectionForItsOwnersAndSwitchesOnlyTheSame() throws Exception {
    apis.add( api( "Shop", "https://api.example.com/v1", "X-Api-Key", KEY ) );
    dataset( "orders", "ann", "Shop", "/orders?status=open", "$.data" );
    dataset( "prices", "bob", "Shop", "/prices", null );
    oldRows.put( "/orders?status=open", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    oldRows.put( "/prices", rows( "sku", "a" ) );
    newRows.put( "/prices", rows( "sku", "b" ) );

    Report r = move.runNow( State.MOVING );
    assertEquals( Moved.MOVED, item( r, "orders" ).getMoved() );
    assertEquals( Moved.NO, item( r, "prices" ).getMoved() );
    NativeConnectionService.Request c = created.get( "Shop" );
    assertEquals( "rest", c.connector );
    assertEquals( Integer.valueOf( 120 ), c.timeoutSeconds );
    assertEquals( "1", c.settings.get( "maxPages" ) );
    assertEquals( "50", c.settings.get( "maxResponseMB" ) );
    assertEquals( "X-Api-Key", c.settings.get( "apiKeyHeader" ) );
    assertEquals( KEY, c.secrets.get( "apiKey" ) );
    JsonNode res = JSON.readTree( c.settings.get( "resources" ) );
    assertEquals( 1, res.size() );
    assertEquals( "/orders", res.get( 0 ).get( "path" ).asText() );
    assertEquals( "open", res.get( 0 ).get( "query" ).get( "status" ).asText() );
    assertEquals( "$.data", res.get( 0 ).get( "rows" ).asText() );
    // read for the owners of what moved only
    assertEquals( 1, c.shares.size() );
    assertEquals( "ann", c.shares.get( 0 ).name );
    assertEquals( Set.of( "READ" ), c.shares.get( 0 ).access );
    assertEquals( List.of( "ann" ), r.getConnections().get( 0 ).getReadersAfter() );

    DatasetDefinition moved = store.load( "orders" ).get().getDefinition();
    RemoteSource now = moved.getSource().getFile().getRemote();
    assertEquals( "Shop", now.getNativeConnection() );
    assertEquals( "orders", now.getNativeTable().getName() );
    assertNull( now.getApiConnection() );
    assertEquals( "Shop", moved.getSource().getFile().getApiMove().getApiConnection() );
    assertEquals( "/orders?status=open", moved.getSource().getFile().getApiMove().getUrl() );
    assertEquals( "Shop", store.load( "prices" ).get().getDefinition().getSource().getFile().getRemote()
      .getApiConnection() );
    assertEquals( 1, move.plan().getPending() );
  }

  /** CWBA-1065: a moved dataset holds no file until the REST connection fetches one; the API connection's is kept. */
  @Test
  public void theMoveSetsTheApiConnectionsFileAsideAndUndoPutsItBack() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    fetched( dataset( "orders", "ann", "Shop", "/orders", "orders[*]" ), "orders-1-api.json" );
    oldRows.put( "/orders", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    move.runNow( State.MOVING );

    FileSource f = store.load( "orders" ).get().getDefinition().getSource().getFile();
    assertNull( f.getPath() ); // nothing reads the API's answer without its JSON path
    assertNull( f.getOriginalName() );
    assertNull( f.getRemote().getLastFile() );
    assertEquals( "orders-1-api.json", f.getApiMove().getFile() );
    assertEquals( "/orders", f.getApiMove().getLastFile().getName() );

    assertEquals( 1, move.undo() );
    f = store.load( "orders" ).get().getDefinition().getSource().getFile();
    assertEquals( "orders-1-api.json", f.getPath() );
    assertEquals( "orders.json", f.getOriginalName() );
    assertEquals( "/orders", f.getRemote().getLastFile().getName() );
    assertEquals( "orders[*]", f.getJsonPath() );
    assertTrue( deletedFiles.isEmpty() );
  }

  /** CWBA-1065: a file fetched through REST after the move doesn't fit the JSON path undo puts back. */
  @Test
  public void undoAfterAFetchThroughRestDeletesThatFile() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    fetched( dataset( "orders", "ann", "Shop", "/orders", "orders[*]" ), "orders-1-api.json" );
    oldRows.put( "/orders", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    move.runNow( State.MOVING );
    fetched( store.load( "orders" ).get(), "orders-2-rest.json" ); // the owner fetched through REST

    move.undo();
    FileSource f = store.load( "orders" ).get().getDefinition().getSource().getFile();
    assertEquals( "orders-1-api.json", f.getPath() );
    assertEquals( List.of( "orders-2-rest.json" ), deletedFiles );
  }

  /** CWBA-1065: finishing deletes the API connection's file, never the one the dataset reads now. */
  @Test
  public void finishDeletesTheApiConnectionsFile() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    fetched( dataset( "orders", "ann", "Shop", "/orders", "orders[*]" ), "orders-1-api.json" );
    oldRows.put( "/orders", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    move.runNow( State.MOVING );
    fetched( store.load( "orders" ).get(), "orders-2-rest.json" );

    move.finish();
    FileSource f = store.load( "orders" ).get().getDefinition().getSource().getFile();
    assertEquals( "orders-2-rest.json", f.getPath() );
    assertNull( f.getApiMove() );
    assertEquals( List.of( "orders-1-api.json" ), deletedFiles );
  }

  /** As a fetch leaves a dataset: its stored file, the file's name and when it was fetched. */
  private StoredDataset fetched( StoredDataset sd, String stored ) {
    DatasetDefinition d = sd.getDefinition();
    FileSource f = d.getSource().getFile();
    f.setPath( stored );
    f.setOriginalName( "orders.json" );
    RemoteSource r = f.getRemote();
    r.setLastFile( new DatasetDefinition.RemoteFile( r.getUrl() != null ? r.getUrl() : "Shop: orders", "2026-12-26T12:00:00Z",
      100L, "2026-12-26T12:00:00Z" ) );
    return store.update( d, sd.getVersion() );
  }

  @Test
  public void undoPutsTheDatasetsBackAndDeletesWhatTheMoveMade() {
    apis.add( api( "Shop", "https://api.example.com", "Authorization", "Bearer " + TOKEN ) );
    dataset( "orders", "ann", "Shop", "/orders", "data" );
    oldRows.put( "/orders", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    move.runNow( State.MOVING );

    assertEquals( 1, move.undo() );
    FileSource f = store.load( "orders" ).get().getDefinition().getSource().getFile();
    assertEquals( "Shop", f.getRemote().getApiConnection() );
    assertEquals( "/orders", f.getRemote().getUrl() );
    assertEquals( "data", f.getJsonPath() );
    assertNull( f.getRemote().getNativeConnection() );
    assertNull( f.getApiMove() );
    assertEquals( List.of( "Shop" ), deleted );
    assertEquals( 1, apis.size() );
  }

  @Test
  public void finishRemovesOnlyApiConnectionsNothingReads() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    apis.add( api( "Mixed", "https://mixed.example.com" ) );
    dataset( "orders", "ann", "Shop", "/orders", null );
    dataset( "good", "ann", "Mixed", "/good", null );
    dataset( "bad", "ann", "Mixed", "/bad", null );
    oldRows.put( "/orders", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    oldRows.put( "/good", rows( "id", "1" ) );
    newRows.put( "/good", rows( "id", "1" ) );
    oldRows.put( "/bad", rows( "id", "1" ) );
    newRows.put( "/bad", rows( "id", "2" ) );
    move.runNow( State.MOVING );

    assertEquals( List.of( "Shop" ), move.plan().getFinishRemoves() );
    assertEquals( 2, move.finish() );
    assertTrue( move.plan().getFinishRemoves().isEmpty() );
    assertEquals( List.of( "Mixed" ), apis.stream().map( ApiConnection::getName ).toList() );
    assertNull( store.load( "orders" ).get().getDefinition().getSource().getFile().getApiMove() );
    assertEquals( 0, move.undo() ); // nothing left to undo
  }

  /** CWBA-1066: the report read after a move says what finishing would remove, not what it said before the move. */
  @Test
  public void theStatusAfterAMoveSaysWhatFinishingWouldRemove() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    apis.add( api( "Mixed", "https://mixed.example.com" ) );
    dataset( "orders", "ann", "Shop", "/orders", null );
    dataset( "good", "ann", "Mixed", "/good", null );
    dataset( "bad", "ann", "Mixed", "/bad", null );
    oldRows.put( "/orders", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    oldRows.put( "/good", rows( "id", "1" ) );
    newRows.put( "/good", rows( "id", "1" ) );
    oldRows.put( "/bad", rows( "id", "1" ) );
    newRows.put( "/bad", rows( "id", "2" ) );

    Report r = move.runNow( State.MOVING );
    assertEquals( State.DONE, r.getState() );
    assertEquals( List.of( "Shop" ), r.getFinishRemoves() ); // the run's own report, once done
    assertEquals( 2, r.getPending() );
    Report status = move.status().get();
    assertEquals( List.of( "Shop" ), status.getFinishRemoves() );
    assertEquals( 2, status.getPending() );

    // what the status says is what finish does
    List<String> said = move.status().get().getFinishRemoves();
    move.finish();
    List<String> gone = new ArrayList<>( List.of( "Shop", "Mixed" ) );
    gone.removeAll( apis.stream().map( ApiConnection::getName ).toList() );
    assertEquals( said, gone );

    // and afterwards it says nothing is left
    assertTrue( move.status().get().getFinishRemoves().isEmpty() );
    assertEquals( 0, move.status().get().getPending() );
  }

  /** CWBA-1066: an undo after the run is seen too. */
  @Test
  public void theStatusAfterAnUndoSaysNothingIsLeftToFinish() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    dataset( "orders", "ann", "Shop", "/orders", null );
    oldRows.put( "/orders", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    move.runNow( State.MOVING );
    assertEquals( List.of( "Shop" ), move.status().get().getFinishRemoves() );

    move.undo();
    assertTrue( move.status().get().getFinishRemoves().isEmpty() );
    assertEquals( 0, move.status().get().getPending() );
  }

  @Test
  public void aDatasetChangedMeanwhileIsSkipped() {
    apis.add( api( "Shop", "https://api.example.com" ) );
    dataset( "orders", "ann", "Shop", "/orders", null );
    oldRows.put( "/orders", rows( "id", "1" ) );
    newRows.put( "/orders", rows( "id", "1" ) );
    duringNewRead = () -> { // someone saves the dataset while the move reads it
      StoredDataset sd = store.load( "orders" ).get();
      sd.getDefinition().setDescription( "edited" );
      store.update( sd.getDefinition(), sd.getVersion() );
    };
    Report r = move.runNow( State.MOVING );
    assertEquals( Moved.SKIPPED, item( r, "orders" ).getMoved() );
  }

  @Test
  public void noSecretOrValueLeavesInTheReportOrTheAuditLines() throws Exception {
    apis.add( api( "Shop", "https://api.example.com", "Authorization", "Bearer " + TOKEN ) );
    apis.add( api( "Keyed", "https://keyed.example.com", "X-Api-Key", KEY ) );
    dataset( "prices", "bob", "Shop", "/prices?token=query-secret-1", null );
    dataset( "keyed", "ann", "Keyed", "/k", null );
    oldRows.put( "/prices?token=query-secret-1", rows( "sku,price", "a,secret-price-77" ) );
    newRows.put( "/prices", rows( "sku,price", "a,secret-price-78" ) );
    oldRows.put( "/k", rows( "v", "row-value-1" ) );
    newRows.put( "/k", rows( "v", "row-value-1" ) );
    Report r = move.runNow( State.MOVING );
    String all = DatasetJson.mapper().writeValueAsString( r ) + String.join( "\n", audit )
      + DatasetJson.mapper().writeValueAsString( move.plan() );
    for ( String secret : List.of( TOKEN, KEY, "query-secret-1", "secret-price-77", "secret-price-78", "row-value-1" ) ) {
      assertFalse( secret + " leaked", all.contains( secret ) );
    }
    assertTrue( all.contains( "row 1 differs in column price" ) );
  }

  @Test
  public void rowsAreComparedAsTextOrNumbers() {
    RowsSample a = rows( "a,b", "1.50,x", "2," );
    assertNull( a.compare( rows( "a,b", "1.5,x", "2.0," ) ) );
    assertEquals( "columns", a.compare( rows( "a,c", "1.5,x", "2," ) ).what() );
    assertEquals( "rows", a.compare( rows( "a,b", "1.5,x" ) ).what() );
    RowsSample.Difference d = a.compare( rows( "a,b", "1.5,y", "2," ) );
    assertEquals( 1, d.row() );
    assertEquals( "b", d.column() );
  }

  private static DatasetItem item( Report r, String id ) {
    return r.getDatasets().stream().filter( d -> d.getId().equals( id ) ).findFirst().orElseThrow();
  }
}
