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

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Capability;
import org.pentaho.platform.dataaccess.connector.FakeConnectors;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService;
import org.pentaho.platform.dataaccess.connector.NativeConnectionStore;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ConnectorOutput;
import org.pentaho.platform.dataaccess.dataset.LogCapture;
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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-628a: a dataset's rows written to a native connector table, now or after each load. Write on the connection is
 * needed by the caller and the owner, checked again at each write; only connectors that declare {@code write} are
 * written to, and REPLACE only by those that replace in one transaction; errors never carry the connection's secret.
 */
public class ConnectorWriteTest {

  private static final String TOKEN = "tok-55ab-SECRET-19";
  private static final String TARGET = "shop.copy";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private final FakeConnectors connectors = new FakeConnectors();
  private final NativeConnectionStore.InMemory connections = new NativeConnectionStore.InMemory();
  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final List<String> audit = new ArrayList<>();
  private final InMemoryDatasetStore datasets = new InMemoryDatasetStore();

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:write" + UUID.randomUUID(), "SA", "" );
    roles.put( "admin", List.of( "Administrator" ) );
    roles.put( "suzy", List.of( "Business Analyst" ) );
    roles.put( "tiffany", List.of( "Power User" ) );
    connectors.capabilities.add( Capability.WRITE );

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

  /** As admin: the connection "Warehouse", shared with the Business Analysts for the given access. */
  private NativeConnectionService.View warehouse( String host, String... access ) {
    String was = user.getAndSet( "admin" );
    try {
      NativeConnectionService.Request r = new NativeConnectionService.Request();
      r.name = "Warehouse";
      r.connector = FakeConnectors.ID;
      r.settings = new LinkedHashMap<>( Map.of( "host", host ) );
      r.secrets = new LinkedHashMap<>( Map.of( "token", TOKEN ) );
      r.shares = List.of( share( access ) );
      return service.nativeConnections().create( r );
    } finally {
      user.set( was );
    }
  }

  private static NativeConnectionService.ShareView share( String... access ) {
    NativeConnectionService.ShareView s = new NativeConnectionService.ShareView();
    s.kind = "role";
    s.name = "Business Analyst";
    s.access = new java.util.TreeSet<>( List.of( access ) );
    return s;
  }

  private void shareOnly( NativeConnectionService.View c, String... access ) {
    String was = user.getAndSet( "admin" );
    try {
      NativeConnectionService.Request r = new NativeConnectionService.Request();
      r.settings = null;
      r.secrets = null;
      r.shares = access.length == 0 ? List.of() : List.of( share( access ) );
      service.nativeConnections().update( c.id, r );
    } finally {
      user.set( was );
    }
  }

  private static ConnectorOutput output( ConnectorOutput.Mode mode, boolean afterLoad ) {
    ConnectorOutput o = new ConnectorOutput();
    o.setNativeConnection( "Warehouse" );
    DatasetDefinition.NativeTable t = new DatasetDefinition.NativeTable();
    t.setNamespace( List.of( "shop" ) );
    t.setName( "copy" );
    o.setNativeTable( t );
    o.setMode( mode );
    o.setAfterLoad( afterLoad );
    return o;
  }

  private static Column column( String name, ColumnType type ) {
    Column c = new Column();
    c.setName( name );
    c.setSourceName( name );
    c.setType( type );
    return c;
  }

