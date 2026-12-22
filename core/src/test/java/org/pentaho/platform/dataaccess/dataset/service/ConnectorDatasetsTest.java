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

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.connector.FakeConnectors;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService;
import org.pentaho.platform.dataaccess.connector.NativeConnectionStore;
import org.pentaho.platform.dataaccess.connector.NativeDatasetReader;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.source.CsvSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.DatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionStore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-627: datasets read any native connector, staged into the staging database. A user without Read on the
 * connection can't create, preview or load such a dataset; a load (a refresh or a scheduled one) reads as the
 * dataset's owner with the same check, made again at each load; no connector error carries the connection's secret.
 */
public class ConnectorDatasetsTest {

  private static final String TOKEN = "tok-81c2-SECRET-04";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private final FakeConnectors connectors = new FakeConnectors();
  private final NativeConnectionStore.InMemory connections = new NativeConnectionStore.InMemory();
  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final List<String> audit = new ArrayList<>();
  private final DatasetJson json = new DatasetJson();
  private final InMemoryDatasetStore datasets = new InMemoryDatasetStore();

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:connector" + UUID.randomUUID(), "SA", "" );
    roles.put( "admin", List.of( "Administrator" ) );
    roles.put( "suzy", List.of( "Business Analyst", "Authenticated" ) );
    roles.put( "tiffany", List.of( "Power User", "Authenticated" ) );

