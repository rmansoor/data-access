/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.pentaho.di.core.plugins.DatabasePluginType;
import org.pentaho.di.core.plugins.PluginRegistry;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.model.DatasetPreview;
import org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.PreviewColumn;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-67: previews query the model publishing would generate, as reports would. */
public class DatasetPreviewTest {

  private Connection db;
  private DatasetService service;
  private boolean manage = true;
  private boolean admin = false;
  /** Who previews, as row rules read them (CWBA-75). */
  private Viewer viewer = Viewer.nobody();
  /** What the preview's statements were told: query timeout and row cap. */
  private final List<String> statementCalls = new ArrayList<>();
  private final List<String> queries = new ArrayList<>();
  private final DatasetJson json = new DatasetJson();
  /** The next preview query is slow: it waits until cancelled. */
  private final java.util.concurrent.atomic.AtomicBoolean slowNext = new java.util.concurrent.atomic.AtomicBoolean();
  private final java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch( 1 );

  /** The database types, as the server has them (the rest of Kettle isn't needed). */
  @BeforeClass
  public static void databaseTypes() throws Exception {
    PluginRegistry.addPluginType( DatabasePluginType.getInstance() );
    PluginRegistry.init( true );
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:preview" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE TABLE OFFICES (OFFICECODE VARCHAR(10), COUNTRY VARCHAR(20))" );
      st.execute( "CREATE TABLE EMPLOYEES (EMPLOYEENUMBER INTEGER, LASTNAME VARCHAR(20), OFFICECODE VARCHAR(10))" );
      st.execute( "CREATE TABLE CUSTOMERS (CUSTOMERNUMBER INTEGER, CUSTOMERNAME VARCHAR(40), EMPLOYEENUMBER INTEGER)" );
      st.execute( "CREATE TABLE ORDERFACT (CUSTOMERNUMBER INTEGER, QUANTITYORDERED INTEGER, TOTALPRICE DECIMAL(10,2))" );
      st.execute( "INSERT INTO OFFICES VALUES ('1', 'USA'), ('4', 'France')" );
      st.execute( "INSERT INTO EMPLOYEES VALUES (10, 'Jennings', '1'), (20, 'Hernandez', '4')" );
      st.execute( "INSERT INTO CUSTOMERS VALUES (1, 'Atelier', 20), (2, 'Signal', 10), (3, 'Mini Gifts', 10)" );
      st.execute( "INSERT INTO ORDERFACT VALUES (1, 2, 100.00), (1, 4, 50.50), (2, 1, 10.00), (3, 3, 30.00), (3, 5, 70.00)" );
    }
    TablesSourceAdapter tables = new TablesSourceAdapter( this::open, SourceLimits.standard() );
    service = new DatasetService( new InMemoryDatasetStore(), new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return manage;
      }

      @Override
      public boolean canAdminister() {
        return admin;
      }

      @Override
      public Viewer viewer() {
        return viewer;
      }
    }, () -> "admin", new InMemoryDatasetSharing( () -> "admin", List::of ),
      new SourceAdapters( new ArrayList<>( List.of( tables ) ) ).withPublisher( new InMemoryModelPublisher() {
        @Override
        public org.pentaho.metadata.model.SqlDataSource dataSource( String connection ) {
          org.pentaho.metadata.model.SqlDataSource ds = super.dataSource( connection );
          if ( dialect != null ) {
            ds.setDialectType( dialect );
          }
          return ds;
        }
      } )
        .withConnections( this::open ) );
  }

  /** The test database, through a connection whose statements report their timeout and row cap. */
  private Connection open( String name ) {
    if ( !"SampleData".equals( name ) ) {
      throw new NoSuchElementException( name );
    }
    return (Connection) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { Connection.class },
      ( proxy, method, args ) -> {
        if ( "close".equals( method.getName() ) ) {
          return null;
        }
        if ( "prepareStatement".equals( method.getName() ) ) {
          // CWBA-1256: the preview describes its prepared statement before it runs it. The query is noted when it is
          // sent, as the database may refuse it already when it is prepared.
          queries.add( (String) args[ 0 ] );
        }
        Object out;
        try {
          out = method.invoke( db, args );
        } catch ( java.lang.reflect.InvocationTargetException e ) {
          throw e.getCause();
        }
        if ( "createStatement".equals( method.getName() ) ) {
          return recording( Statement.class, (Statement) out );
        }
        if ( "prepareStatement".equals( method.getName() ) ) {
          return recording( java.sql.PreparedStatement.class, (java.sql.PreparedStatement) out );
        }
        return out;
      } );
  }

  /** A statement that reports its timeout and row cap, and can be made slow until it is cancelled. */
  private Object recording( Class<?> type, Statement real ) {
    java.util.concurrent.CountDownLatch cancelled = new java.util.concurrent.CountDownLatch( 1 );
    return Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { type }, ( p, m, a ) -> {
      if ( "setQueryTimeout".equals( m.getName() ) || "setMaxRows".equals( m.getName() ) ) {
        statementCalls.add( m.getName() + "=" + a[ 0 ] );
      }
      if ( "cancel".equals( m.getName() ) ) {
        cancelled.countDown();
        return null;
      }
      if ( "executeQuery".equals( m.getName() ) ) {
        if ( a != null ) {
          queries.add( (String) a[ 0 ] );
        }
        if ( slowNext.compareAndSet( true, false ) ) {
          // A slow query: runs until it is cancelled.
          started.countDown();
          if ( cancelled.await( 10, java.util.concurrent.TimeUnit.SECONDS ) ) {
            throw new java.sql.SQLException( "Statement cancelled", "HY008" );
          }
        }
      }
      try {
        return m.invoke( real, a );
      } catch ( java.lang.reflect.InvocationTargetException e ) {
        throw e.getCause();
      }
    } );
  }

  @After
  public void tearDown() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "SHUTDOWN" );
    }
  }

  private static final String STAR = "{\"schemaVersion\":1,\"id\":\"sales\",\"name\":\"Sales\","
    + "\"source\":{\"type\":\"TABLES\",\"connection\":\"SampleData\",\"tables\":[\"ORDERFACT\",\"CUSTOMERS\"]},"
    + "\"columns\":["
    + "{\"name\":\"quantity\",\"table\":\"ORDERFACT\",\"sourceName\":\"QUANTITYORDERED\",\"type\":\"INTEGER\",\"label\":\"Quantity\"},"
    + "{\"name\":\"sales\",\"table\":\"ORDERFACT\",\"sourceName\":\"TOTALPRICE\",\"type\":\"DECIMAL\",\"label\":\"Sales\"},"
    + "{\"name\":\"customer\",\"table\":\"CUSTOMERS\",\"sourceName\":\"CUSTOMERNAME\",\"type\":\"STRING\",\"label\":\"Customer\"}],"
    + "\"relationships\":[{\"fromTable\":\"ORDERFACT\",\"fromColumn\":\"CUSTOMERNUMBER\",\"toTable\":\"CUSTOMERS\","
    + "\"toColumn\":\"CUSTOMERNUMBER\",\"joinType\":\"INNER\",\"cardinality\":\"MANY_TO_ONE\"}],"
    + "\"model\":{\"dimensions\":[{\"name\":\"Customer\",\"levels\":[\"customer\"]}],"
    + "\"measures\":[{\"name\":\"Sales\",\"column\":\"sales\",\"aggregation\":\"SUM\",\"format\":\"#,##0.00\"},"
    + "{\"name\":\"Quantity\",\"column\":\"quantity\",\"aggregation\":\"SUM\"}]}}";

  private DatasetDefinition star() {
    return json.read( STAR );
  }

  private static Map<Object, List<Object>> byFirst( DatasetPreview.Result r ) {
    Map<Object, List<Object>> out = new TreeMap<>();
    r.getRows().forEach( row -> out.put( row.get( 0 ), row.subList( 1, row.size() ) ) );
    return out;
  }

  private static double num( Object o ) {
    return ( (Number) o ).doubleValue();
  }

  @Test
  public void byDefaultTotalsTheMeasuresByTheFirstDimension() {
    service.create( star() );
    DatasetPreview.Result r = service.preview( "sales", null, null );
    assertEquals( List.of( "customer", "Sales", "Quantity" ),
      r.getColumns().stream().map( PreviewColumn::getName ).collect( Collectors.toList() ) );
    assertEquals( List.of( PreviewColumn.Role.FIELD, PreviewColumn.Role.MEASURE, PreviewColumn.Role.MEASURE ),
      r.getColumns().stream().map( PreviewColumn::getRole ).collect( Collectors.toList() ) );
    assertEquals( "#,##0.00", r.getColumns().get( 1 ).getFormat() );
    assertEquals( "Customer", r.getColumns().get( 0 ).getLabel() );
    Map<Object, List<Object>> rows = byFirst( r );
    assertEquals( 3, rows.size() );
    assertEquals( 150.5, num( rows.get( "Atelier" ).get( 0 ) ), 0.001 );
    assertEquals( 6, num( rows.get( "Atelier" ).get( 1 ) ), 0.001 );
    assertEquals( 100.0, num( rows.get( "Mini Gifts" ).get( 0 ) ), 0.001 );
    // Sorted by the field, so the first rows are always the same.
    assertEquals( "Atelier", r.getRows().get( 0 ).get( 0 ) );
    assertFalse( r.isTruncated() );
    assertTrue( "took " + r.getMillis() + " ms", r.getMillis() < 2000 );
  }

  @Test
  public void theTimeoutAndTheRowCapAreSetOnTheServer() {
    service.create( star() );
    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setLimit( 2 );
    DatasetPreview.Result r = service.preview( "sales", null, req );
    assertEquals( List.of( "setQueryTimeout=" + DatasetPreview.TIMEOUT_SECONDS, "setMaxRows=3" ), statementCalls );
    assertEquals( 2, r.getRows().size() );
    assertTrue( r.isTruncated() );
  }

  @Test
  public void aDraftIsPreviewedWithoutBeingSaved() {
    String version = service.create( star() ).getVersion();
    DatasetDefinition draft = star();
    draft.getModel().getMeasures().get( 0 ).setAggregation( DatasetDefinition.Aggregation.AVERAGE );
    draft.getModel().getMeasures().get( 1 ).setAggregation( DatasetDefinition.Aggregation.COUNT );
    DatasetPreview.Result r = service.preview( "sales", draft, null );
    Map<Object, List<Object>> rows = byFirst( r );
    assertEquals( 75.25, num( rows.get( "Atelier" ).get( 0 ) ), 0.001 );
    assertEquals( 2, num( rows.get( "Atelier" ).get( 1 ) ), 0.001 );
    assertEquals( DatasetDefinition.Aggregation.AVERAGE, r.getColumns().get( 1 ).getAggregation() );
    // The stored dataset is as it was.
    assertEquals( version, service.get( "sales" ).getVersion() );
    assertEquals( DatasetDefinition.Aggregation.SUM, service.get( "sales" ).getDefinition().getModel().getMeasures().get( 0 ).getAggregation() );
  }

  @Test
  public void onlyThoseWhoMayChangeTheDatasetSendADraft() {
    service.create( star() );
    manage = false;
    try {
      service.preview( "sales", star(), null );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
    // The stored model can still be previewed.
    assertEquals( 3, service.preview( "sales", null, null ).getRows().size() );
  }

  @Test
  public void fieldsAndMeasuresCanBeChosen() {
    service.create( star() );
    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setFields( List.of() );
    req.setMeasures( List.of( "Quantity" ) );
    DatasetPreview.Result total = service.preview( "sales", null, req );
    assertEquals( 1, total.getRows().size() );
    assertEquals( 15, num( total.getRows().get( 0 ).get( 0 ) ), 0.001 );

    req.setFields( List.of( "customer", "quantity" ) );
    req.setMeasures( List.of() );
    DatasetPreview.Result rows = service.preview( "sales", null, req );
    assertEquals( List.of( "customer", "quantity" ),
      rows.getColumns().stream().map( PreviewColumn::getName ).collect( Collectors.toList() ) );
    assertEquals( 5, rows.getRows().size() );
  }

  @Test
  public void unknownFieldsAndMeasuresAreRefused() {
    service.create( star() );
    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setFields( List.of( "nope" ) );
    expect( req, DatasetApiException.Code.INVALID_REQUEST, "fields[0]" );
    req.setFields( null );
    req.setMeasures( List.of( "Profit" ) );
    expect( req, DatasetApiException.Code.INVALID_REQUEST, "measures[0]" );
    req.setMeasures( null );
    req.setLimit( 5000 );
    expect( req, DatasetApiException.Code.INVALID_REQUEST, "limit" );
  }

  private void expect( DatasetPreview.Request req, DatasetApiException.Code code, String path ) {
    try {
      service.preview( "sales", null, req );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( code, e.getCode() );
      assertEquals( path, e.getPath() );
    }
  }

  @Test
  public void anInvalidDraftSaysWhy() {
    service.create( star() );
    DatasetDefinition draft = star();
    draft.getModel().getMeasures().get( 0 ).setColumn( "gone" );
    try {
      service.preview( "sales", draft, null );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
      assertTrue( e.getPath(), e.getPath().startsWith( "model.measures[0]" ) );
    }
  }

  /** The dialect the connection reports; null for the test database's own (HSQLDB). */
  private String dialect;

  /** CWBA-1245: the dataset's SQL as one statement ends ("GROUP BY … ORDER BY … DESC;" and a comment). */
  private static final String SORTED_SQL = "SELECT CUSTOMERNUMBER, SUM(TOTALPRICE) AS SALES FROM ORDERFACT\n"
    + "GROUP BY CUSTOMERNUMBER ORDER BY SALES DESC; -- the biggest first";

  private DatasetPreview.Result previewSql( String id, String sql ) {
    DatasetDefinition d = json.read( "{\"schemaVersion\":1,\"id\":\"" + id + "\",\"name\":\"Q\","
      + "\"source\":{\"type\":\"SQL\",\"connection\":\"SampleData\",\"sql\":" + quoted( sql ) + "},"
      + "\"columns\":[{\"name\":\"customer\",\"sourceName\":\"CUSTOMERNUMBER\",\"type\":\"INTEGER\"},"
      + "{\"name\":\"sales\",\"sourceName\":\"SALES\",\"type\":\"DECIMAL\"}]}" );
    service.create( d );
    return service.preview( id, null, null );
  }

  private static String quoted( String s ) {
    return "\"" + s.replace( "\\", "\\\\" ).replace( "\"", "\\\"" ).replace( "\n", "\\n" ) + "\"";
  }

  /** The derived table in the preview's query: from "FROM (" to the alias after its closing parenthesis. */
  private String derivedTable() {
    String q = queries.get( queries.size() - 1 );
    int from = q.indexOf( "(SELECT CUSTOMERNUMBER" );
    assertTrue( q, from >= 0 );
    return q.substring( from, q.indexOf( "\n", from ) ).trim();
  }

  @Test
  public void aQueryEndingInOrderByASemicolonAndACommentIsPreviewedInTheSameOrder() {
    DatasetPreview.Result sorted = previewSql( "sorted", SORTED_SQL );
    String q = queries.get( queries.size() - 1 );
    // the ORDER BY stays (this database keeps a derived table's order); the semicolon and comment don't
    assertTrue( q, q.contains( "GROUP BY CUSTOMERNUMBER ORDER BY SALES DESC) \"BT_" ) );
    assertFalse( q, q.contains( ";" ) || q.contains( "--" ) );
    DatasetPreview.Result plain = previewSql( "plain", "SELECT CUSTOMERNUMBER, SUM(TOTALPRICE) AS SALES FROM ORDERFACT\n"
      + "GROUP BY CUSTOMERNUMBER" );
    assertEquals( 3, sorted.getRows().size() );
    assertEquals( plain.getRows(), sorted.getRows() );
  }

  /** The query PostgreSQL's driver and SQL Server would get: whole, with the closing parenthesis and the alias. */
  @Test
  public void theWrappedQueryIsWholeInPostgresqlAndSqlServer() {
    for ( String dl : new String[] { "POSTGRESQL", "MSSQLNATIVE" } ) {
      dialect = dl;
      queries.clear();
      try {
        previewSql( "sorted_" + dl.toLowerCase( java.util.Locale.ROOT ), SORTED_SQL );
      } catch ( RuntimeException e ) {
        // the test database doesn't speak every dialect (its connection wraps the refusal): the query sent is checked
      }
      String q = queries.get( queries.size() - 1 );
      assertFalse( dl + ": " + q, q.contains( ";" ) || q.contains( "--" ) );
      if ( dl.equals( "POSTGRESQL" ) ) {
        assertTrue( q, q.contains( "GROUP BY CUSTOMERNUMBER ORDER BY SALES DESC) \"BT_" ) );
        assertTrue( q, q.trim().endsWith( "limit 101" ) );
      } else {
        // SQL Server refuses ORDER BY in a derived table: it is left out
        assertTrue( q, q.contains( "GROUP BY CUSTOMERNUMBER) \"BT_" ) );
        assertTrue( q, q.contains( "TOP 101" ) );
      }
    }
  }

  @Test
  public void aPostgresqlDollarQuoteIsKeptWhole() {
    dialect = "POSTGRESQL";
    try {
      previewSql( "dollar", "SELECT CUSTOMERNUMBER, TOTALPRICE AS SALES, $$a; -- b$$ AS NOTE FROM ORDERFACT; -- end" );
    } catch ( RuntimeException e ) {
      // HSQLDB has no dollar quotes: the query sent is checked
    }
    String q = queries.get( queries.size() - 1 );
    assertTrue( q, q.contains( "$$a; -- b$$ AS NOTE FROM ORDERFACT) \"BT_" ) );
  }

  @Test
  public void anOrderByThatPicksRowsIsKept() {
    previewSql( "top2", "SELECT CUSTOMERNUMBER, SUM(TOTALPRICE) AS SALES FROM ORDERFACT GROUP BY CUSTOMERNUMBER "
      + "ORDER BY SALES DESC LIMIT 2;" );
    String q = queries.get( queries.size() - 1 );
    assertTrue( q, q.contains( "ORDER BY SALES DESC LIMIT 2) \"BT_" ) );
  }

  @Test
  public void withoutMeasuresTheRowsAreListed() {
    DatasetDefinition d = star();
    d.setModel( null );
    service.create( d );
    DatasetPreview.Result r = service.preview( "sales", null, null );
    assertEquals( List.of( "quantity", "sales", "customer" ),
      r.getColumns().stream().map( PreviewColumn::getName ).collect( Collectors.toList() ) );
    assertTrue( r.getColumns().stream().allMatch( c -> c.getRole() == PreviewColumn.Role.FIELD ) );
    assertEquals( 5, r.getRows().size() );
  }

  @Test
  public void aSnowflakeIsPreviewedThroughItsChainOfTables() {
    String rel = "{\"fromTable\":\"%s\",\"fromColumn\":\"%s\",\"toTable\":\"%s\",\"toColumn\":\"%s\","
      + "\"joinType\":\"INNER\",\"cardinality\":\"MANY_TO_ONE\"}";
    DatasetDefinition d = json.read( "{\"schemaVersion\":1,\"id\":\"sales\",\"name\":\"Sales\","
      + "\"source\":{\"type\":\"TABLES\",\"connection\":\"SampleData\","
      + "\"tables\":[\"ORDERFACT\",\"CUSTOMERS\",\"EMPLOYEES\",\"OFFICES\"]},"
      + "\"columns\":["
      + "{\"name\":\"sales\",\"table\":\"ORDERFACT\",\"sourceName\":\"TOTALPRICE\",\"type\":\"DECIMAL\"},"
      + "{\"name\":\"customer\",\"table\":\"CUSTOMERS\",\"sourceName\":\"CUSTOMERNAME\",\"type\":\"STRING\"},"
      + "{\"name\":\"country\",\"table\":\"OFFICES\",\"sourceName\":\"COUNTRY\",\"type\":\"STRING\"}],"
      + "\"relationships\":["
      + String.format( rel, "ORDERFACT", "CUSTOMERNUMBER", "CUSTOMERS", "CUSTOMERNUMBER" ) + ","
      + String.format( rel, "CUSTOMERS", "EMPLOYEENUMBER", "EMPLOYEES", "EMPLOYEENUMBER" ) + ","
      + String.format( rel, "EMPLOYEES", "OFFICECODE", "OFFICES", "OFFICECODE" ) + "],"
      + "\"model\":{\"dimensions\":[{\"name\":\"Office\",\"levels\":[\"country\",\"customer\"]}],"
      + "\"measures\":[{\"name\":\"Sales\",\"column\":\"sales\",\"aggregation\":\"SUM\"}]}}" );
    service.create( d );
    DatasetPreview.Result r = service.preview( "sales", null, null );
    Map<Object, List<Object>> rows = byFirst( r );
    assertEquals( List.of( "France", "USA" ), new ArrayList<>( rows.keySet() ) );
    assertEquals( 150.5, num( rows.get( "France" ).get( 0 ) ), 0.001 );
    assertEquals( 110.0, num( rows.get( "USA" ).get( 0 ) ), 0.001 );
  }

  /** Review of #22: the editor previews as the author types; a newer preview stops the caller's older query. */
  @Test
  public void aNewerPreviewStopsTheOlderOne() throws Exception {
    service.create( star() );
    slowNext.set( true );
    java.util.concurrent.CompletableFuture<Object> older = java.util.concurrent.CompletableFuture.supplyAsync( () -> {
      try {
        return service.preview( "sales", null, null );
      } catch ( DatasetApiException e ) {
        return e;
      }
    } );
    assertTrue( started.await( 10, java.util.concurrent.TimeUnit.SECONDS ) );
    DatasetPreview.Result newer = service.preview( "sales", null, null );
    assertEquals( 3, newer.getRows().size() );
    Object old = older.get( 10, java.util.concurrent.TimeUnit.SECONDS );
    assertTrue( String.valueOf( old ), old instanceof DatasetApiException );
    assertEquals( "A newer preview replaced this one", ( (DatasetApiException) old ).getMessage() );
  }

  /** CWBA-74: calculated columns and a calculated measure, through the metadata layer's SQL as reports run it. */
  @Test
  public void calculationsArePreviewedAsReportsRunThem() {
    DatasetDefinition d = json.read( STAR
      .replace( "{\"name\":\"customer\",", "{\"name\":\"size\",\"expression\":\"IF([quantity] > 2, 'Big', 'Small')\",\"type\":\"STRING\","
        + "\"label\":\"Order size\"},{\"name\":\"doubled\",\"expression\":\"[sales] * 2\",\"type\":\"DECIMAL\"},{\"name\":\"customer\"," )
      .replace( "{\"name\":\"Quantity\",\"column\":\"quantity\",\"aggregation\":\"SUM\"}]",
        "{\"name\":\"Quantity\",\"column\":\"quantity\",\"aggregation\":\"SUM\"},{\"name\":\"Doubled\",\"column\":\"doubled\","
          + "\"aggregation\":\"SUM\"},{\"name\":\"Average price\",\"expression\":\"[Sales] / [Quantity]\",\"format\":\"#,##0.00\"}]" )
      .replace( "{\"name\":\"Customer\",\"levels\":[\"customer\"]}", "{\"name\":\"Customer\",\"levels\":[\"customer\"]},{\"name\":\"Size\",\"levels\":[\"size\"]}" ) );
    service.create( d );

    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setFields( List.of( "customer" ) );
    req.setMeasures( List.of( "Quantity", "Average price" ) );
    Map<Object, List<Object>> byCustomer = byFirst( service.preview( "sales", null, req ) );
    // Sales over quantity per customer, not the average of each row's price.
    assertEquals( 150.5 / 6, num( byCustomer.get( "Atelier" ).get( 1 ) ), 0.0001 );
    assertEquals( 10.0, num( byCustomer.get( "Signal" ).get( 1 ) ), 0.0001 );
    assertEquals( 100.0 / 8, num( byCustomer.get( "Mini Gifts" ).get( 1 ) ), 0.0001 );

    req.setFields( List.of( "size" ) );
    req.setMeasures( List.of( "Sales", "Doubled" ) );
    DatasetPreview.Result bySize = service.preview( "sales", null, req );
    assertEquals( "Order size", bySize.getColumns().get( 0 ).getLabel() );
    // HSQLDB types IF's text as CHAR(5) and pads "Big" (standard SQL; PostgreSQL and MySQL don't): compare trimmed.
    Map<Object, List<Object>> rows = new TreeMap<>();
    byFirst( bySize ).forEach( ( k, v ) -> rows.put( String.valueOf( k ).trim(), v ) );
    assertEquals( 150.5, num( rows.get( "Big" ).get( 0 ) ), 0.001 );
    assertEquals( 110.0, num( rows.get( "Small" ).get( 0 ) ), 0.001 );
    assertEquals( 301.0, num( rows.get( "Big" ).get( 1 ) ), 0.001 );

    // No quantity at all: the average is empty, not a division error.
    try ( Statement st = db.createStatement() ) {
      st.execute( "UPDATE ORDERFACT SET QUANTITYORDERED = 0 WHERE CUSTOMERNUMBER = 2" );
    } catch ( java.sql.SQLException e ) {
      throw new AssertionError( e );
    }
    req.setFields( List.of( "customer" ) );
    req.setMeasures( List.of( "Average price" ) );
    assertEquals( null, byFirst( service.preview( "sales", null, req ) ).get( "Signal" ).get( 0 ) );
  }

  /** CWBA-75: the preview shows the rows the dataset's row rules grant whoever asks, as reports do. */
  @Test
  public void rowRulesDecideWhichRowsEachPersonSees() {
    DatasetDefinition d = json.read( STAR.replace( "\"model\":", "\"security\":{\"rules\":["
      + "{\"role\":\"Atelier team\",\"column\":\"customer\",\"values\":[\"Atelier\"]},"
      + "{\"role\":\"Big accounts\",\"column\":\"customer\",\"values\":[\"Atelier\",\"Mini Gifts\"]},"
      + "{\"user\":\"boss\",\"allRows\":true}]},\"model\":" ) );
    service.create( d );
    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setFields( List.of( "customer" ) );
    req.setMeasures( List.of( "Sales" ) );
    java.util.function.Supplier<List<Object>> customers = () -> new ArrayList<>( byFirst( service.preview( "sales", null, req ) ).keySet() );

    viewer = new Viewer( "pat", List.of( "Authenticated", "Atelier team" ), a -> null );
    assertEquals( List.of( "Atelier" ), customers.get() );
    viewer = new Viewer( "pat", List.of( "Atelier team", "Big accounts" ), a -> null );
    assertEquals( List.of( "Atelier", "Mini Gifts" ), customers.get() );
    viewer = new Viewer( "boss", List.of( "Authenticated" ), a -> null );
    assertEquals( List.of( "Atelier", "Mini Gifts", "Signal" ), customers.get() );
    // No rule grants them anything: no rows, not every row.
    viewer = new Viewer( "eve", List.of( "Authenticated" ), a -> null );
    assertEquals( List.of(), customers.get() );

    // Administrators preview as a role without being in it; others may not.
    req.setAsRole( "Big accounts" );
    try {
      service.preview( "sales", null, req );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
    admin = true;
    assertEquals( List.of( "Atelier", "Mini Gifts" ), customers.get() );
  }

  /**
   * CWBA-75: a rule by user attribute grants each person the rows matching their session attribute. As on the platform,
   * someone whose session lacks the attribute sees no rows of the dataset at all.
   */
  @Test
  public void aUserAttributeRuleMatchesTheSessionsValue() {
    service.create( json.read( STAR.replace( "\"model\":", "\"security\":{\"rules\":["
      + "{\"column\":\"customer\",\"attribute\":\"account\"},{\"role\":\"Big accounts\",\"allRows\":true}]},\"model\":" ) ) );
    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setFields( List.of( "customer" ) );
    req.setMeasures( List.of( "Sales" ) );
    viewer = new Viewer( "sam", List.of( "Authenticated" ), a -> "account".equals( a ) ? "Signal" : null );
    assertEquals( List.of( "Signal" ), new ArrayList<>( byFirst( service.preview( "sales", null, req ) ).keySet() ) );
    viewer = new Viewer( "pat", List.of( "Big accounts" ), a -> null );
    assertEquals( List.of(), new ArrayList<>( byFirst( service.preview( "sales", null, req ) ).keySet() ) );
  }

  /** Review of #24: under row security, the source's raw rows are for those who may change the dataset. */
  @Test
  public void aSecuredDatasetsRawRowsAreForThoseWhoMayChangeIt() {
    service.create( json.read( STAR.replace( "\"model\":", "\"security\":{\"rules\":["
      + "{\"role\":\"Atelier team\",\"column\":\"customer\",\"values\":[\"Atelier\"]}]},\"model\":" ) ) );
    // Its owner may sample and profile it.
    assertEquals( 5, service.sample( "sales", 10, "ORDERFACT" ).getRows().size() );
    manage = false;
    for ( Runnable call : List.<Runnable>of( () -> service.sample( "sales", 10, null ), () -> service.profile( "sales", 10, null ) ) ) {
      try {
        call.run();
        fail();
      } catch ( DatasetApiException e ) {
        assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
      }
    }
    assertEquals( List.of(), service.joinWarnings( "sales" ) );
  }
}
