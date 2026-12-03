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

package org.pentaho.platform.dataaccess.dataset.source;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The database adapters against a real database (HSQLDB in memory). */
public class JdbcSourceAdaptersTest {

  private Connection db;
  private ConnectionProvider connections;
  private TablesSourceAdapter tables;
  private SqlSourceAdapter sql;

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:ds" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE SCHEMA sales" );
      st.execute( "CREATE TABLE sales.orders (id INTEGER NOT NULL PRIMARY KEY, amount DECIMAL(10,2), placed DATE, "
        + "stamped TIMESTAMP, shipped BOOLEAN, note VARCHAR(40), big NUMERIC(20,0))" );
      st.execute( "INSERT INTO sales.orders VALUES (1, 10.50, DATE '2026-01-31', TIMESTAMP '2026-01-31 09:30:00', TRUE, 'first', "
        + "12345678901234567890)" );
      st.execute( "INSERT INTO sales.orders VALUES (2, 99.99, DATE '2026-02-01', NULL, FALSE, NULL, 2)" );
      st.execute( "INSERT INTO sales.orders VALUES (3, 0.01, DATE '2026-02-02', NULL, TRUE, 'third', 3)" );
      st.execute( "CREATE TABLE \"Mixed Case\" (\"Order Id\" INTEGER)" );
      st.execute( "INSERT INTO \"Mixed Case\" VALUES (7)" );
    }
    // Like a pool: the adapters get the same connection back each time, and close() only hands it back.
    connections = name -> {
      if ( !"Sample".equals( name ) ) {
        throw new NoSuchElementException( name );
      }
      return (Connection) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { Connection.class },
        ( proxy, method, args ) -> {
          if ( "close".equals( method.getName() ) ) {
            return null;
          }
          try {
            return method.invoke( db, args );
          } catch ( java.lang.reflect.InvocationTargetException e ) {
            throw e.getCause();
          }
        } );
    };
    tables = new TablesSourceAdapter( connections, SourceLimits.standard() );
    sql = new SqlSourceAdapter( connections, SourceLimits.standard() );
  }

  @After
  public void tearDown() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "SHUTDOWN" );
    }
  }

  private static Source tables( String... names ) {
    Source s = new Source();
    s.setType( SourceType.TABLES );
    s.setConnection( "Sample" );
    s.setTables( new java.util.ArrayList<>( List.of( names ) ) );
    return s;
  }

  private static Source sql( String query ) {
    Source s = new Source();
    s.setType( SourceType.SQL );
    s.setConnection( "Sample" );
    s.setSql( query );
    return s;
  }

  @Test
  public void describesTableColumnsWithDatasetTypes() {
    List<SourceColumn> columns = tables.schema( tables( "sales.orders" ) );
    assertEquals( "[ID:INTEGER, AMOUNT:DECIMAL, PLACED:DATE, STAMPED:TIMESTAMP, SHIPPED:BOOLEAN, NOTE:STRING, BIG:INTEGER]",
      columns.toString() );
    assertFalse( columns.get( 0 ).getNullable() );
    assertTrue( columns.get( 1 ).getNullable() );
    assertEquals( "sales.orders", columns.get( 0 ).getTable() );
  }

  @Test
  public void findsTablesHoweverTheNameIsCased() {
    assertEquals( 7, tables.schema( tables( "SALES.ORDERS" ) ).size() );
    assertEquals( 7, tables.schema( tables( "Sales.Orders" ) ).size() );
    assertEquals( "[Order Id:INTEGER]", tables.schema( tables( "Mixed Case" ) ).toString() );
    assertEquals( 7L, tables.sample( tables( "Mixed Case" ), 10, null ).getRows().get( 0 ).get( 0 ) );
  }

  @Test
  public void samplesTypedValuesAndSaysWhenThereAreMore() {
    Sample s = tables.sample( tables( "sales.orders" ), 2, null );
    assertEquals( 2, s.getRows().size() );
    assertTrue( s.isTruncated() );
    List<Object> first = s.getRows().get( 0 );
    assertEquals( 1L, first.get( 0 ) );
    assertEquals( new BigDecimal( "10.50" ), first.get( 1 ) );
    assertEquals( "2026-01-31", first.get( 2 ) );
    assertEquals( "2026-01-31T09:30", first.get( 3 ) );
    assertEquals( Boolean.TRUE, first.get( 4 ) );
    assertEquals( "first", first.get( 5 ) );
    assertEquals( "too big for a long", new BigDecimal( "12345678901234567890" ), first.get( 6 ) );
    assertNull( s.getRows().get( 1 ).get( 3 ) );
    assertNull( s.getRows().get( 1 ).get( 5 ) );

    assertFalse( tables.sample( tables( "sales.orders" ), 3, null ).isTruncated() );
  }

  @Test
  public void samplesTheTableAsked() {
    Sample s = tables.sample( tables( "sales.orders", "Mixed Case" ), 10, "Mixed Case" );
    assertEquals( "Order Id", s.getColumns().get( 0 ).getName() );
    expect( Code.VALIDATION_FAILED, "table", () -> tables.sample( tables( "sales.orders" ), 10, "other" ) );
  }

  @Test
  public void neverBuildsSqlFromTheGivenName() {
    DatasetApiException e = expect( Code.VALIDATION_FAILED, "source.tables[0]",
      () -> tables.sample( tables( "orders; DROP TABLE orders" ), 10, null ) );
    assertTrue( e.getMessage(), e.getMessage().contains( "names no table" ) );
    expect( Code.VALIDATION_FAILED, "source.tables[1]", () -> tables.schema( tables( "sales.orders", "sales.ord_rs" ) ) );
    expect( Code.VALIDATION_FAILED, "source.tables[0]", () -> tables.schema( tables( "a.b.c" ) ) );
    assertEquals( 3, tables.sample( tables( "sales.orders" ), 10, null ).getRows().size() );
  }

  @Test
  public void runsAQueryAndDescribesItsColumns() {
    Source q = sql( "SELECT id, amount * 2 AS doubled, note FROM sales.orders ORDER BY id" );
    assertEquals( "[ID:INTEGER, DOUBLED:DECIMAL, NOTE:STRING]", sql.schema( q ).toString() );
    Sample s = sql.sample( q, 5, null );
    assertEquals( 3, s.getRows().size() );
    assertEquals( new BigDecimal( "21.00" ), s.getRows().get( 0 ).get( 1 ) );
  }

  @Test
  public void refusesWritesBeforeTheyReachTheDatabase() {
    expect( Code.VALIDATION_FAILED, "source.sql", () -> sql.sample( sql( "DELETE FROM sales.orders" ), 5, null ) );
    expect( Code.VALIDATION_FAILED, "source.sql", () -> sql.sample( sql( "SELECT 1 FROM sales.orders; DROP TABLE sales.orders" ), 5,
      null ) );
    assertEquals( 3, tables.sample( tables( "sales.orders" ), 10, null ).getRows().size() );
  }

  @Test
  public void reportsDatabaseErrorsAsSourceFailures() {
    DatasetApiException e = expect( Code.SOURCE_FAILED, "source", () -> sql.sample( sql( "SELECT nope FROM sales.orders" ), 5, null ) );
    assertTrue( e.getMessage(), e.getMessage().startsWith( "The database refused the request" ) );
  }

  @Test
  public void handsConnectionsBackAsItFoundThem() throws Exception {
    sql.sample( sql( "SELECT * FROM sales.orders" ), 5, null );
    assertTrue( db.getAutoCommit() );
    assertFalse( db.isReadOnly() );
  }

  @Test
  public void namesTheMissingConnection() {
    Source s = sql( "SELECT 1 FROM sales.orders" );
    s.setConnection( "Nope" );
    expect( Code.VALIDATION_FAILED, "source.connection", () -> sql.sample( s, 5, null ) );
    s.setConnection( null );
    expect( Code.VALIDATION_FAILED, "source.connection", () -> sql.sample( s, 5, null ) );
  }

  @Test
  public void mapsJdbcTypes() {
    assertEquals( ColumnType.INTEGER, JdbcValues.columnType( java.sql.Types.NUMERIC, 0 ) );
    assertEquals( "bare Oracle NUMBER", ColumnType.DECIMAL, JdbcValues.columnType( java.sql.Types.NUMERIC, -127 ) );
    assertEquals( ColumnType.STRING, JdbcValues.columnType( java.sql.Types.CLOB, 0 ) );
  }

  private static DatasetApiException expect( Code code, String path, Runnable call ) {
    try {
      call.run();
      fail( "expected " + code );
      return null;
    } catch ( DatasetApiException e ) {
      assertEquals( e.getMessage(), code, e.getCode() );
      assertEquals( e.getMessage(), path, e.getPath() );
      return e;
    }
  }

  @Test
  public void listsTheConnectionsTablesAndViewsWithoutTheDatabasesOwn() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE VIEW sales.big_orders AS SELECT * FROM sales.orders WHERE amount > 50" );
    }
    TableList list = tables.list( "Sample" );
    assertFalse( list.isTruncated() );
    assertEquals( "[Mixed Case:TABLE, SALES.BIG_ORDERS:VIEW, SALES.ORDERS:TABLE]",
      list.getTables().stream().map( e -> ( e.getSchema() == null || e.getSchema().equals( "PUBLIC" ) ? e.getName() : e.getQualifiedName() )
        + ":" + e.getType() ).collect( java.util.stream.Collectors.toList() ).toString() );
    assertTrue( list.getTables().stream().noneMatch( e -> "INFORMATION_SCHEMA".equals( e.getSchema() ) ) );
    try {
      tables.list( "Nope" );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( Code.VALIDATION_FAILED, e.getCode() );
    }
  }

  /** A snowflake: lines look up products (declared), products look up product lines (by name only). */
  private void snowflakeTables() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE TABLE sales.lines (line VARCHAR(20) NOT NULL PRIMARY KEY, label VARCHAR(40))" );
      st.execute( "CREATE TABLE sales.products (code VARCHAR(10) NOT NULL PRIMARY KEY, line VARCHAR(20), name VARCHAR(40))" );
      st.execute( "CREATE TABLE sales.order_lines (order_id INTEGER, code VARCHAR(10), qty INTEGER, "
        + "FOREIGN KEY (code) REFERENCES sales.products (code))" );
      st.execute( "INSERT INTO sales.lines VALUES ('Cars', 'Classic cars'), ('Planes', 'Planes')" );
      st.execute( "INSERT INTO sales.products VALUES ('C1', 'Cars', 'Mustang'), ('P1', 'Planes', 'Spitfire')" );
      st.execute( "INSERT INTO sales.order_lines VALUES (1, 'C1', 2), (1, 'P1', 1), (2, 'C1', 5)" );
      // a "dimension" whose key repeats
      st.execute( "CREATE TABLE sales.regions (code VARCHAR(10), region VARCHAR(20))" );
      st.execute( "INSERT INTO sales.regions VALUES ('C1', 'East'), ('C1', 'West')" );
    }
  }

  @Test
  public void suggestsJoinsFromForeignKeysThenFromKeyNames() throws Exception {
    snowflakeTables();
    List<JoinSuggestion> s = tables.suggestJoins( tables( "sales.order_lines", "sales.products", "sales.lines" ) );
    List<String> got = new java.util.ArrayList<>();
    s.forEach( x -> got.add( x.getFromTable() + "." + x.getFromColumn() + ">" + x.getToTable() + "." + x.getToColumn() + " " + x.getReason() ) );
    assertEquals( List.of( "sales.order_lines.CODE>sales.products.CODE FOREIGN_KEY", "sales.products.LINE>sales.lines.LINE NAME" ), got );
  }

  @Test
  public void findsJoinsWhoseLookedUpColumnRepeats() throws Exception {
    snowflakeTables();
    DatasetDefinition.Relationship good = new DatasetDefinition.Relationship();
    good.setFromTable( "sales.order_lines" );
    good.setFromColumn( "CODE" );
    good.setToTable( "sales.products" );
    good.setToColumn( "CODE" );
    good.setCardinality( DatasetDefinition.Cardinality.MANY_TO_ONE );
    // written from the one side, which repeats
    DatasetDefinition.Relationship bad = new DatasetDefinition.Relationship();
    bad.setFromTable( "sales.regions" );
    bad.setFromColumn( "code" );
    bad.setToTable( "sales.order_lines" );
    bad.setToColumn( "CODE" );
    bad.setCardinality( DatasetDefinition.Cardinality.ONE_TO_MANY );
    List<String> warnings = tables.repeatedKeys( tables( "sales.order_lines", "sales.products", "sales.regions" ), List.of( good, bad ) );
    assertEquals( 1, warnings.size() );
    assertTrue( warnings.get( 0 ), warnings.get( 0 ).startsWith( "Relationship 2 looks up \"sales.regions\" by CODE, which repeats (\"C1\"" ) );
  }

  @Test
  public void aRepeatCheckIsReusedForAWhile() throws Exception {
    snowflakeTables();
    long[] now = { 0 };
    tables.clock = () -> now[ 0 ];
    DatasetDefinition.Relationship r = new DatasetDefinition.Relationship();
    r.setFromTable( "sales.order_lines" );
    r.setFromColumn( "CODE" );
    r.setToTable( "sales.regions" );
    r.setToColumn( "CODE" );
    r.setCardinality( DatasetDefinition.Cardinality.MANY_TO_ONE );
    DatasetDefinition.Source source = tables( "sales.order_lines", "sales.regions" );
    assertEquals( 1, tables.repeatedKeys( source, List.of( r ) ).size() );
    try ( Statement st = db.createStatement() ) {
      st.execute( "DELETE FROM sales.regions WHERE region = 'West'" );
    }
    // The table isn't read again straight away: checking reads all of it.
    now[ 0 ] += java.util.concurrent.TimeUnit.MINUTES.toNanos( 4 );
    assertEquals( 1, tables.repeatedKeys( source, List.of( r ) ).size() );
    now[ 0 ] += java.util.concurrent.TimeUnit.MINUTES.toNanos( 2 );
    assertEquals( List.of(), tables.repeatedKeys( source, List.of( r ) ) );
  }

  /** Review of #21: an alias named like a table the connection can see would make the model say one table and read another. */
  @Test
  public void anAliasMayNotBeTheNameOfATableTheConnectionSees() throws Exception {
    snowflakeTables();
    Source s = tables( "sales.order_lines", "LINES" );
    s.setAliases( new java.util.LinkedHashMap<>( java.util.Map.of( "LINES", "sales.products" ) ) );
    try {
      tables.sample( s, 5, "LINES" );
      org.junit.Assert.fail();
    } catch ( org.pentaho.platform.dataaccess.dataset.service.DatasetApiException e ) {
      assertEquals( "source.aliases.LINES", e.getPath() );
      assertTrue( e.getMessage(), e.getMessage().contains( "is also the name of a table the connection \"Sample\" can see (\"SALES.LINES\")" ) );
    }
    s.setAliases( new java.util.LinkedHashMap<>( java.util.Map.of( "PRODUCT", "sales.products" ) ) );
    s.setTables( new java.util.ArrayList<>( List.of( "sales.order_lines", "PRODUCT" ) ) );
    assertEquals( 2, tables.sample( s, 5, "PRODUCT" ).getRows().size() );
  }
}