    DatasetFiles files = new DatasetFiles( () -> folder.getRoot().toPath().resolve( "uploads" ), 10 * 1024 * 1024 );
    CsvSourceAdapter csv = new CsvSourceAdapter( files::locate, SourceLimits.standard() );
    org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider jdbc = TestConnections.pooled( db, "Staging" );
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Staging", () -> null );
    AtomicLong clock = new AtomicLong( 1_800_000_000_000L );
    CsvStager stager = new CsvStager( csv, jdbc, config::connection, config::schema, 1_000, clock::incrementAndGet );
    Path key = folder.getRoot().toPath().resolve( "secrets.key" );
    SourceAdapters sources = new SourceAdapters( List.of( csv ), stager, files ).withStaging( config, jdbc )
      .withPublisher( new InMemoryModelPublisher() )
      .withVfs( new VfsConnectionStore.InMemory(), new CloudSecrets( () -> key ), List::of, u -> roles.getOrDefault( u, List.of() ) )
      .withNative( connections, connectors, () -> roles.getOrDefault( user.get(), List.of() ).contains( "Administrator" ), audit::add );
    service = new DatasetService( datasets, new DatasetPermissions() {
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
        return roles.getOrDefault( user.get(), List.of() ).contains( "Administrator" );
      }

      @Override
      public Viewer viewer() {
        return new Viewer( user.get(), roles.getOrDefault( user.get(), List.of() ), a -> null );
      }
    }, user::get, new InMemoryDatasetSharing( user::get, List::of ), sources );
  }

  @After
  public void tearDown() throws Exception {
    db.close();
  }

  /** As admin: a connection on the fake connector, shared with the Business Analysts for Read. */
  private NativeConnectionService.View shop( String host ) {
    String was = user.getAndSet( "admin" );
    try {
      NativeConnectionService.Request r = new NativeConnectionService.Request();
      r.name = "Shop";
      r.connector = FakeConnectors.ID;
      r.settings = new LinkedHashMap<>( Map.of( "host", host ) );
      r.secrets = new LinkedHashMap<>( Map.of( "token", TOKEN ) );
      NativeConnectionService.ShareView s = new NativeConnectionService.ShareView();
      s.kind = "role";
      s.name = "Business Analyst";
      s.access = new java.util.TreeSet<>( List.of( "READ" ) );
      r.shares = List.of( s );
      return service.nativeConnections().create( r );
    } finally {
      user.set( was );
    }
  }

  private void revoke( NativeConnectionService.View c ) {
    String was = user.getAndSet( "admin" );
    try {
      NativeConnectionService.Request r = new NativeConnectionService.Request();
      r.settings = null;
      r.secrets = null;
      r.shares = List.of();
      service.nativeConnections().update( c.id, r );
    } finally {
      user.set( was );
    }
  }

  private static DatasetDefinition.NativeTable orders() {
    DatasetDefinition.NativeTable t = new DatasetDefinition.NativeTable();
    t.setNamespace( List.of( "shop" ) );
    t.setName( "orders" );
    return t;
  }

  private DatasetDefinition dataset() {
    return json.read( "{\"schemaVersion\":1,\"id\":\"orders\",\"name\":\"Orders\",\"source\":{\"type\":\"FILE\",\"file\":{\"format\":\"CSV\","
      + "\"headerRow\":true,\"remote\":{\"nativeConnection\":\"Shop\",\"nativeTable\":{\"namespace\":[\"shop\"],\"name\":\"orders\"}}}},"
      + "\"columns\":[{\"name\":\"id\",\"sourceName\":\"id\",\"type\":\"INTEGER\"},{\"name\":\"customer\",\"sourceName\":\"customer\",\"type\":\"STRING\"},"
      + "{\"name\":\"amount\",\"sourceName\":\"amount\",\"type\":\"DECIMAL\"},{\"name\":\"day\",\"sourceName\":\"day\",\"type\":\"DATE\"}]}" );
  }

  private static DatasetApiException refused( Runnable r ) {
    try {
      r.run();
    } catch ( DatasetApiException e ) {
      return e;
    }
    fail( "expected a refusal" );
    return null;
  }

  private int stagedRows( String id ) throws Exception {
    String table = datasets.load( id ).get().getDefinition().getSource().getFile().getStagingTable();
    try ( ResultSet rs = db.createStatement().executeQuery( "SELECT COUNT(*) FROM " + table ) ) {
      rs.next();
      return rs.getInt( 1 );
    }
  }

  @Test
  public void aSharedUserBrowsesPreviewsAndLoadsATableIntoStaging() throws Exception {
    shop( "api.example.com" );
    user.set( "suzy" );
    assertEquals( List.of( new NativeDatasetReader.Table( List.of( "shop" ), "orders" ) ), service.connectorTables( "Shop" ) );
    assertEquals( List.of( "id", "customer", "amount", "day" ), service.connectorColumns( "Shop", orders() ).stream()
      .map( NativeDatasetReader.ColumnInfo::name ).toList() );
    NativeDatasetReader.Preview p = service.connectorPreview( "Shop", orders(), 2 );
    assertEquals( 2, p.rows().size() );
    assertTrue( p.truncated() );
    assertEquals( List.of( "1", "c1", "1.50", "2026-01-02" ), p.rows().get( 0 ) );

    StoredDataset s = service.create( dataset() );
    DatasetService.Pulled pulled = service.pull( "orders", s.getVersion(), false );
    assertEquals( Long.valueOf( 3 ), pulled.file.getRows() );
    assertEquals( "Shop: shop.orders", pulled.file.getName() );

    connectors.rows = 5;
    DatasetRefresh r = service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE );
    assertEquals( r.getError(), DatasetRefresh.State.SUCCEEDED, r.getState() );
    assertEquals( Long.valueOf( 5 ), r.getRows() );
    assertEquals( 5, stagedRows( "orders" ) );
    assertFalse( json.write( datasets.load( "orders" ).get().getDefinition() ).contains( TOKEN ) );
  }

  // ---- (2) no access, no dataset: create, preview and load are all refused -------------------------------------------

  @Test
  public void aUserWithoutAccessToTheConnectionCantCreatePreviewOrLoadADatasetOnIt() {
    shop( "api.example.com" );
    user.set( "tiffany" );
    String notShared = refused( () -> service.connectorTables( "Shop" ) ).getMessage();
    assertEquals( 403, refused( () -> service.connectorTables( "Shop" ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> service.connectorColumns( "Shop", orders() ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> service.connectorPreview( "Shop", orders(), 10 ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> service.create( dataset() ) ).getCode().getStatus() );
    assertTrue( datasets.list().isEmpty() );
    assertEquals( "the same answer as for a connection that doesn't exist", notShared,
      refused( () -> service.connectorTables( "Nope" ) ).getMessage() );
    assertTrue( "nothing was opened", connectors.opened.isEmpty() );

    // nor can a dataset be made for an owner without access, by someone with it
    user.set( "suzy" );
    DatasetDefinition forTiffany = dataset();
    forTiffany.setOwner( "tiffany" );
    assertEquals( 403, refused( () -> service.create( forTiffany ) ).getCode().getStatus() );

    // and one stored without the check (an import, say) still doesn't load for her
    user.set( "tiffany" );
    DatasetDefinition d = dataset();
    d.setOwner( "tiffany" );
    StoredDataset s = datasets.create( d );
    assertEquals( 403, refused( () -> service.pull( "orders", s.getVersion(), false ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ) ).getCode().getStatus() );
    assertTrue( connectors.opened.isEmpty() );
  }

  @Test
  public void aLoadReadsAsTheOwnerWhoMustStillHaveAccessWhoeverStartsIt() {
    shop( "api.example.com" );
    user.set( "suzy" );
    StoredDataset s = service.create( dataset() );
    roles.put( "suzy", List.of( "Authenticated" ) );

    // the administrator may read every connection, but the dataset loads as its owner, who may not any more
    user.set( "admin" );
    DatasetApiException e = refused( () -> service.reload( "orders", DatasetRefresh.Trigger.USER ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertTrue( e.getMessage(), e.getMessage().contains( "its owner, suzy, may no longer use" ) );
    assertTrue( connectors.opened.isEmpty() );

    roles.put( "suzy", List.of( "Business Analyst" ) );
    assertEquals( DatasetRefresh.State.SUCCEEDED, service.reload( "orders", DatasetRefresh.Trigger.USER ).getState() );
    assertTrue( audit.stream().anyMatch( l -> l.startsWith( "user=suzy connection=Shop op=load result=ok" ) ) );
  }

  // ---- (d) fails closed: a share revoked between two scheduled loads refuses the next one -------------------------------

  @Test
  public void aShareRevokedMidScheduleRefusesTheNextLoadAndKeepsTheLastData() throws Exception {
    NativeConnectionService.View c = shop( "api.example.com" );
    user.set( "suzy" );
    service.create( dataset() );
    assertEquals( DatasetRefresh.State.SUCCEEDED, service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ).getState() );
    assertEquals( 3, stagedRows( "orders" ) );
    int opened = connectors.opened.size();

    revoke( c );

    connectors.rows = 7;
    DatasetApiException e = refused( () -> service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertEquals( "nothing was read", opened, connectors.opened.size() );
    DatasetRefresh last = service.refreshes( "orders" ).get( 0 );
    assertEquals( DatasetRefresh.State.FAILED, last.getState() );
    assertEquals( "the last load's rows stay", 3, stagedRows( "orders" ) );
  }

  // ---- (3) connector errors never carry the connection's secret ---------------------------------------------------------

  @Test
  public void aFailingConnectorsErrorReachesTheUserAndHistoryWithoutTheSecret() throws Exception {
    shop( "bad" );
    user.set( "suzy" );
    String preview = refused( () -> service.connectorPreview( "Shop", orders(), 5 ) ).getMessage();
    assertFalse( preview, preview.contains( TOKEN ) );
    assertTrue( preview, preview.contains( "refused by bad" ) );

    service.create( dataset() );
    DatasetApiException e = refused( () -> service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ) );
    assertEquals( DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
    assertFalse( e.getMessage(), e.getMessage().contains( TOKEN ) );
    assertTrue( "the cause, which has the secret, isn't kept", e.getCause() == null );
    DatasetRefresh failed = service.refreshes( "orders" ).get( 0 );
    assertEquals( DatasetRefresh.State.FAILED, failed.getState() );
    assertFalse( failed.getError(), failed.getError().contains( TOKEN ) );
    String everything = new ObjectMapper().writeValueAsString( service.refreshes( "orders" ) ) + audit
      + json.write( datasets.load( "orders" ).get().getDefinition() );
    assertFalse( everything, everything.contains( TOKEN ) );
  }

  @Test
  public void aFailingConnectorsErrorReachesTheServerLogWithoutTheSecret() throws Exception {
    shop( "bad" );
    user.set( "suzy" );
    List<String> logged;
    try ( org.pentaho.platform.dataaccess.dataset.LogCapture log = new org.pentaho.platform.dataaccess.dataset.LogCapture( "org.pentaho" ) ) {
      refused( () -> service.connectorPreview( "Shop", orders(), 5 ) );
      service.create( dataset() );
      refused( () -> service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ) );
      // and a connector that throws something unexpected, with the token in it
      String was = user.getAndSet( "admin" );
      NativeConnectionService.Request crash = new NativeConnectionService.Request();
      crash.settings = new LinkedHashMap<>( Map.of( "host", "crash" ) );
      crash.secrets = new LinkedHashMap<>( Map.of( "token", TOKEN ) );
      service.nativeConnections().update( service.nativeConnections().list().get( 0 ).id, crash );
      user.set( was );
      refused( () -> service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ) );
      logged = log.lines();
    }
    assertTrue( "the failures are logged: " + logged, logged.stream().anyMatch( l -> l.contains( "refused by bad" ) ) );
    assertTrue( "the unexpected one too: " + logged, logged.stream().anyMatch( l -> l.contains( "unexpected reply for Bearer" ) ) );
    for ( String line : logged ) {
      assertFalse( "the server log holds the secret: " + line, line.contains( TOKEN ) );
    }
  }

  // ---- the rest ----------------------------------------------------------------------------------------------------------

  @Test
  public void aConnectionDatasetsReadFromCantGoWithoutConfirmingOrBeRenamed() {
    NativeConnectionService.View c = shop( "api.example.com" );
    user.set( "suzy" );
    service.create( dataset() );
    user.set( "admin" );
    DatasetApiException e = refused( () -> service.nativeConnections().delete( c.id, false ) );
    assertEquals( DatasetApiException.Code.IN_USE, e.getCode() );
    assertTrue( e.getMessage(), e.getMessage().contains( "Orders" ) );
  }

  @Test
  public void aConnectorSourceNeedsItsTableAndNothingElse() {
    DatasetDefinition d = dataset();
    d.getSource().getFile().getRemote().setNativeTable( null );
    user.set( "suzy" );
    shop( "api.example.com" );
    StoredDataset s = service.create( d );
    DatasetApiException e = refused( () -> service.pull( "orders", s.getVersion(), false ) );
    assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
    assertEquals( "source.file.remote.nativeTable.name", e.getPath() );

    DatasetDefinition mixed = dataset();
    mixed.setId( "mixed" );
    mixed.getSource().getFile().getRemote().setFolder( "x" );
    StoredDataset m = service.create( mixed );
    assertEquals( DatasetApiException.Code.VALIDATION_FAILED,
      refused( () -> service.pull( "mixed", m.getVersion(), false ) ).getCode() );
  }

  @Test
  public void aTableLargerThanTheStagingCapFailsAndStagesNothing() {
    shop( "api.example.com" );
    user.set( "suzy" );
    service.create( dataset() );
    connectors.rows = 1_001;
    DatasetApiException e = refused( () -> service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE ) );
    assertTrue( e.getMessage(), e.getMessage().contains( "more than 1000 rows" ) );
    assertEquals( null, datasets.load( "orders" ).get().getDefinition().getSource().getFile().getStagingTable() );
  }
}
