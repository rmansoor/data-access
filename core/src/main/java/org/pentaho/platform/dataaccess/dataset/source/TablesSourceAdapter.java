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

import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Tables on a named connection, given as "table" or "schema.table".
 * <p>
 * Each name is looked up in the database's own catalog (as written, then upper- and lower-case,
 * for databases that fold unquoted names), and SQL is only ever built from the names the database
 * returned, quoted, so a table name can't carry SQL.
 */
public class TablesSourceAdapter extends JdbcSourceSupport {

  static final String TABLES = "source.tables";

  /** How long a column's repeat check is reused: it reads the whole table, and the editor asks again on each check. */
  static final long REPEAT_CHECK_TTL_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos( 5 );
  private static final int REPEAT_CHECKS_KEPT = 500;
  /** The time, for the repeat checks' cache; replaced in tests. */
  java.util.function.LongSupplier clock = System::nanoTime;

  /** A column's repeat check: a value it repeats, or none; and when it was read. */
  private static final class RepeatCheck {
    final String repeated;
    final long at;

    RepeatCheck( String repeated, long at ) {
      this.repeated = repeated;
      this.at = at;
    }
  }

  /** Recent repeat checks, by connection, table and column; the oldest go first. */
  private final java.util.Map<String, RepeatCheck> repeatChecks = java.util.Collections.synchronizedMap(
    new java.util.LinkedHashMap<String, RepeatCheck>( 16, 0.75f, true ) {
      @Override
      protected boolean removeEldestEntry( java.util.Map.Entry<String, RepeatCheck> eldest ) {
        return size() > REPEAT_CHECKS_KEPT;
      }
    } );

  public TablesSourceAdapter( ConnectionProvider connections, SourceLimits limits ) {
    super( connections, limits );
  }

  @Override
  public SourceType type() {
    return SourceType.TABLES;
  }

  @Override
  public List<SourceColumn> schema( Source source ) {
    requireTables( source );
    return withConnection( source.getConnection(), c -> {
      DatabaseMetaData md = c.getMetaData();
      List<SourceColumn> columns = new ArrayList<>();
      List<String> names = source.getTables();
      for ( int i = 0; i < names.size(); i++ ) {
        Table t = sourceTable( md, source, i );
        try ( ResultSet rs = md.getColumns( t.catalog, escape( md, t.schema ), escape( md, t.name ), "%" ) ) {
          while ( rs.next() ) {
            int nullable = rs.getInt( "NULLABLE" );
            columns.add( new SourceColumn( rs.getString( "COLUMN_NAME" ),
              JdbcValues.columnType( rs.getInt( "DATA_TYPE" ), rs.getInt( "DECIMAL_DIGITS" ) ), rs.getString( "TYPE_NAME" ),
              nullable == DatabaseMetaData.columnNullableUnknown ? null : nullable == DatabaseMetaData.columnNullable,
              names.get( i ) ) );
          }
        }
      }
      return columns;
    } );
  }

  @Override
  public Sample sample( Source source, int limit, String table ) {
    requireTables( source );
    List<String> names = source.getTables();
    int index = table == null ? 0 : names.indexOf( table );
    if ( index < 0 ) {
      throw invalid( "table", "\"" + table + "\" is not one of this dataset's tables" );
    }
    String name = names.get( index );
    return withConnection( source.getConnection(), c -> {
      Table t = sourceTable( c.getMetaData(), source, index );
      String sql = "SELECT * FROM " + t.quoted( c );
      try ( Statement st = capped( c.createStatement(), limit + 1 ); ResultSet rs = st.executeQuery( sql ) ) {
        return JdbcValues.read( rs, JdbcValues.columns( rs.getMetaData(), name ), limit );
      }
    } );
  }

  /** The most tables {@link #list(String)} returns. */
  public static final int MAX_LISTED = 5000;

  /** Schemas that hold the database's own catalog, never user data. Compared case-insensitively. */
  private static final Set<String> SYSTEM_SCHEMAS = Set.of( "information_schema", "system_lobs", "pg_catalog", "pg_toast",
    "sys", "system", "mysql", "performance_schema", "ctxsys", "mdsys", "xdb", "outln", "dbsnmp", "wmsys", "ordsys", "olapsys",
    "appqossys", "audsys", "gsmadmin_internal", "lbacsys", "dvsys", "ojvmsys", "sysibm", "syscat", "sysstat", "sysfun", "sysproc" );

