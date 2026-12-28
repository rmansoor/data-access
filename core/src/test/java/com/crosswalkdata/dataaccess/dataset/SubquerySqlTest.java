/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */
package com.crosswalkdata.dataaccess.dataset;

import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.di.core.database.MSSQLServerDatabaseMeta;
import org.pentaho.di.core.plugins.DatabasePluginType;
import org.pentaho.di.core.plugins.PluginRegistry;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** CWBA-1245: a dataset's SQL as it goes inside ( … ) in reports' and previews' queries. */
public class SubquerySqlTest {

  @BeforeClass
  public static void databaseTypes() throws Exception {
    PluginRegistry.addPluginType( DatabasePluginType.getInstance() );
    PluginRegistry.init( true );
  }

  private static String of( String sql, String dialect ) {
    return SubquerySql.of( sql, dialect ).getSql();
  }

  @Test
  public void trailingSemicolonsAndCommentsAreAlwaysLeftOut() {
    for ( String dialect : new String[] { null, "HYPERSONIC", "POSTGRESQL", "MYSQL", "ORACLE", "MSSQLNATIVE" } ) {
      assertEquals( dialect, "SELECT a FROM t", of( "SELECT a FROM t;", dialect ) );
      assertEquals( dialect, "SELECT a FROM t", of( "SELECT a FROM t ; ;\n", dialect ) );
      assertEquals( dialect, "SELECT a FROM t", of( "SELECT a FROM t -- the closing ) would be in here", dialect ) );
      assertEquals( dialect, "SELECT a FROM t", of( "SELECT a FROM t; -- done\n", dialect ) );
      assertEquals( dialect, "SELECT a FROM t", of( "SELECT a FROM t /* note */  \n", dialect ) );
      assertEquals( dialect, "SELECT a -- the a\nFROM t", of( "SELECT a -- the a\nFROM t -- end", dialect ) );
    }
  }

  @Test
  public void aSemicolonOrCommentMarkerInsideAValueOrNameIsKept() {
    for ( String dialect : new String[] { null, "POSTGRESQL", "MYSQL", "MSSQL" } ) {
      assertEquals( dialect, "SELECT 'a;b -- c' AS x FROM t", of( "SELECT 'a;b -- c' AS x FROM t;", dialect ) );
      assertEquals( dialect, "SELECT a FROM t WHERE b = 'x--'", of( "SELECT a FROM t WHERE b = 'x--'; -- why", dialect ) );
      assertEquals( dialect, "SELECT 'it''s; /* not */' AS x", of( "SELECT 'it''s; /* not */' AS x;", dialect ) );
    }
    assertEquals( "SELECT a AS \"x;--y\" FROM t", of( "SELECT a AS \"x;--y\" FROM t;", "POSTGRESQL" ) );
    assertEquals( "SELECT `x;--y` FROM t", of( "SELECT `x;--y` FROM t;", "MYSQL" ) );
    assertEquals( "SELECT [x;--y] FROM t", of( "SELECT [x;--y] FROM t;", "MSSQL" ) );
  }

  @Test
  public void postgresqlDollarQuotesAreValues() {
    assertEquals( "SELECT $$a; -- b$$ AS x FROM t", of( "SELECT $$a; -- b$$ AS x FROM t; -- end", "POSTGRESQL" ) );
    assertEquals( "SELECT $q$it's; /* x */$q$ AS x", of( "SELECT $q$it's; /* x */$q$ AS x;", "POSTGRESQL" ) );
    // a name with $ in it, and a parameter, are not dollar quotes
    assertEquals( "SELECT * FROM V$SESSION", of( "SELECT * FROM V$SESSION; -- sessions", "ORACLE" ) );
    assertEquals( "SELECT a FROM t WHERE b = $1", of( "SELECT a FROM t WHERE b = $1;", "POSTGRESQL" ) );
  }

  @Test
  public void mysqlReadsItsOwnWay() {
    // 1--1 is arithmetic in MySQL, not a comment
    assertEquals( "SELECT 1--1", of( "SELECT 1--1;", "MYSQL" ) );
    assertEquals( "SELECT a FROM t", of( "SELECT a FROM t; # done", "MYSQL" ) );
    assertEquals( "SELECT 'it\\'s; -- x' FROM t", of( "SELECT 'it\\'s; -- x' FROM t;", "MYSQL" ) );
  }

  /** Other databases keep a derived table's order in practice, and people may rely on it. */
  @Test
  public void aTrailingOrderByIsKeptWhereTheDatabaseAllowsIt() {
    for ( String dialect : new String[] { null, "HYPERSONIC", "POSTGRESQL", "MYSQL", "ORACLE", "H2" } ) {
      SubquerySql.Result r = SubquerySql.of( "SELECT a FROM t GROUP BY a ORDER BY a DESC;", dialect );
      assertEquals( dialect, "SELECT a FROM t GROUP BY a ORDER BY a DESC", r.getSql() );
      assertFalse( dialect, r.isOrderByDropped() );
    }
  }

  @Test
  public void sqlServerLosesATrailingOrderByThatOnlySorts() {
    for ( String dialect : new String[] { "MSSQL", "MSSQLNATIVE", "sqlserver", "azure-sql", "synapse" } ) {
      SubquerySql.Result r = SubquerySql.of( "SELECT a, count(*) n FROM t GROUP BY a -- by a\nORDER BY n DESC;", dialect );
      assertEquals( dialect, "SELECT a, count(*) n FROM t GROUP BY a", r.getSql() );
      assertTrue( dialect, r.isOrderByDropped() );
    }
  }

  @Test
  public void sqlServerKeepsAnOrderByThatPicksRowsOrIsInParentheses() {
    for ( String sql : List.of( "SELECT TOP 5 a FROM t ORDER BY a", "SELECT DISTINCT TOP 5 a FROM t ORDER BY a",
      "SELECT a FROM t ORDER BY a OFFSET 5 ROWS FETCH NEXT 10 ROWS ONLY", "SELECT a FROM t ORDER BY a FOR XML PATH",
      "SELECT a, row_number() OVER (ORDER BY b) r FROM t", "SELECT * FROM (SELECT TOP 3 a FROM t ORDER BY a) x" ) ) {
      SubquerySql.Result r = SubquerySql.of( sql + ";", "MSSQLNATIVE" );
      assertEquals( sql, r.getSql() );
      assertFalse( sql, r.isOrderByDropped() );
    }
  }

  @Test
  public void everySqlServerTypeKettleKnowsRefusesItAndOthersDont() {
    Map<String, ?> all = DatabaseMeta.getDatabaseInterfacesMap();
    List<String> sqlServers = all.entrySet().stream().filter( e -> e.getValue() instanceof MSSQLServerDatabaseMeta )
      .map( Map.Entry::getKey ).collect( Collectors.toList() );
    assertTrue( sqlServers.toString(), sqlServers.containsAll( List.of( "MSSQL", "MSSQLNATIVE" ) ) );
    sqlServers.forEach( id -> assertTrue( id, SubquerySql.refusesOrderBy( id ) ) );
    for ( String other : new String[] { "POSTGRESQL", "MYSQL", "HYPERSONIC", "ORACLE", "H2", "GENERIC", "" } ) {
      assertFalse( other, SubquerySql.refusesOrderBy( other ) );
    }
  }

  @Test
  public void unreadableSqlIsReturnedAsWritten() {
    assertEquals( "SELECT 'never closed;", of( "SELECT 'never closed;  \n", "POSTGRESQL" ) );
    assertEquals( "", of( " ; ", null ) );
    assertEquals( null, of( null, null ) );
  }
}
