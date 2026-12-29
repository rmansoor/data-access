/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * CWBA-1256: a sample reads the query's column metadata before it runs the query, never while the result set's cursor is
 * open. PostgreSQL's driver answers a column's nullability or type name with a query of its own on the same connection;
 * CockroachDB refuses that while the cursor is open ("multiple active portals is in preview"). The database here is
 * HSQLDB behind recording proxies, so the order of the calls is what is checked.
 */
public class MetadataBeforeRowsTest {

  private Connection db;
  private final List<String> calls = new ArrayList<>();
  /** What the driver does when asked to describe a statement before it runs. */
  private enum Describe { NORMAL, NOTHING, REFUSES }

  private Describe describe = Describe.NORMAL;
  private TablesSourceAdapter tables;
  private SqlSourceAdapter sql;

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:order" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      st.execute( "CREATE TABLE t (id INTEGER NOT NULL PRIMARY KEY, name VARCHAR(20), amount DECIMAL(10,2))" );
      for ( int i = 1; i <= 30; i++ ) {
        st.execute( "INSERT INTO t VALUES (" + i + ", 'n" + i + "', " + i + ".50)" );
      }
    }
    ConnectionProvider connections = name -> proxy( Connection.class, db, ( m, real ) -> {
      if ( m.getName().equals( "prepareStatement" ) ) {
        return statement( (PreparedStatement) real );
      }
      return real;
    } );
    tables = new TablesSourceAdapter( connections, SourceLimits.standard() );
    sql = new SqlSourceAdapter( connections, SourceLimits.standard() );
  }

  @After
  public void tearDown() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "SHUTDOWN" );
    }
  }

  private interface Result {
    Object of( Method method, Object real ) throws Exception;
  }

  /** A proxy that passes every call to {@code target} and lets {@code result} replace what it returns. */
  @SuppressWarnings( "unchecked" )
  private <T> T proxy( Class<T> type, T target, Result result ) {
    return (T) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { type }, ( proxy, method, args ) -> {
      if ( method.getName().equals( "close" ) && type == Connection.class ) {
        return null; // a pool hands the connection back
      }
      Object real;
      try {
        real = method.invoke( target, args );
      } catch ( InvocationTargetException e ) {
        throw e.getCause();
      }
      return result.of( method, real );
    } );
  }

  private PreparedStatement statement( PreparedStatement real ) {
    return proxy( PreparedStatement.class, real, ( m, r ) -> {
      switch ( m.getName() ) {
        case "getMetaData":
          calls.add( "ps.getMetaData" );
          if ( describe == Describe.REFUSES ) {
            throw new SQLException( "can't describe before it runs" );
          }
          return describe == Describe.NOTHING ? null : metadata( (ResultSetMetaData) r );
        case "executeQuery":
          calls.add( "executeQuery" );
          return resultSet( (ResultSet) r );
        default:
          return r;
      }
    } );
  }

  private ResultSet resultSet( ResultSet real ) {
    return proxy( ResultSet.class, real, ( m, r ) -> {
      if ( m.getName().equals( "getMetaData" ) ) {
        calls.add( "rs.getMetaData" );
        return metadata( (ResultSetMetaData) r );
      }
      if ( m.getName().equals( "next" ) ) {
        calls.add( "rs.next" );
      }
      return r;
    } );
  }

  private ResultSetMetaData metadata( ResultSetMetaData real ) {
    return proxy( ResultSetMetaData.class, real, ( m, r ) -> {
      calls.add( "md." + m.getName() );
      return r;
    } );
  }

  private static Source tablesSource() {
    Source s = new Source();
    s.setType( SourceType.TABLES );
    s.setConnection( "Sample" );
    s.setTables( new ArrayList<>( List.of( "T" ) ) );
    return s;
  }

  private static Source sqlSource() {
    Source s = new Source();
    s.setType( SourceType.SQL );
    s.setConnection( "Sample" );
    s.setSql( "SELECT id, name, amount FROM t" );
    return s;
  }

  /** The columns were read, and every metadata call came before the query ran. */
  private void assertMetadataBeforeTheCursorOpens() {
    int run = calls.indexOf( "executeQuery" );
    assertTrue( "the query ran: " + calls, run >= 0 );
    assertTrue( "the columns were described: " + calls, calls.contains( "md.getColumnCount" ) );
    for ( int i = run; i < calls.size(); i++ ) {
      assertFalse( "no metadata call after the cursor is open: " + calls, calls.get( i ).startsWith( "md." )
        || calls.get( i ).equals( "rs.getMetaData" ) );
    }
  }

  @Test
  public void aTableSampleDescribesTheColumnsBeforeTheCursorOpens() {
    Sample s = tables.sample( tablesSource(), 5, null );
    assertEquals( "[ID:INTEGER, NAME:STRING, AMOUNT:DECIMAL]", s.getColumns().toString() );
    assertEquals( 5, s.getRows().size() );
    assertTrue( s.isTruncated() );
    assertMetadataBeforeTheCursorOpens();
    assertTrue( "the nullability was read too: " + calls, calls.contains( "md.isNullable" ) );
    assertTrue( "the type names were read too: " + calls, calls.contains( "md.getColumnTypeName" ) );
  }

  @Test
  public void aSqlSampleDescribesTheColumnsBeforeTheCursorOpens() {
    Sample s = sql.sample( sqlSource(), 5, null );
    assertEquals( "[ID:INTEGER, NAME:STRING, AMOUNT:DECIMAL]", s.getColumns().toString() );
    assertEquals( 5, s.getRows().size() );
    assertMetadataBeforeTheCursorOpens();
  }

  @Test
  public void aDriverThatCantDescribeBeforeRunningGetsTheOldOrder() {
    describe = Describe.NOTHING;
    Sample s = tables.sample( tablesSource(), 5, null );
    assertEquals( "[ID:INTEGER, NAME:STRING, AMOUNT:DECIMAL]", s.getColumns().toString() );
    assertEquals( 5, s.getRows().size() );
    assertTrue( "the metadata came from the result set: " + calls, calls.contains( "rs.getMetaData" ) );
  }

  @Test
  public void aDriverThatRefusesToDescribeBeforeRunningStillSamples() {
    describe = Describe.REFUSES;
    Sample s = sql.sample( sqlSource(), 5, null );
    assertEquals( "[ID:INTEGER, NAME:STRING, AMOUNT:DECIMAL]", s.getColumns().toString() );
    assertEquals( 5, s.getRows().size() );
  }

  @Test
  public void aRealQueryErrorIsStillTheDatabasesOwnMessage() {
    Source bad = sqlSource();
    bad.setSql( "SELECT nothing FROM t" );
    try {
      sql.sample( bad, 5, null );
      org.junit.Assert.fail( "the query is wrong" );
    } catch ( org.pentaho.platform.dataaccess.dataset.service.DatasetApiException e ) {
      assertTrue( e.getMessage(), e.getMessage().toLowerCase().contains( "nothing" ) );
    }
  }
}