  /**
   * The tables and views on a connection, by schema and name, leaving out the database's own
   * catalog schemas; at most {@link #MAX_LISTED}. Read-only, like every read here.
   */
  public TableList list( String connection ) {
    return withConnection( connection, c -> {
      List<TableList.Entry> found = new ArrayList<>();
      boolean truncated = false;
      try ( ResultSet rs = c.getMetaData().getTables( null, null, "%", new String[] { "TABLE", "VIEW" } ) ) {
        while ( rs.next() ) {
          String schema = rs.getString( "TABLE_SCHEM" );
          if ( schema != null && SYSTEM_SCHEMAS.contains( schema.toLowerCase( Locale.ROOT ) ) ) {
            continue;
          }
          if ( found.size() == MAX_LISTED ) {
            truncated = true;
            break;
          }
          found.add( new TableList.Entry( schema, rs.getString( "TABLE_NAME" ), rs.getString( "TABLE_TYPE" ) ) );
        }
      }
      found.sort( java.util.Comparator.comparing( ( TableList.Entry e ) -> e.getSchema() == null ? "" : e.getSchema(),
        String.CASE_INSENSITIVE_ORDER ).thenComparing( TableList.Entry::getName, String.CASE_INSENSITIVE_ORDER ) );
      return new TableList( found, truncated );
    } );
  }

  /**
   * Joins the source's tables could use (CWBA-73): the foreign keys the database declares between them, then columns
   * named like another table's one-column primary key. Each from its many side; composite keys are left out (a
   * dataset joins on one column each).
   */
  public List<JoinSuggestion> suggestJoins( Source source ) {
    requireTables( source );
    return withConnection( source.getConnection(), c -> {
      DatabaseMetaData md = c.getMetaData();
      List<String> names = source.getTables();
      List<Table> tables = new ArrayList<>();
      for ( int i = 0; i < names.size(); i++ ) {
        tables.add( sourceTable( md, source, i ) );
      }
      List<JoinSuggestion> out = new ArrayList<>();
      Set<String> seen = new java.util.HashSet<>();
      for ( int i = 0; i < tables.size(); i++ ) {
        Table t = tables.get( i );
        // Foreign key name -> [pk table, pk column, fk column], dropping composite keys.
        java.util.Map<String, String[]> keys = new java.util.LinkedHashMap<>();
        Set<String> composite = new java.util.HashSet<>();
        try ( ResultSet rs = md.getImportedKeys( t.catalog, t.schema, t.name ) ) {
          while ( rs.next() ) {
            String key = rs.getString( "PKTABLE_SCHEM" ) + "." + rs.getString( "PKTABLE_NAME" ) + "/" + rs.getString( "FK_NAME" );
            if ( keys.containsKey( key ) || rs.getInt( "KEY_SEQ" ) > 1 ) {
              composite.add( key );
            }
            keys.put( key, new String[] { rs.getString( "PKTABLE_SCHEM" ), rs.getString( "PKTABLE_NAME" ), rs.getString( "PKCOLUMN_NAME" ),
              rs.getString( "FKCOLUMN_NAME" ) } );
          }
        }
        for ( java.util.Map.Entry<String, String[]> k : keys.entrySet() ) {
          // A table used under several names (CWBA-187) is suggested under each.
          for ( int to = 0; to < tables.size(); to++ ) {
            Table pk = tables.get( to );
            boolean same = pk.name.equalsIgnoreCase( k.getValue()[ 1 ] )
              && ( k.getValue()[ 0 ] == null || pk.schema == null || pk.schema.equalsIgnoreCase( k.getValue()[ 0 ] ) );
            if ( same && !composite.contains( k.getKey() ) && to != i ) {
              add( out, seen, new JoinSuggestion( names.get( i ), k.getValue()[ 3 ], names.get( to ), k.getValue()[ 2 ],
                JoinSuggestion.Reason.FOREIGN_KEY ) );
            }
          }
        }
      }
      // By name: a column called like another table's one-column primary key.
      List<String> primaryKeys = new ArrayList<>();
      List<List<String>> columns = new ArrayList<>();
      for ( Table t : tables ) {
        List<String> pk = new ArrayList<>();
        try ( ResultSet rs = md.getPrimaryKeys( t.catalog, t.schema, t.name ) ) {
          while ( rs.next() ) {
            pk.add( rs.getString( "COLUMN_NAME" ) );
          }
        }
        primaryKeys.add( pk.size() == 1 ? pk.get( 0 ) : null );
        List<String> cols = new ArrayList<>();
        try ( ResultSet rs = md.getColumns( t.catalog, escape( md, t.schema ), escape( md, t.name ), "%" ) ) {
          while ( rs.next() ) {
            cols.add( rs.getString( "COLUMN_NAME" ) );
          }
        }
        columns.add( cols );
      }
      for ( int to = 0; to < tables.size(); to++ ) {
        String pk = primaryKeys.get( to );
        for ( int from = 0; pk != null && from < tables.size(); from++ ) {
          if ( from == to || pk.equalsIgnoreCase( primaryKeys.get( from ) ) ) {
            continue; // the same key on both sides is one-to-one, not a lookup
          }
          for ( String col : columns.get( from ) ) {
            if ( col.equalsIgnoreCase( pk ) ) {
              add( out, seen, new JoinSuggestion( names.get( from ), col, names.get( to ), pk, JoinSuggestion.Reason.NAME ) );
            }
          }
        }
      }
      // Neither keys nor a primary key (Steel Wheels' CUSTOMER_W_TER declares none, CWBA-79): a key-like column the first
      // table, the fact table, shares with a table nothing looks up yet.
      Set<String> lookedUp = new java.util.HashSet<>();
      out.forEach( j -> lookedUp.add( j.getToTable().toLowerCase( java.util.Locale.ROOT ) ) );
      for ( int to = 1; to < tables.size(); to++ ) {
        if ( lookedUp.contains( names.get( to ).toLowerCase( java.util.Locale.ROOT ) ) ) {
          continue;
        }
        for ( String col : columns.get( 0 ) ) {
          String match = columns.get( to ).stream().filter( col::equalsIgnoreCase ).findFirst().orElse( null );
          if ( match != null && KEYISH.matcher( col ).matches() ) {
            add( out, seen, new JoinSuggestion( names.get( 0 ), col, names.get( to ), match, JoinSuggestion.Reason.NAME ) );
            break;
          }
        }
      }
      return out;
    } );
  }