  /** A dataset of every column type, from an uploaded CSV, staged; with the given output. */
  private StoredDataset loaded( ConnectorOutput output ) {
    DatasetDefinition d = new DatasetDefinition();
    d.setId( "orders" );
    d.setName( "Orders" );
    d.setColumns( new ArrayList<>( List.of( column( "id", ColumnType.INTEGER ), column( "customer", ColumnType.STRING ),
      column( "amount", ColumnType.DECIMAL ), column( "paid", ColumnType.BOOLEAN ), column( "day", ColumnType.DATE ),
      column( "at", ColumnType.TIMESTAMP ) ) ) );
    d.setConnectorOutput( output );
    StoredDataset s = service.create( d );
    s = service.uploadFile( "orders", s.getVersion(), "orders.csv", new ByteArrayInputStream(
      ( "id,customer,amount,paid,day,at\n1,Ann,10.50,true,2026-01-02,2026-01-02 08:30:00\n2,Bo,,false,2026-01-03,2026-01-03 09:00:00\n" )
        .getBytes( StandardCharsets.UTF_8 ) ) );
    return service.stage( "orders", s.getVersion() ).getDataset();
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

  // ---- writing, with every type ----------------------------------------------------------------------------------------

  @Test
  public void theRowsAreWrittenWithEveryTypeAndAppendAddsThem() {
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    loaded( output( ConnectorOutput.Mode.APPEND, false ) );
    assertNull( "nothing written until asked", connectors.written.get( TARGET ) );

    DatasetRefresh r = service.writeToConnector( "orders" );
    assertEquals( r.getError(), DatasetRefresh.State.SUCCEEDED, r.getState() );
    assertEquals( DatasetRefresh.Mode.WRITE, r.getMode() );
    assertEquals( Long.valueOf( 2 ), r.getRows() );
    List<Object[]> rows = connectors.written.get( TARGET );
    assertEquals( Arrays.asList( 1L, "Ann", new BigDecimal( "10.50" ), true, LocalDate.of( 2026, 1, 2 ),
      LocalDateTime.of( 2026, 1, 2, 8, 30 ) ), normalise( rows.get( 0 ) ) );
    assertNull( "a missing value stays missing", rows.get( 1 )[ 2 ] );
    assertEquals( false, rows.get( 1 )[ 3 ] );
    assertEquals( List.of( PortableType.INTEGER, PortableType.STRING, PortableType.DECIMAL, PortableType.BOOLEAN, PortableType.DATE,
      PortableType.TIMESTAMP ), connectors.writtenSchemas.get( TARGET ).columns().stream().map( c -> c.type() ).toList() );
    assertEquals( List.of( "id", "customer", "amount", "paid", "day", "at" ),
      connectors.writtenSchemas.get( TARGET ).columns().stream().map( c -> c.name() ).toList() );

    service.writeToConnector( "orders" );
    assertEquals( "APPEND adds", 4, connectors.written.get( TARGET ).size() );
    assertTrue( audit.stream().anyMatch( l -> l.startsWith( "user=suzy connection=Warehouse op=write result=ok" ) ) );
  }

  private static List<Object> normalise( Object[] row ) {
    List<Object> out = new ArrayList<>( Arrays.asList( row ) );
    if ( out.get( 2 ) instanceof BigDecimal b ) {
      out.set( 2, b.setScale( 2, java.math.RoundingMode.UNNECESSARY ) );
    }
    return out;
  }

  @Test
  public void afterEachLoadTheRowsAreWrittenAndTheLoadStaysTheReloadsAnswer() {
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    loaded( output( ConnectorOutput.Mode.APPEND, true ) );
    assertEquals( "the first load wrote", 2, connectors.written.get( TARGET ).size() );

    DatasetRefresh r = service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE );
    assertEquals( DatasetRefresh.Mode.LOAD, r.getMode() );
    assertEquals( 4, connectors.written.get( TARGET ).size() );
    DatasetRefresh last = service.refreshes( "orders" ).get( 0 );
    assertEquals( DatasetRefresh.Mode.WRITE, last.getMode() );
    assertEquals( DatasetRefresh.Trigger.SCHEDULE, last.getTrigger() );
    assertEquals( DatasetRefresh.State.SUCCEEDED, last.getState() );
  }

  // ---- Write, for the caller and the owner, at every write ---------------------------------------------------------------

