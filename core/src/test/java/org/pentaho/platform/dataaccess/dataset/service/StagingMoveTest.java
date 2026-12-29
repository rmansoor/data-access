/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-413: moving datasets' uploaded data to the Datasets database, a dataset at a time. */
public class StagingMoveTest {
  private Connection hibernate;
  private Connection datasets;
  private Connection h2;
  private final Map<String, ConnectionProvider> connections = new HashMap<>();
  private final InMemoryDatasetStore store = new InMemoryDatasetStore();
  private final Set<String> loading = new HashSet<>();
  private final Set<String> gone = new HashSet<>();
  private final List<String> audit = new ArrayList<>();
  private final List<String> republished = new ArrayList<>();
  private final AtomicReference<StagingMove.Report> last = new AtomicReference<>();
  private String stagedInto;
  private int failBatchOnDatasets = -1;
  private StagingMove move;

  @Before
  public void setUp() throws Exception {
    hibernate = DriverManager.getConnection( "jdbc:hsqldb:mem:hib" + UUID.randomUUID(), "SA", "" );
    datasets = DriverManager.getConnection( "jdbc:hsqldb:mem:ds" + UUID.randomUUID(), "SA", "" );
    h2 = DriverManager.getConnection( "jdbc:h2:mem:h" + UUID.randomUUID(), "sa", "" );
    connections.put( "Hibernate", TestConnections.pooled( hibernate, "Hibernate" ) );
    connections.put( "Legacy", TestConnections.pooled( hibernate, "Legacy" ) );
    connections.put( "Datasets", TestConnections.pooled( datasets, "Datasets" ) );
    connections.put( "SameAsDatasets", TestConnections.pooled( datasets, "SameAsDatasets" ) );
    connections.put( "H2", TestConnections.pooled( h2, "H2" ) );
    AtomicLong clock = new AtomicLong( 1_800_000_000_000L );
    CsvStager stager = new CsvStager( null, this::open, () -> "Datasets", () -> null, 1000, clock::incrementAndGet );
    move = new StagingMove( new StagingMove.Environment() {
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
      public Connection open( String connection ) throws SQLException {
        return StagingMoveTest.this.open( connection );
      }

      @Override
      public boolean exists( String connection ) {
        return connections.containsKey( connection );
      }

      @Override
      public boolean loading( String id ) {
        return loading.contains( id );
      }

      @Override
      public Boolean reloadable( FileSource file ) {
        return !gone.contains( file.getPath() );
      }

      @Override
      public boolean canPublish() {
        return true;
      }

      @Override
      public void republish( DatasetDefinition d ) {
        republished.add( d.getId() + "@" + d.getSource().getConnection() + "/" + d.getSource().getFile().getStagingTable() );
      }

      @Override
      public void stageInto( String connection, String schema ) {
        stagedInto = connection;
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
      public CsvStager stager() {
        return stager;
      }

      @Override
      public List<String> wizardModels() {
        return List.of( "Old wizard upload" );
      }
    }, last );
  }

  @After
  public void tearDown() throws Exception {
    hibernate.close();
    datasets.close();
    h2.close();
  }

  private Connection open( String name ) throws SQLException {
    if ( "Datasets".equals( name ) && failBatchOnDatasets > 0 ) {
      return TestConnections.pooled( datasets, "Datasets", failBatchOnDatasets ).open( name );
    }
    ConnectionProvider p = connections.get( name );
    if ( p == null ) {
      throw new java.util.NoSuchElementException( name );
    }
    return p.open( name );
  }

  /** A dataset loaded from a file into {@code connection}'s table {@code DS_<ID>_<stamp>}, with {@code rows} rows. */
  private StoredDataset staged( String id, String connection, Connection db, int rows, boolean published ) throws SQLException {
    String table = "DS_" + id.toUpperCase() + "_LQ0000A1";
    try ( Statement s = db.createStatement() ) {
      s.execute( "CREATE TABLE " + table + " (\"id\" INTEGER NOT NULL, \"name\" VARCHAR(40), \"amount\" DECIMAL(12,2), \"day\" DATE)" );
      for ( int i = 1; i <= rows; i++ ) {
        s.execute( "INSERT INTO " + table + " VALUES (" + i + ", 'row " + i + "', " + i + ".25, DATE '2026-12-" + ( 1 + i % 28 ) + "')" );
      }
    }
    DatasetDefinition d = new DatasetDefinition();
    d.setId( id );
    d.setName( id );
    DatasetDefinition.Source s = new DatasetDefinition.Source();
    s.setType( SourceType.FILE );
    s.setConnection( connection );
    FileSource f = new FileSource();
    f.setPath( "uploads/" + id + ".csv" );
    f.setStagingTable( table );
    s.setFile( f );
    d.setSource( s );
    if ( published ) {
      DatasetDefinition.LegacyIds ids = new DatasetDefinition.LegacyIds();
      ids.setDomainId( id + ".xmi" );
      ids.setModelId( "MODEL_1" );
      ids.setCatalogName( id );
      d.setLegacy( ids );
    }
    return store.create( d );
  }

  private static long count( Connection c, String table ) throws SQLException {
    try ( Statement s = c.createStatement(); ResultSet r = s.executeQuery( "SELECT COUNT(*) FROM " + table ) ) {
      r.next();
      return r.getLong( 1 );
    }
  }

  private static boolean exists( Connection c, String table ) throws SQLException {
    try ( ResultSet r = c.getMetaData().getTables( null, null, table, new String[] { "TABLE" } ) ) {
      return r.next();
    }
  }

  private static StagingMove.Item item( StagingMove.Report r, String id ) {
    return r.getDatasets().stream().filter( i -> i.getId().equals( id ) ).findFirst().orElseThrow();
  }

  @Test
  public void aDryRunSaysWhatWouldMoveAndChangesNothing() throws Exception {
    staged( "orders", "Hibernate", hibernate, 3, true );
    staged( "lines", "Hibernate", hibernate, 5, false );
    gone.add( "uploads/lines.csv" );
    StoredDataset before = store.load( "orders" ).orElseThrow();

    StagingMove.Report plan = move.plan( "Datasets", null );
    assertEquals( StagingMove.State.DRY_RUN, plan.getState() );
    assertEquals( 2, plan.getDatasets().size() );
    assertEquals( Long.valueOf( 3 ), item( plan, "orders" ).getRows() );
    assertTrue( item( plan, "orders" ).isPublished() );
    assertTrue( item( plan, "orders" ).isCanMove() );
    assertEquals( "its data still moves", Boolean.FALSE, item( plan, "lines" ).getReloadable() );
    assertTrue( item( plan, "lines" ).isCanMove() );
    assertEquals( List.of( "Old wizard upload" ), plan.getWizardModels() );

    assertEquals( before.getVersion(), store.load( "orders" ).orElseThrow().getVersion() );
    assertFalse( exists( datasets, "DS_ORDERS_LQ0000A1" ) );
    assertTrue( audit.isEmpty() );
    assertNull( stagedInto );
    assertFalse( "a dry run isn't the last move", move.status().isPresent() );
  }

  @Test
  public void movesEachDatasetKeepsTheOldTableAndRepublishesUnderTheSameNames() throws Exception {
    staged( "orders", "Hibernate", hibernate, 1500, true ); // more than one batch
    staged( "lines", "Hibernate", hibernate, 2, false );
    staged( "kept", "Datasets", datasets, 1, false );

    StagingMove.Report done = move.runNow( "Datasets", null );
    assertEquals( StagingMove.State.DONE, done.getState() );
    assertEquals( 2, done.getMoved() );
    assertEquals( 0, done.getFailed() );
    assertEquals( "Already on Datasets", item( done, "kept" ).getReason() );

    DatasetDefinition orders = store.load( "orders" ).orElseThrow().getDefinition();
    assertEquals( "Datasets", orders.getSource().getConnection() );
    String copy = orders.getSource().getFile().getStagingTable();
    assertTrue( copy, CsvStager.isOwnTable( "orders", copy ) );
    assertEquals( 1500, count( datasets, copy ) );
    assertEquals( "the old table is kept", 1500, count( hibernate, "DS_ORDERS_LQ0000A1" ) );
    DatasetDefinition.MovedFrom from = orders.getSource().getFile().getMovedFrom();
    assertEquals( "Hibernate", from.getConnection() );
    assertEquals( "DS_ORDERS_LQ0000A1", from.getTable() );
    assertEquals( copy, from.getMovedTo() );
    assertEquals( "admin", from.getBy() );

    try ( Statement s = datasets.createStatement(); ResultSet r = s.executeQuery( "SELECT \"name\", \"amount\", \"day\" FROM " + copy
      + " WHERE \"id\" = 7" ) ) {
      assertTrue( r.next() );
      assertEquals( "row 7", r.getString( 1 ) );
      assertEquals( new java.math.BigDecimal( "7.25" ), r.getBigDecimal( 2 ) );
      assertEquals( java.sql.Date.valueOf( "2026-12-08" ), r.getDate( 3 ) );
    }
    assertEquals( List.of( "orders@Datasets/" + copy ), republished );
    assertEquals( "Datasets", stagedInto );
    assertEquals( "one line per dataset moved, and one for the move", 3, audit.size() );
    assertTrue( audit.get( 0 ), audit.get( 0 ).contains( "user=admin" ) && audit.get( 0 ).contains( "result=moved" )
      && audit.get( 0 ).contains( "rows=" ) );
    assertTrue( audit.get( 2 ), audit.get( 2 ).contains( "moved=2 failed=0 left=0" ) );

    StagingMove.Report again = move.plan( "Datasets", null );
    assertFalse( "a moved dataset waits for undo or finish", item( again, "orders" ).isCanMove() );
    assertTrue( item( again, "orders" ).getReason(), item( again, "orders" ).getReason().contains( "undo or finish" ) );
  }

  @Test
  public void aFailureLeavesThatDatasetAsItWasAndARerunMovesWhatIsLeft() throws Exception {
    staged( "lines", "Hibernate", hibernate, 2, false );
    staged( "orders", "Hibernate", hibernate, 3, false );
    StoredDataset lines = store.load( "lines" ).orElseThrow();
    failBatchOnDatasets = 1;
    StagingMove.Report first = move.runNow( "Datasets", null );
    assertEquals( 2, first.getFailed() );
    assertEquals( 2, first.getLeft() );
    assertTrue( item( first, "lines" ).getError(), item( first, "lines" ).getError().startsWith( "Copying its table failed" ) );
    assertEquals( "unchanged", lines.getVersion(), store.load( "lines" ).orElseThrow().getVersion() );
    try ( ResultSet r = datasets.getMetaData().getTables( null, null, "DS_%", new String[] { "TABLE" } ) ) {
      assertFalse( "no half-made copy is left", r.next() );
    }
    assertTrue( audit.stream().anyMatch( l -> l.contains( "dataset=lines" ) && l.contains( "result=failed" ) ) );

    failBatchOnDatasets = -1;
    StagingMove.Report second = move.runNow( "Datasets", null );
    assertEquals( 2, second.getMoved() );
    assertEquals( "Datasets", store.load( "lines" ).orElseThrow().getDefinition().getSource().getConnection() );
  }

  @Test
  public void aDifferentRowCountUndoesTheCopy() throws Exception {
    staged( "orders", "Hibernate", hibernate, 3, false );
    move.afterCopy = () -> {
      try ( Statement s = hibernate.createStatement() ) {
        s.execute( "INSERT INTO DS_ORDERS_LQ0000A1 VALUES (99, 'late', 1, DATE '2026-12-01')" );
      } catch ( SQLException e ) {
        throw new IllegalStateException( e );
      }
    };
    StagingMove.Report r = move.runNow( "Datasets", null );
    assertEquals( StagingMove.ItemState.FAILED, item( r, "orders" ).getState() );
    assertTrue( item( r, "orders" ).getError(), item( r, "orders" ).getError().contains( "3 rows and the table 4" ) );
    assertEquals( "Hibernate", store.load( "orders" ).orElseThrow().getDefinition().getSource().getConnection() );
    try ( ResultSet t = datasets.getMetaData().getTables( null, null, "DS_%", new String[] { "TABLE" } ) ) {
      assertFalse( t.next() );
    }
  }

  @Test
  public void aDatasetChangedDuringTheCopyIsLeftAlone() throws Exception {
    staged( "orders", "Hibernate", hibernate, 3, false );
    move.afterCopy = () -> {
      StoredDataset sd = store.load( "orders" ).orElseThrow();
      sd.getDefinition().setDescription( "edited meanwhile" );
      store.update( sd.getDefinition(), sd.getVersion() );
    };
    StagingMove.Report r = move.runNow( "Datasets", null );
    assertEquals( StagingMove.ItemState.FAILED, item( r, "orders" ).getState() );
    assertTrue( item( r, "orders" ).getError(), item( r, "orders" ).getError().startsWith( "It changed while" ) );
    DatasetDefinition d = store.load( "orders" ).orElseThrow().getDefinition();
    assertEquals( "Hibernate", d.getSource().getConnection() );
    assertEquals( "edited meanwhile", d.getDescription() );
    try ( ResultSet t = datasets.getMetaData().getTables( null, null, "DS_%", new String[] { "TABLE" } ) ) {
      assertFalse( t.next() );
    }
  }

  @Test
  public void aDatasetBeingLoadedWaitsForTheNextRun() throws Exception {
    staged( "orders", "Hibernate", hibernate, 3, false );
    loading.add( "orders" );
    assertTrue( item( move.plan( "Datasets", null ), "orders" ).getReason().startsWith( "Loading now" ) );
    StagingMove.Report r = move.runNow( "Datasets", null );
    assertEquals( StagingMove.ItemState.SKIPPED, item( r, "orders" ).getState() );
    assertEquals( 1, r.getLeft() );
    assertEquals( "Hibernate", store.load( "orders" ).orElseThrow().getDefinition().getSource().getConnection() );
    loading.clear();
    assertEquals( 1, move.runNow( "Datasets", null ).getMoved() );
  }

  @Test
  public void refusesTheServersOwnDatabasesAnUnknownConnectionAndAnotherProduct() throws Exception {
    staged( "orders", "Hibernate", hibernate, 3, false );
    for ( String own : List.of( "Hibernate", "quartz", "java:comp/env/jdbc/jackrabbit" ) ) {
      try {
        move.plan( own, null );
        fail( own );
      } catch ( DatasetApiException e ) {
        assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
        assertTrue( e.getMessage(), e.getMessage().contains( "server's own databases" ) );
      }
    }
    try {
      move.plan( "Nowhere", null );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( "to", e.getPath() );
    }
    try {
      move.plan( "Datasets", "x; drop" );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( "schema", e.getPath() );
    }
    StagingMove.Item other = item( move.plan( "H2", null ), "orders" );
    assertFalse( other.isCanMove() );
    assertTrue( other.getReason(), other.getReason().contains( "different database products" ) );
    StagingMove.Report r = move.runNow( "H2", null );
    assertEquals( 0, r.getMoved() );
    assertFalse( exists( h2, "DS_ORDERS_LQ0000A1" ) );
  }

  @Test
  public void aConnectionToTheSameDatabaseIsNotAMove() throws Exception {
    staged( "orders", "Datasets", datasets, 3, false );
    StagingMove.Item same = item( move.plan( "SameAsDatasets", null ), "orders" );
    assertFalse( same.isCanMove() );
    assertTrue( same.getReason(), same.getReason().contains( "same one" ) );
  }

  @Test
  public void oneMoveAtATime() throws Exception {
    staged( "orders", "Hibernate", hibernate, 3, false );
    StagingMove.Report r = move.start( "Datasets", null );
    StagingMove.Report again = move.start( "Datasets", null );
    for ( int i = 0; i < 500 && r.getState() == StagingMove.State.RUNNING; i++ ) {
      Thread.sleep( 10 );
    }
    assertEquals( StagingMove.State.DONE, r.getState() );
    assertNotNull( again );
    assertTrue( "the running move, or a later one that found nothing left", again == r || again.getMoved() == 0 );
    assertEquals( 1, store.list().stream().filter( d -> d.getDefinition().getSource().getFile().getMovedFrom() != null ).count() );
  }

  @Test
  public void undoMovesBackWhatWasNotLoadedAgainAndDropsTheCopy() throws Exception {
    staged( "orders", "Hibernate", hibernate, 3, true );
    staged( "lines", "Hibernate", hibernate, 2, false );
    move.runNow( "Datasets", null );
    String ordersCopy = store.load( "orders" ).orElseThrow().getDefinition().getSource().getFile().getStagingTable();
    // "lines" is loaded again after the move: a new table on Datasets
    StoredDataset lines = store.load( "lines" ).orElseThrow();
    String newer = "DS_LINES_LQ0000ZZ";
    try ( Statement s = datasets.createStatement() ) {
      s.execute( "CREATE TABLE " + newer + " (\"id\" INTEGER)" );
    }
    lines.getDefinition().getSource().getFile().setStagingTable( newer );
    store.update( lines.getDefinition(), lines.getVersion() );
    audit.clear();
    republished.clear();

    List<StagingMove.Outcome> undone = move.undo();
    StagingMove.Outcome orders = undone.stream().filter( o -> o.getId().equals( "orders" ) ).findFirst().orElseThrow();
    StagingMove.Outcome skipped = undone.stream().filter( o -> o.getId().equals( "lines" ) ).findFirst().orElseThrow();
    assertEquals( StagingMove.ItemState.MOVED, orders.getState() );
    assertEquals( StagingMove.ItemState.SKIPPED, skipped.getState() );
    assertTrue( skipped.getReason(), skipped.getReason().contains( "Loaded again" ) );

    DatasetDefinition d = store.load( "orders" ).orElseThrow().getDefinition();
    assertEquals( "Hibernate", d.getSource().getConnection() );
    assertEquals( "DS_ORDERS_LQ0000A1", d.getSource().getFile().getStagingTable() );
    assertNull( d.getSource().getFile().getMovedFrom() );
    assertFalse( "the copy is dropped", exists( datasets, ordersCopy ) );
    assertEquals( List.of( "orders@Hibernate/DS_ORDERS_LQ0000A1" ), republished );
    assertEquals( "uploads load where they came from", "Hibernate", stagedInto );
    assertEquals( 2, audit.size() );
    assertTrue( audit.get( 0 ) + audit.get( 1 ), String.join( " ", audit ).contains( "result=moved-back" ) );
    assertEquals( 1, move.pending() );
  }

  @Test
  public void finishDropsOldTablesNoDatasetReads() throws Exception {
    staged( "orders", "Hibernate", hibernate, 3, false );
    staged( "lines", "Hibernate", hibernate, 2, false );
    staged( "odd", "Hibernate", hibernate, 1, false );
    move.runNow( "Datasets", null );
    assertEquals( 3, move.pending() );
    // another dataset reads "lines"'s old table (say, a copy of the dataset made before the move)
    DatasetDefinition twin = new DatasetDefinition();
    twin.setId( "twin" );
    twin.setName( "twin" );
    DatasetDefinition.Source s = new DatasetDefinition.Source();
    s.setType( SourceType.FILE );
    s.setConnection( "Hibernate" );
    FileSource f = new FileSource();
    f.setKeptTable( "DS_LINES_LQ0000A1" );
    s.setFile( f );
    twin.setSource( s );
    store.create( twin );
    // and "odd" says it was moved from a table this server didn't make for it
    StoredDataset odd = store.load( "odd" ).orElseThrow();
    odd.getDefinition().getSource().getFile().getMovedFrom().setTable( "CUSTOMERS" );
    store.update( odd.getDefinition(), odd.getVersion() );
    try ( Statement st = hibernate.createStatement() ) {
      st.execute( "CREATE TABLE CUSTOMERS (\"id\" INTEGER)" );
    }
    audit.clear();

    List<StagingMove.Outcome> done = move.finish();
    assertEquals( 3, done.size() );
    assertFalse( exists( hibernate, "DS_ORDERS_LQ0000A1" ) );
    assertTrue( "in use", exists( hibernate, "DS_LINES_LQ0000A1" ) );
    assertTrue( "not its own", exists( hibernate, "CUSTOMERS" ) );
    assertTrue( "the one left behind is still there", exists( hibernate, "DS_ODD_LQ0000A1" ) );
    for ( StagingMove.Outcome o : done ) {
      assertEquals( o.getId(), o.getId().equals( "orders" ) ? StagingMove.ItemState.MOVED : StagingMove.ItemState.SKIPPED, o.getState() );
    }
    assertEquals( "nothing waits any more", 0, move.pending() );
    assertTrue( String.join( " ", audit ), audit.stream().anyMatch( l -> l.contains( "dataset=orders" ) && l.contains( "result=old-table-dropped" ) ) );
    assertTrue( "nothing left to undo", move.undo().isEmpty() );
  }

  @Test
  public void undoAndFinishWaitForARunningMove() throws Exception {
    last.set( new StagingMove.Report( "Datasets", null, StagingMove.State.RUNNING, "admin", List.of(), List.of() ) );
    for ( Runnable r : List.<Runnable>of( move::undo, move::finish ) ) {
      try {
        r.run();
        fail();
      } catch ( DatasetApiException e ) {
        assertEquals( DatasetApiException.Code.CONFLICT, e.getCode() );
      }
    }
  }

  /** CWBA-505: large text is copied as text, so it moves whole between any two products (here HSQLDB to H2). */
  @Test
  public void largeTextMovesWholeToAnotherProduct() throws Exception {
    largeTextMovesWhole( hibernate, h2 );
  }

  @Test
  public void largeTextMovesWholeToTheSameProduct() throws Exception {
    largeTextMovesWhole( hibernate, datasets );
  }

  /** As some drivers do (Oracle's, for one): the target refuses a Clob object that another driver made. */
  @Test
  public void largeTextMovesWholeToADriverThatRefusesOtherDriversClobs() throws Exception {
    largeTextMovesWhole( hibernate, refusesForeignClobs( h2 ) );
  }

  /** CWBA-1256: the columns are read with the empty query, before the rows' cursor opens; CockroachDB refuses a second cursor. */
  @Test
  public void copyReadsTheColumnMetadataBeforeTheRowCursorOpens() throws Exception {
    try ( Statement st = hibernate.createStatement() ) {
      st.execute( "CREATE TABLE ORDER_CHECK (ID INTEGER NOT NULL, NAME VARCHAR(40), BODY CLOB)" );
      st.execute( "INSERT INTO ORDER_CHECK VALUES (1, 'a', 'text'), (2, 'b', NULL)" );
    }
    List<String> events = new ArrayList<>();
    Connection source = wrap( Connection.class, hibernate, ( method, result ) -> method.getName().equals( "createStatement" )
      ? wrap( Statement.class, result, ( m, r ) -> m.getName().equals( "executeQuery" )
          ? wrap( ResultSet.class, r, ( m2, r2 ) -> {
              if ( m2.getName().equals( "getMetaData" ) ) {
                events.add( "metadata" );
              }
              return r2;
            } )
          : r, ( m, args ) -> {
            if ( m.getName().equals( "executeQuery" ) ) {
              events.add( "query " + args[ 0 ] );
            }
          } )
      : result );

    assertEquals( 2, StagingMove.copy( source, "ORDER_CHECK", datasets, "ORDER_CHECK_COPY" ) );

    int rowsQuery = -1;
    for ( int i = 0; i < events.size(); i++ ) {
      if ( events.get( i ).startsWith( "query " ) && !events.get( i ).contains( "1 = 0" ) ) {
        rowsQuery = i;
      }
    }
    assertTrue( "the rows were queried: " + events, rowsQuery > 0 );
    assertTrue( "the columns were read first: " + events, events.subList( 0, rowsQuery ).contains( "metadata" ) );
    assertFalse( "no metadata call once the rows' cursor is open: " + events, events.subList( rowsQuery, events.size() ).contains( "metadata" ) );
  }

  private static Connection refusesForeignClobs( Connection real ) {
    return wrap( Connection.class, real, ( method, result ) -> result instanceof PreparedStatement
      ? wrap( PreparedStatement.class, result, ( m, r ) -> r, ( m, args ) -> {
          if ( m.getName().equals( "setObject" ) && args != null && args.length > 1 && args[ 1 ] instanceof Clob ) {
            throw new SQLException( "Another driver's Clob can't be bound" );
          }
        } )
      : result );
  }

  private interface ThenWith {
    Object apply( java.lang.reflect.Method method, Object result ) throws Exception;
  }

  private interface Check {
    void run( java.lang.reflect.Method method, Object[] args ) throws SQLException;
  }

  private static <T> T wrap( Class<T> type, Object real, ThenWith after ) {
    return wrap( type, real, after, ( method, args ) -> { } );
  }

  @SuppressWarnings( "unchecked" )
  private static <T> T wrap( Class<T> type, Object real, ThenWith after, Check before ) {
    return (T) Proxy.newProxyInstance( StagingMoveTest.class.getClassLoader(), new Class<?>[] { type }, ( proxy, method, args ) -> {
      if ( method.getDeclaringClass() != Object.class ) {
        before.run( method, args );
      }
      try {
        return after.apply( method, method.invoke( real, args ) );
      } catch ( java.lang.reflect.InvocationTargetException e ) {
        throw e.getCause();
      }
    } );
  }

  private void largeTextMovesWhole( Connection source, Connection target ) throws Exception {
    StringBuilder big = new StringBuilder( 200_000 );
    for ( int i = 0; big.length() < 200_000; i++ ) {
      big.append( "line " ).append( i ).append( " \u00e9\u4e2d\n" );
    }
    String large = big.substring( 0, 200_000 );
    String medium = large.substring( 0, StagingMove.SET_STRING_MAX + 1 );
    try ( Statement st = hibernate.createStatement() ) {
      st.execute( "CREATE TABLE NOTES (ID INTEGER NOT NULL, NAME VARCHAR(40), AMOUNT DECIMAL(10,2), BODY CLOB)" );
    }
    // more rows than one batch, so the last rows' values are bound after the cursor has moved on
    int rows = StagingMove.BATCH + 3;
    try ( PreparedStatement ins = hibernate.prepareStatement( "INSERT INTO NOTES VALUES (?, ?, ?, ?)" ) ) {
      for ( int i = 1; i <= rows; i++ ) {
        ins.setInt( 1, i );
        ins.setString( 2, "n" + i );
        ins.setBigDecimal( 3, new BigDecimal( i + ".25" ) );
        String body = i == 1 ? large : i == 2 ? null : i == 3 ? medium : i == rows ? large : "short " + i;
        if ( body == null ) {
          ins.setNull( 4, Types.CLOB );
        } else {
          ins.setString( 4, body );
        }
        ins.executeUpdate();
      }
    }

    assertEquals( rows, StagingMove.copy( source, "NOTES", target, "NOTES_COPY" ) );

    try ( Statement st = target.createStatement();
          ResultSet r = st.executeQuery( "SELECT ID, NAME, AMOUNT, BODY FROM NOTES_COPY ORDER BY ID" ) ) {
      int n = 0;
      while ( r.next() ) {
        int i = r.getInt( 1 );
        assertEquals( ++n, i );
        assertEquals( "n" + i, r.getString( 2 ) );
        assertEquals( 0, new BigDecimal( i + ".25" ).compareTo( r.getBigDecimal( 3 ) ) );
        String expected = i == 1 ? large : i == 2 ? null : i == 3 ? medium : i == rows ? large : "short " + i;
        String got = r.getString( 4 );
        if ( expected == null ) {
          assertNull( got );
        } else {
          assertEquals( "row " + i + " length", expected.length(), got.length() );
          assertEquals( "row " + i, expected, got );
        }
      }
      assertEquals( rows, n );
    }
  }

  @Test
  public void onlyLargeTextColumnsAreCopiedAsText() throws Exception {
    int[] reported = { Types.INTEGER, Types.VARCHAR, Types.CLOB, Types.NCLOB, Types.LONGVARCHAR, Types.LONGNVARCHAR, Types.DATE, Types.BLOB };
    ResultSetMetaData m = (ResultSetMetaData) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { ResultSetMetaData.class },
      ( proxy, method, args ) -> {
        if ( method.getName().equals( "getColumnType" ) ) {
          return reported[ (Integer) args[ 0 ] - 1 ];
        }
        throw new UnsupportedOperationException( method.getName() );
      } );
    int[] types = StagingMove.largeTextTypes( m, reported.length );
    int[] expected = { 0, 0, Types.CLOB, Types.NCLOB, Types.LONGVARCHAR, Types.LONGNVARCHAR, 0, 0 };
    for ( int i = 0; i < expected.length; i++ ) {
      assertEquals( "column " + ( i + 1 ), expected[ i ], types[ i ] );
    }
  }
}