  /** Column names that read as keys: CUSTOMERNUMBER, PRODUCTCODE, OFFICE_ID. */
  private static final java.util.regex.Pattern KEYISH = java.util.regex.Pattern.compile( "(?i).*(id|number|code|key|no)" );

  private static void add( List<JoinSuggestion> out, Set<String> seen, JoinSuggestion s ) {
    String key = ( s.getFromTable() + "." + s.getFromColumn() + ">" + s.getToTable() + "." + s.getToColumn() ).toLowerCase( Locale.ROOT );
    if ( seen.add( key ) ) {
      out.add( s );
    }
  }

  /**
   * Joins whose looked-up side repeats a value (CWBA-73): the one side of a many-to-one join should be unique, or every
   * row on the many side is counted once per repeat and totals across the join grow. One message per such join, with
   * an example value; at most one repeated row is read for each.
   */
  public List<String> repeatedKeys( Source source, List<DatasetDefinition.Relationship> relationships ) {
    requireTables( source );
    return withConnection( source.getConnection(), c -> {
      DatabaseMetaData md = c.getMetaData();
      List<String> out = new ArrayList<>();
      for ( int i = 0; i < relationships.size(); i++ ) {
        DatasetDefinition.Relationship r = relationships.get( i );
        boolean reversed = r.getCardinality() == DatasetDefinition.Cardinality.ONE_TO_MANY;
        String tableName = reversed ? r.getFromTable() : r.getToTable();
        String columnName = reversed ? r.getFromColumn() : r.getToColumn();
        if ( tableName == null || columnName == null || r.getCardinality() == DatasetDefinition.Cardinality.ONE_TO_ONE ) {
          continue;
        }
        Table t = resolve( md, source.tableOf( tableName ), "relationships[" + i + "]", source.getConnection() );
        String column = null;
        try ( ResultSet rs = md.getColumns( t.catalog, escape( md, t.schema ), escape( md, t.name ), "%" ) ) {
          while ( rs.next() ) {
            if ( rs.getString( "COLUMN_NAME" ).equalsIgnoreCase( columnName ) ) {
              column = rs.getString( "COLUMN_NAME" );
            }
          }
        }
        if ( column == null ) {
          continue; // publishing says so
        }
        String repeated = repeatedValue( c, md, source.getConnection(), t, column );
        if ( repeated != null ) {
          out.add( "Relationship " + ( i + 1 ) + " looks up \"" + tableName + "\" by " + column + ", which repeats (\"" + repeated
            + "\" appears more than once): each row it joins is counted once per repeat, so totals across it come out too large" );
        }
      }
      return out;
    } );
  }