  @Test
  public void aUserWithReadButNotWriteCantSetOrUseATarget() {
    warehouse( "dw.example.com", "READ" );
    user.set( "suzy" );
    DatasetApiException e = refused( () -> loaded( output( ConnectorOutput.Mode.APPEND, false ) ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertTrue( datasets.list().isEmpty() );
    assertTrue( audit.stream().anyMatch( l -> l.contains( "user=suzy connection=Warehouse op=check-write result=refused not-shared" ) ) );

    // one stored without the check (an import) still isn't written
    loaded( null );
    StoredDataset s = datasets.load( "orders" ).get();
    s.getDefinition().setConnectorOutput( output( ConnectorOutput.Mode.APPEND, false ) );
    datasets.update( s.getDefinition(), s.getVersion() );
    assertEquals( 403, refused( () -> service.writeToConnector( "orders" ) ).getCode().getStatus() );
    assertNull( connectors.written.get( TARGET ) );
    assertEquals( DatasetRefresh.State.FAILED, service.refreshes( "orders" ).get( 0 ).getState() );

    // an administrator may read every connection, but writes only where shared
    user.set( "admin" );
    DatasetDefinition d = new DatasetDefinition();
    d.setId( "admins" );
    d.setName( "Admins" );
    d.setConnectorOutput( output( ConnectorOutput.Mode.APPEND, false ) );
    assertEquals( 403, refused( () -> service.create( d ) ).getCode().getStatus() );
  }

  @Test
  public void aWriteShareRevokedBetweenTwoScheduledLoadsRefusesTheNextWriteButNotTheLoad() {
    NativeConnectionService.View c = warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    loaded( output( ConnectorOutput.Mode.APPEND, true ) );
    assertEquals( 2, connectors.written.get( TARGET ).size() );

    shareOnly( c, "READ" );

    DatasetRefresh load = service.reload( "orders", DatasetRefresh.Trigger.SCHEDULE );
    assertEquals( "the load is unaffected", DatasetRefresh.State.SUCCEEDED, load.getState() );
    assertEquals( "nothing more was written", 2, connectors.written.get( TARGET ).size() );
    DatasetRefresh write = service.refreshes( "orders" ).get( 0 );
    assertEquals( DatasetRefresh.Mode.WRITE, write.getMode() );
    assertEquals( DatasetRefresh.State.FAILED, write.getState() );
  }

  @Test
  public void aWriteRunsAsTheOwnerWhoMustStillHaveWriteWhoeverStartsIt() {
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    loaded( output( ConnectorOutput.Mode.APPEND, false ) );
    roles.put( "suzy", List.of() );
    roles.put( "admin", List.of( "Administrator", "Business Analyst" ) ); // the caller may write; the owner may not

    user.set( "admin" );
    DatasetApiException e = refused( () -> service.writeToConnector( "orders" ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertTrue( e.getMessage(), e.getMessage().contains( "its owner, suzy, may not write" ) );
    assertNull( connectors.written.get( TARGET ) );
  }

  // ---- what the connector declares ------------------------------------------------------------------------------------

  @Test
  public void aConnectorThatCantWriteIsNotWrittenTo() {
    connectors.capabilities.remove( Capability.WRITE );
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    DatasetApiException e = refused( () -> loaded( output( ConnectorOutput.Mode.APPEND, false ) ) );
    assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
    assertTrue( e.getMessage(), e.getMessage().contains( "can't write" ) );
  }

  @Test
  public void replaceIsOfferedOnlyByConnectorsThatReplaceInOneTransaction() {
    connectors.capabilities.add( Capability.REPLACE );
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    DatasetApiException e = refused( () -> loaded( output( ConnectorOutput.Mode.REPLACE, false ) ) );
    assertEquals( "connectorOutput.mode", e.getPath() );
    assertTrue( e.getMessage(), e.getMessage().contains( "one transaction" ) );

    connectors.capabilities.add( Capability.TRANSACTIONS );
    loaded( output( ConnectorOutput.Mode.REPLACE, false ) );
    service.writeToConnector( "orders" );
    service.writeToConnector( "orders" );
    assertEquals( "REPLACE swaps the rows", 2, connectors.written.get( TARGET ).size() );

    // a REPLACE that fails halfway leaves the table as it was, and says so
    connectors.failWriteAfter = 1;
    assertEquals( DatasetApiException.Code.SOURCE_FAILED, refused( () -> service.writeToConnector( "orders" ) ).getCode() );
    assertEquals( 2, connectors.written.get( TARGET ).size() );
    assertEquals( DatasetRefresh.State.FAILED, service.refreshes( "orders" ).get( 0 ).getState() );
  }

  // ---- UPSERT (CWBA-728) ---------------------------------------------------------------------------------------------------

  private static ConnectorOutput upsert( String... keys ) {
    ConnectorOutput o = output( ConnectorOutput.Mode.UPSERT, false );
    o.setKeys( new ArrayList<>( List.of( keys ) ) );
    return o;
  }

  @Test
  public void upsertIsOfferedOnlyByConnectorsThatDeclareIt() {
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    DatasetApiException e = refused( () -> loaded( upsert( "id" ) ) );
    assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
    assertEquals( "connectorOutput.mode", e.getPath() );
    assertTrue( e.getMessage(), e.getMessage().contains( "can't update rows by key" ) );
    assertTrue( datasets.list().isEmpty() );
  }

  @Test
  public void upsertMatchesRowsOnTheKeysAndAddsTheRest() throws Exception {
    connectors.capabilities.add( Capability.UPSERT );
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    StoredDataset s = loaded( upsert( "id" ) );
    assertEquals( Long.valueOf( 2 ), service.writeToConnector( "orders" ).getRows() );
    service.writeToConnector( "orders" );
    assertEquals( "the same rows twice: matched, not added", 2, connectors.written.get( TARGET ).size() );
    assertEquals( List.of( List.of( "id" ), List.of( "id" ) ), connectors.upsertKeys );

    // a new load: Ann's amount changes and Cy is new
    s = service.uploadFile( "orders", s.getVersion(), "orders.csv", new ByteArrayInputStream(
      ( "id,customer,amount,paid,day,at\n1,Ann,99.00,true,2026-01-02,2026-01-02 08:30:00\n3,Cy,5.00,true,2026-01-04,2026-01-04 10:00:00\n" )
        .getBytes( StandardCharsets.UTF_8 ) ) );
    service.stage( "orders", s.getVersion() );
    service.writeToConnector( "orders" );
    List<Object[]> rows = connectors.written.get( TARGET );
    assertEquals( 3, rows.size() );
    Map<Object, Object> amount = new HashMap<>();
    for ( Object[] r : rows ) {
      amount.put( r[ 0 ], r[ 2 ] == null ? null : ( (BigDecimal) r[ 2 ] ).setScale( 2, java.math.RoundingMode.UNNECESSARY ) );
    }
    assertEquals( new BigDecimal( "99.00" ), amount.get( 1L ) );
    assertNull( "Bo is kept as it was", amount.get( 2L ) );
    assertEquals( new BigDecimal( "5.00" ), amount.get( 3L ) );
    assertEquals( DatasetRefresh.State.SUCCEEDED, service.refreshes( "orders" ).get( 0 ).getState() );
  }

  @Test
  public void upsertNeedsKeysThatAreLoadedColumnsAndOtherModesTakeNone() {
    connectors.capabilities.add( Capability.UPSERT );
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    // a draft may be incomplete; the write (and publishing) checks the keys, and nothing is written
    assertProblem( upsert(), "connectorOutput.keys" );
    assertProblem( upsert( "nope" ), "connectorOutput.keys[0]" );
    assertProblem( upsert( "id", "id" ), "connectorOutput.keys[1]" );
    ConnectorOutput append = output( ConnectorOutput.Mode.APPEND, false );
    append.setKeys( new ArrayList<>( List.of( "id" ) ) );
    assertProblem( append, "connectorOutput.keys" );
    assertNull( connectors.written.get( TARGET ) );
    assertTrue( connectors.upsertKeys.isEmpty() );
  }

  private void assertProblem( ConnectorOutput o, String path ) {
    datasets.list().forEach( d -> datasets.delete( d.getDefinition().getId(), d.getVersion() ) );
    loaded( o );
    DatasetApiException e = refused( () -> service.writeToConnector( "orders" ) );
    assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
    assertTrue( e.getProblems().toString(), e.getProblems().stream().anyMatch( p -> p.getPath().equals( path ) ) );
  }

  @Test
  public void upsertNeedsWriteForTheCallerAndTheOwnerLikeAppend() {
    connectors.capabilities.add( Capability.UPSERT );
    NativeConnectionService.View c = warehouse( "dw.example.com", "READ" );
    user.set( "suzy" );
    assertEquals( 403, refused( () -> loaded( upsert( "id" ) ) ).getCode().getStatus() );

    shareOnly( c, "READ", "WRITE" );
    loaded( upsert( "id" ) );
    shareOnly( c, "READ" );
    assertEquals( 403, refused( () -> service.writeToConnector( "orders" ) ).getCode().getStatus() );
    assertNull( connectors.written.get( TARGET ) );
  }

  @Test
  public void aFailingUpsertNeverShowsTheSecretAndLeavesTheTable() {
    connectors.capabilities.add( Capability.UPSERT );
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    loaded( upsert( "id" ) );
    service.writeToConnector( "orders" );
    connectors.failWriteAfter = 1;
    DatasetApiException e = refused( () -> service.writeToConnector( "orders" ) );
    assertEquals( DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
    assertFalse( e.getMessage(), e.getMessage().contains( TOKEN ) );
    assertFalse( service.refreshes( "orders" ).get( 0 ).getError().contains( TOKEN ) );
    assertEquals( 2, connectors.written.get( TARGET ).size() );
  }

  // ---- errors never carry the secret -------------------------------------------------------------------------------------

  @Test
  public void aFailingWritesErrorReachesTheUserHistoryAuditAndLogWithoutTheSecret() {
    warehouse( "dw.example.com", "READ", "WRITE" );
    user.set( "suzy" );
    loaded( output( ConnectorOutput.Mode.APPEND, false ) );
    connectors.failWriteAfter = 1;
    List<String> logged;
    DatasetApiException e;
    try ( LogCapture log = new LogCapture( "org.pentaho" ) ) {
      e = refused( () -> service.writeToConnector( "orders" ) );
      logged = log.lines();
    }
    assertEquals( DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
    assertTrue( e.getMessage(), e.getMessage().contains( "refused for token" ) );
    assertFalse( e.getMessage(), e.getMessage().contains( TOKEN ) );
    assertNull( e.getCause() );
    String error = service.refreshes( "orders" ).get( 0 ).getError();
    assertFalse( error, error.contains( TOKEN ) );
    assertTrue( "logged: " + logged, logged.stream().anyMatch( l -> l.contains( "refused for token" ) ) );
    for ( String line : logged ) {
      assertFalse( line, line.contains( TOKEN ) );
    }
    for ( String line : audit ) {
      assertFalse( line, line.contains( TOKEN ) );
    }
  }
}