  /**
   * Whether a column of one of the source's tables repeats a value (CWBA-186): true, false, or null when the table or
   * column isn't there. Reads at most one repeated value; the answer is reused for a while (see repeatedValue).
   */
  public Boolean repeats( Source source, String table, String column ) {
    requireTables( source );
    return withConnection( source.getConnection(), c -> {
      DatabaseMetaData md = c.getMetaData();
      Table t = resolve( md, source.tableOf( table ), "table", source.getConnection() );
      String found = null;
      try ( ResultSet rs = md.getColumns( t.catalog, escape( md, t.schema ), escape( md, t.name ), "%" ) ) {
        while ( rs.next() ) {
          if ( rs.getString( "COLUMN_NAME" ).equalsIgnoreCase( column ) ) {
            found = rs.getString( "COLUMN_NAME" );
          }
        }
      }
      if ( found == null ) {
        return null;
      }
      return repeatedValue( c, md, source.getConnection(), t, found ) != null;
    } );
  }

  /**
   * A value the column repeats, or null when each value appears once. The check reads the whole table (GROUP BY), so
   * its answer is reused for {@link #REPEAT_CHECK_TTL_NANOS}: validating, publishing and previewing ask again often.
   */
  private String repeatedValue( Connection c, DatabaseMetaData md, String connection, Table t, String column ) throws SQLException {
    String key = connection + "\u0000" + t.catalog + "\u0000" + t.schema + "\u0000" + t.name + "\u0000" + column;
    long now = clock.getAsLong();
    RepeatCheck known = repeatChecks.get( key );
    if ( known != null && now - known.at < REPEAT_CHECK_TTL_NANOS ) {
      return known.repeated;
    }
    String q = Table.quote( column, md.getIdentifierQuoteString() );
    String sql = "SELECT " + q + " FROM " + t.quoted( c ) + " WHERE " + q + " IS NOT NULL GROUP BY " + q + " HAVING COUNT(*) > 1";
    String repeated = null;
    try ( Statement st = capped( c.createStatement(), 1 ); ResultSet rs = st.executeQuery( sql ) ) {
      if ( rs.next() ) {
        repeated = String.valueOf( rs.getString( 1 ) );
      }
    }
    repeatChecks.put( key, new RepeatCheck( repeated, now ) );
    return repeated;
  }

  // ------------------------------------------------------------------------------------------------

  private static void requireTables( Source source ) {
    if ( source.getTables() == null || source.getTables().isEmpty() ) {
      throw invalid( TABLES, "needs at least one table" );
    }
  }

  /** A table as the database names it. */
  static final class Table {
    final String catalog;
    final String schema;
    final String name;

    Table( String catalog, String schema, String name ) {
      this.catalog = catalog;
      this.schema = schema;
      this.name = name;
    }

    String quoted( Connection c ) throws SQLException {
      String q = c.getMetaData().getIdentifierQuoteString();
      return ( schema == null || schema.isEmpty() ? "" : quote( schema, q ) + "." ) + quote( name, q );
    }

    static String quote( String identifier, String q ) {
      if ( q == null || q.trim().isEmpty() ) {
        // No quoting in this database: only plain names are safe to use.
        if ( !identifier.matches( "[A-Za-z_][A-Za-z0-9_$]*" ) ) {
          throw invalid( TABLES, "can't use \"" + identifier + "\": the database has no way to quote it" );
        }
        return identifier;
      }
      return q + identifier.replace( q, q + q ) + q;
    }
  }

  /**
   * The source's {@code i}th table. An alias (CWBA-187) reads its table; it may not also be the name of a table the
   * connection can see, or the model would say one table and read another.
   */
  static Table sourceTable( DatabaseMetaData md, Source source, int i ) throws SQLException {
    String name = source.getTables().get( i );
    String table = source.tableOf( name );
    if ( !table.equals( name ) ) {
      Table same = find( md, name );
      if ( same != null ) {
        throw invalid( "source.aliases." + name, "is also the name of a table the connection \"" + source.getConnection()
          + "\" can see (\"" + ( same.schema == null ? "" : same.schema + "." ) + same.name + "\"); choose a name no table has" );
      }
    }
    return resolve( md, table, TABLES + "[" + i + "]", source.getConnection() );
  }

  /** The table or view a plain "table" or "schema.table" name finds, or null. */
  private static Table find( DatabaseMetaData md, String given ) throws SQLException {
    String[] parts = given.split( "\\.", -1 );
    if ( parts.length < 1 || parts.length > 2 || Arrays.stream( parts ).anyMatch( p -> p.trim().isEmpty() ) ) {
      return null;
    }
    try {
      return resolve( md, given, "", "" );
    } catch ( RuntimeException notThere ) {
      return null;
    }
  }

  static Table resolve( DatabaseMetaData md, String given, String path, String connection ) throws SQLException {
    String[] parts = given == null ? new String[ 0 ] : given.split( "\\.", -1 );
    if ( parts.length < 1 || parts.length > 2 || Arrays.stream( parts ).anyMatch( p -> p.trim().isEmpty() ) ) {
      throw invalid( path, "must be \"table\" or \"schema.table\", not \"" + given + "\"" );
    }
    String schema = parts.length == 2 ? parts[ 0 ].trim() : null;
    String table = parts[ parts.length - 1 ].trim();
    for ( String[] candidate : spellings( schema, table ) ) {
      try ( ResultSet rs = md.getTables( null, escape( md, candidate[ 0 ] ), escape( md, candidate[ 1 ] ),
        new String[] { "TABLE", "VIEW" } ) ) {
        while ( rs.next() ) {
          String foundSchema = rs.getString( "TABLE_SCHEM" );
          String foundName = rs.getString( "TABLE_NAME" );
          // The patterns are escaped, but some drivers still match loosely: insist on the exact name.
          if ( foundName.equals( candidate[ 1 ] ) && ( candidate[ 0 ] == null || candidate[ 0 ].equals( foundSchema ) ) ) {
            return new Table( rs.getString( "TABLE_CAT" ), foundSchema, foundName );
          }
        }
      }
    }
    throw invalid( path, "names no table or view the connection \"" + connection + "\" can see (\"" + given + "\")" );
  }

  private static List<String[]> spellings( String schema, String table ) {
    Set<List<String>> seen = new LinkedHashSet<>();
    seen.add( Arrays.asList( schema, table ) );
    seen.add( Arrays.asList( upper( schema ), upper( table ) ) );
    seen.add( Arrays.asList( lower( schema ), lower( table ) ) );
    List<String[]> out = new ArrayList<>();
    for ( List<String> s : seen ) {
      out.add( new String[] { s.get( 0 ), s.get( 1 ) } );
    }
    return out;
  }

  private static String upper( String s ) {
    return s == null ? null : s.toUpperCase( Locale.ROOT );
  }

  private static String lower( String s ) {
    return s == null ? null : s.toLowerCase( Locale.ROOT );
  }

  /** A metadata search pattern that matches only this exact name. */
  static String escape( DatabaseMetaData md, String name ) throws SQLException {
    if ( name == null ) {
      return null;
    }
    String esc = md.getSearchStringEscape();
    if ( esc == null || esc.isEmpty() ) {
      return name;
    }
    return name.replace( esc, esc + esc ).replace( "_", esc + "_" ).replace( "%", esc + "%" );
  }
}
