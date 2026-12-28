/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.model;

import org.pentaho.metadata.model.SqlDataSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Cardinality;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.JoinType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Relationship;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.StagedColumn;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Where a dataset's rows are read from when it is queried: the connection, and the tables (or query)
 * holding them. A file's rows are in its staging table; a query is used as an inline SQL table; a
 * TABLES source is one table, or several joined as a star or a snowflake: one fact table, every other
 * table reached from it by exactly one chain of many-to-one relationships (CWBA-73). Each kept column of the
 * definition is mapped to its table and column.
 */
public final class PhysicalSource {

  /** One table (or the query) and the definition columns read from it. */
  public static final class Table {
    private final String schema;
    private final String name;
    private final String sql;
    /** The name the definition uses for this table when it is used under another name (CWBA-187), else null. */
    private String alias;
    private final Map<String, String> columns = new LinkedHashMap<>();
    private final Set<String> keys = new LinkedHashSet<>();
    /** Calculated columns (CWBA-74) worked out on this table's rows: the expression of each, by its column id. */
    private final Map<String, org.pentaho.platform.dataaccess.dataset.expression.Expression> formulas = new LinkedHashMap<>();
    /** The table column each name of a formula reads, by the definition column's name (hidden ones included). */
    private final Map<String, String> formulaInputs = new LinkedHashMap<>();
    private boolean fact;
    /** The join that reaches this table from the fact table's side; null for the fact table and a single table. */
    private Join parent;

    Table( String schema, String name, String sql ) {
      this.schema = schema;
      this.name = name;
      this.sql = sql;
    }

    /** The table's schema, or null. */
    public String getSchema() {
      return schema;
    }

    /** The table, or null for a query. */
    public String getName() {
      return name;
    }

    /** The name the definition uses when the table is used under another name (a role, such as SHIP_DATE), else null. */
    public String getAlias() {
      return alias;
    }

    /** The query, or null for a table. */
    public String getSql() {
      return sql;
    }

    /** The table column of each kept definition column read from this table, by the definition column's name. */
    public Map<String, String> getColumns() {
      return columns;
    }

    /** Columns that only joins use: in the table, but not offered to report users. */
    public Set<String> getKeys() {
      return keys;
    }

    /** Calculated columns worked out on this table's rows: the expression of each, by the column id in {@link #getColumns()}. */
    public Map<String, org.pentaho.platform.dataaccess.dataset.expression.Expression> getFormulas() {
      return formulas;
    }

    /** The table column a formula's name reads: the definition column's name to the table column. */
    public String formulaInput( String definitionColumn ) {
      return formulaInputs.get( definitionColumn );
    }

    /** Whether this is the table the measures are on (with several tables). */
    public boolean isFact() {
      return fact;
    }

    /** The join that reaches this table from the fact table's side (null for the fact table). */
    public Join getParent() {
      return parent;
    }

    /** The joins from the fact table to this table, in order: one for a star's table, more in a snowflake. */
    public List<Join> pathFromFact() {
      List<Join> path = new ArrayList<>();
      for ( Join j = parent; j != null; j = j.from.parent ) {
        path.add( 0, j );
      }
      return path;
    }

    /** The table as the definition names it (its alias, or schema.table). */
    String qualified() {
      return alias != null ? alias : schema == null ? name : schema + "." + name;
    }
  }

  /** A join from a table to the one it looks up (many to one): from the fact table, or along a snowflake's branch. */
  public static final class Join {
    private final Table from;
    private final String fromColumn;
    private final Table to;
    private final String toColumn;
    private final boolean outer;

    Join( Table from, String fromColumn, Table to, String toColumn, boolean outer ) {
      this.from = from;
      this.fromColumn = fromColumn;
      this.to = to;
      this.toColumn = toColumn;
      this.outer = outer;
    }

    public Table getFrom() {
      return from;
    }

    public String getFromColumn() {
      return fromColumn;
    }

    public Table getTo() {
      return to;
    }

    public String getToColumn() {
      return toColumn;
    }

    /** Whether fact rows without a match are kept (a left outer join). */
    public boolean isOuter() {
      return outer;
    }
  }

  private final String connection;
  private final SqlDataSource dataSource;
  private final List<Table> tables;
  private final List<Join> joins;

  private PhysicalSource( String connection, SqlDataSource dataSource, List<Table> tables, List<Join> joins ) {
    this.connection = connection;
    this.dataSource = dataSource;
    this.tables = tables;
    this.joins = joins;
  }

  /**
   * The physical source of a definition.
   *
   * @param connection the name of the connection the rows are read through (for a file, the staging connection)
   * @param dataSource that connection, as the metadata layer describes it
   * @throws DatasetApiException VALIDATION_FAILED when the definition can't be published yet: a file not
   *                             loaded, joins that aren't one tree from a fact table, or a column the source doesn't have
   */
  public static PhysicalSource of( DatasetDefinition d, String connection, SqlDataSource dataSource ) {
    PhysicalSource ps = read( d, connection, dataSource );
    ps.calculated( d );
    ps.secured( d );
    return ps;
  }

  /** The table and table column of each column a row rule reads (CWBA-75), hidden ones included. */
  private final Map<String, Map.Entry<Table, String>> ruleColumns = new LinkedHashMap<>();

  /** The table and table column a row rule's column reads, or null when no rule reads it. */
  public Map.Entry<Table, String> ruleColumn( String column ) {
    return ruleColumns.get( column );
  }

  /** Places each column the row rules read: a hidden one joins its table as a key (in the table, not offered). */
  private void secured( DatasetDefinition d ) {
    if ( d.getSecurity() == null ) {
      return;
    }
    Map<String, Column> byName = new HashMap<>();
    d.getColumns().forEach( c -> byName.put( c.getName(), c ) );
    for ( DatasetDefinition.RowRule r : d.getSecurity().getRules() ) {
      if ( r == null || r.isAllRows() || r.getColumn() == null || ruleColumns.containsKey( r.getColumn() ) ) {
        continue;
      }
      Map.Entry<Table, String> at = place( r.getColumn(), byName );
      if ( at == null ) {
        throw problem( "security", "a rule reads \"" + r.getColumn() + "\", which isn't a column the source has" );
      }
      ruleColumns.put( r.getColumn(), at );
    }
  }

  /** Where a source column is read: its table and table column; a hidden one is added to its table as a key. */
  private Map.Entry<Table, String> place( String name, Map<String, Column> byName ) {
    for ( Table x : tables ) {
      if ( x.columns.containsKey( name ) && !x.formulas.containsKey( x.columns.get( name ) ) ) {
        return Map.entry( x, x.columns.get( name ) );
      }
    }
    Column hidden = byName.get( name );
    if ( hidden == null || hidden.isCalculated() ) {
      return null;
    }
    Table t = tables.size() == 1 ? tables.get( 0 )
      : tables.stream().filter( x -> x.qualified().equals( hidden.getTable() ) ).findFirst().orElse( null );
    if ( t == null ) {
      return null;
    }
    String column = hiddenColumns.getOrDefault( name, sourceName( hidden ) );
    t.keys.add( column );
    return Map.entry( t, column );
  }

  /** The id of a calculated column in its table: it is worked out, not read, so its name can't clash with a table column. */
  public static String calculatedId( String name ) {
    return "CALC_" + name.toUpperCase( java.util.Locale.ROOT ).replaceAll( "[^A-Z0-9_]", "_" );
  }

  /**
   * Places each kept calculated column (CWBA-74) on the table its expression reads, with the table column of each
   * name it uses. A hidden column it reads joins the table as a key: in the table, not offered to report users.
   */
  private void calculated( DatasetDefinition d ) {
    Map<String, Column> byName = new HashMap<>();
    d.getColumns().forEach( c -> byName.put( c.getName(), c ) );
    for ( Column c : kept( d ) ) {
      if ( !c.isCalculated() ) {
        continue;
      }
      org.pentaho.platform.dataaccess.dataset.expression.Expression e;
      try {
        e = org.pentaho.platform.dataaccess.dataset.expression.Expression.parse( c.getExpression() );
      } catch ( org.pentaho.platform.dataaccess.dataset.expression.Expression.Problem p ) {
        throw problem( "columns", "\"" + c.getName() + "\": " + p.describe() );
      }
      Table on = null;
      Map<String, String> inputs = new LinkedHashMap<>();
      for ( String ref : e.references() ) {
        Table t = null;
        String column = null;
        for ( Table x : tables ) {
          if ( x.columns.containsKey( ref ) && !x.formulas.containsKey( x.columns.get( ref ) ) ) {
            t = x;
            column = x.columns.get( ref );
          }
        }
        Column hidden = byName.get( ref );
        if ( t == null && hidden != null && !hidden.isCalculated() ) {
          // Hidden: not read for reports, so read here for the calculation.
          t = tables.size() == 1 ? tables.get( 0 )
            : tables.stream().filter( x -> x.qualified().equals( hidden.getTable() ) ).findFirst().orElse( null );
          column = t == null ? null : hiddenColumns.getOrDefault( ref, sourceName( hidden ) );
          if ( t != null ) {
            t.keys.add( column );
          }
        }
        if ( t == null || column == null ) {
          throw problem( "columns", "\"" + c.getName() + "\" reads [" + ref + "], which isn't a column the source has" );
        }
        if ( on != null && on != t ) {
          throw problem( "columns", "\"" + c.getName() + "\" reads columns of several tables; a calculated column is worked out on each "
            + "row of one table" );
        }
        on = t;
        inputs.put( ref, column );
      }
      if ( on == null ) {
        throw problem( "columns", "\"" + c.getName() + "\" names no column" );
      }
      String id = calculatedId( c.getName() );
      on.columns.put( c.getName(), id );
      on.formulas.put( id, e );
      on.formulaInputs.putAll( inputs );
    }
  }

  /** A file's staged name of each hidden column (other sources read a hidden column by its source name). */
  private final Map<String, String> hiddenColumns = new HashMap<>();

  private static final org.apache.commons.logging.Log LOG = org.apache.commons.logging.LogFactory.getLog( PhysicalSource.class );

  /** Datasets whose left-out ORDER BY has been logged, so a preview per keystroke doesn't log each time. */
  private static final java.util.Set<String> ORDER_BY_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

  /**
   * CWBA-1245: the dataset's SQL as it goes inside ( … ) in reports' and previews' queries: without a trailing
   * semicolon or comment, and, where the database refuses it there, without a trailing ORDER BY that only sorts.
   */
  private static String subquery( DatasetDefinition d, String sql, SqlDataSource dataSource ) {
    String dialect = dataSource == null ? null : dataSource.getDialectType();
    com.crosswalkdata.dataaccess.dataset.SubquerySql.Result r = com.crosswalkdata.dataaccess.dataset.SubquerySql.of( sql, dialect );
    if ( r.isOrderByDropped() && ORDER_BY_LOGGED.size() < 10_000 && ORDER_BY_LOGGED.add( d.getId() + "\n" + sql ) ) {
      LOG.info( "Dataset " + d.getId() + ": its SQL's trailing ORDER BY is left out of reports' queries, because " + dialect
        + " refuses ORDER BY in a derived table; sort in the report instead" );
    }
    return r.getSql();
  }

  private static PhysicalSource read( DatasetDefinition d, String connection, SqlDataSource dataSource ) {
    Source s = d.getSource();
    if ( s == null || s.getType() == null ) {
      throw problem( "source", "is required" );
    }
    switch ( s.getType() ) {
      case FILE:
        return ofFile( d, s.getFile(), connection, dataSource );
      case SQL: {
        Table t = new Table( null, null, subquery( d, s.getSql(), dataSource ) );
        for ( Column c : kept( d ) ) {
          if ( !c.isCalculated() ) {
            t.columns.put( c.getName(), sourceName( c ) );
          }
        }
        return new PhysicalSource( connection, dataSource, List.of( t ), List.of() );
      }
      case TABLES:
      default:
        return ofTables( d, s, connection, dataSource );
    }
  }

  private static PhysicalSource ofFile( DatasetDefinition d, FileSource f, String connection, SqlDataSource dataSource ) {
    if ( org.pentaho.platform.dataaccess.dataset.source.DataServices.isLive( d.getSource() ) ) {
      // A transformation queried live (CWBA-197): one table, its step's data service, its columns by their step names.
      Table t = new Table( null, org.pentaho.platform.dataaccess.dataset.source.DataServices.serviceName( d.getSource() ), null );
      for ( Column c : kept( d ) ) {
        if ( !c.isCalculated() ) {
          t.columns.put( c.getName(), sourceName( c ) );
        }
      }
      return new PhysicalSource( connection, dataSource, List.of( t ), List.of() );
    }
    if ( f == null || f.getStagingTable() == null ) {
      throw problem( "source.file.stagingTable", "is not set: load the file before publishing" );
    }
    if ( f.getStagedColumns().isEmpty() ) {
      throw problem( "source.file.stagedColumns", "are not recorded: the file was loaded before publishing was available; load it again" );
    }
    Map<String, String> staged = new LinkedHashMap<>();
    for ( StagedColumn c : f.getStagedColumns() ) {
      staged.put( c.getSourceName(), c.getName() );
    }
    Table t = table( f.getStagingTable(), null );
    PhysicalSource ps = new PhysicalSource( connection, dataSource, List.of( t ), List.of() );
    for ( Column c : d.getColumns() ) {
      if ( c.isHidden() && !c.isCalculated() && staged.containsKey( sourceName( c ) ) ) {
        ps.hiddenColumns.put( c.getName(), staged.get( sourceName( c ) ) );
      }
    }
    for ( Column c : kept( d ) ) {
      if ( c.isCalculated() ) {
        continue;
      }
      String name = staged.get( sourceName( c ) );
      if ( name == null ) {
        throw problem( "columns", "names \"" + sourceName( c ) + "\", which the loaded file doesn't have; load it again" );
      }
      t.columns.put( c.getName(), name );
    }
    return ps;
  }

  private static PhysicalSource ofTables( DatasetDefinition d, Source s, String connection, SqlDataSource dataSource ) {
    if ( s.getTables().isEmpty() ) {
      throw problem( "source.tables", "must name at least one table" );
    }
    Map<String, Table> byName = new LinkedHashMap<>();
    for ( String qualified : s.getTables() ) {
      Table t = table( s.tableOf( qualified ), null );
      if ( s.getAliases().containsKey( qualified ) ) {
        t.alias = qualified;
      }
      byName.put( qualified, t );
    }
    boolean single = byName.size() == 1;
    List<Column> kept = kept( d );
    for ( int i = 0; i < kept.size(); i++ ) {
      Column c = kept.get( i );
      if ( c.isCalculated() ) {
        continue;
      }
      String tableName = c.getTable() == null && single ? s.getTables().get( 0 ) : c.getTable();
      Table t = tableName == null ? null : byName.get( tableName );
      if ( t == null ) {
        throw problem( "columns[" + i + "].table", c.getTable() == null ? "is required when the source has several tables"
          : "names \"" + c.getTable() + "\", which isn't one of the source's tables" );
      }
      t.columns.put( c.getName(), sourceName( c ) );
    }
    if ( single ) {
      return new PhysicalSource( connection, dataSource, new ArrayList<>( byName.values() ), List.of() );
    }
    return joined( d, byName, connection, dataSource );
  }

  /**
   * Several tables as a star or a snowflake: each relationship read from its many side, they form a tree rooted at
   * the fact table, the one table no relationship looks up. Every other table is reached by exactly one chain of
   * joins: a table reached twice (two paths would give two answers) and a circular join are refused, naming the
   * tables involved.
   */
  private static PhysicalSource joined( DatasetDefinition d, Map<String, Table> byName, String connection, SqlDataSource dataSource ) {
    List<String[]> edges = new ArrayList<>();
    String fact = fact( d.getRelationships(), byName.keySet(), edges );
    byName.get( fact ).fact = true;
    List<Join> joins = new ArrayList<>();
    for ( String[] e : edges ) {
      Table from = byName.get( e[ 0 ] );
      Table to = byName.get( e[ 2 ] );
      key( from, e[ 1 ] );
      key( to, e[ 3 ] );
      Join j = new Join( from, e[ 1 ], to, e[ 3 ], "outer".equals( e[ 4 ] ) );
      to.parent = j;
      joins.add( j );
    }
    // The fact table first: the modeler and Mondrian read it as the cube's table.
    Table factTable = byName.get( fact );
    List<Table> ordered = new ArrayList<>();
    ordered.add( factTable );
    for ( Table t : byName.values() ) {
      if ( t != factTable ) {
        ordered.add( t );
      }
    }
    return new PhysicalSource( connection, dataSource, ordered, joins );
  }

  /**
   * What stops a TABLES source's relationships from joining its tables (a circular join, a table reached a second
   * way, a table not reached, two fact tables), naming the tables; none for one table. Needs no connection.
   */
  public static List<DatasetProblem> joinProblems( DatasetDefinition d ) {
    Source s = d.getSource();
    Set<String> tables = s == null || s.getTables() == null ? Set.of() : new LinkedHashSet<>( s.getTables() );
    if ( s == null || s.getType() != DatasetDefinition.SourceType.TABLES || tables.size() < 2 ) {
      return List.of();
    }
    try {
      fact( d.getRelationships(), tables, new ArrayList<>() );
      return List.of();
    } catch ( DatasetApiException e ) {
      return e.getProblems();
    }
  }

  /** The fact table of the relationships, which must join the tables as one tree; {@code edges} gets each, from its many side. */
  private static String fact( List<Relationship> rels, Set<String> tables, List<String[]> edges ) {
    Map<String, Table> byName = new LinkedHashMap<>();
    tables.forEach( t -> byName.put( t, null ) );
    if ( rels.isEmpty() ) {
      throw problem( "relationships", "must join the tables: the source has " + byName.size() + " tables and no relationships" );
    }
    // Each relationship from its many side: [from, fromColumn, to, toColumn, outer], with its index.
    for ( int i = 0; i < rels.size(); i++ ) {
      Relationship r = rels.get( i );
      String path = "relationships[" + i + "]";
      for ( String t : new String[] { r.getFromTable(), r.getToTable() } ) {
        if ( t == null || !byName.containsKey( t ) ) {
          throw problem( path, "names table \"" + t + "\", which isn't one of the source's tables" );
        }
      }
      if ( r.getFromColumn() == null || r.getFromColumn().isEmpty() || r.getToColumn() == null || r.getToColumn().isEmpty() ) {
        throw problem( path, "needs a column on each side" );
      }
      if ( r.getFromTable().equals( r.getToTable() ) ) {
        throw problem( path, "joins \"" + r.getFromTable() + "\" to itself" );
      }
      // Read from the many side: ONE_TO_MANY is the same join the other way round.
      boolean reversed = r.getCardinality() == Cardinality.ONE_TO_MANY;
      edges.add( reversed ? new String[] { r.getToTable(), r.getToColumn(), r.getFromTable(), r.getFromColumn(), outer( r ) }
        : new String[] { r.getFromTable(), r.getFromColumn(), r.getToTable(), r.getToColumn(), outer( r ) } );
    }
    // The tables each table looks up, in the order the relationships list them.
    Map<String, List<Integer>> out = new LinkedHashMap<>();
    Set<String> lookedUp = new LinkedHashSet<>();
    byName.keySet().forEach( t -> out.put( t, new ArrayList<>() ) );
    for ( int i = 0; i < edges.size(); i++ ) {
      out.get( edges.get( i )[ 0 ] ).add( i );
      lookedUp.add( edges.get( i )[ 2 ] );
    }
    List<String> roots = new ArrayList<>();
    for ( String t : byName.keySet() ) {
      if ( !lookedUp.contains( t ) && !out.get( t ).isEmpty() ) {
        roots.add( t );
      }
    }
    if ( roots.isEmpty() ) {
      List<String> cycle = null;
      for ( String t : byName.keySet() ) {
        cycle = cycle == null ? cycle( t, edges, out ) : cycle;
      }
      throw problem( "relationships[" + cycle.get( 0 ) + "]", "makes a circular join: " + String.join( " \u2192 ", cycle.subList( 1, cycle.size() ) )
        + "; there is no fact table to start from" );
    }
    if ( roots.size() > 1 ) {
      throw problem( "relationships", "start at more than one table (\"" + String.join( "\", \"", roots ) + "\"): one fact table looks up "
        + "every other table, directly or through tables it looks up" );
    }
    String fact = roots.get( 0 );
    // Walk the joins from the fact table: each table must be reached exactly once.
    Map<String, Integer> reachedBy = new LinkedHashMap<>();
    Map<String, String> via = new HashMap<>();
    java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<>( List.of( fact ) );
    while ( !todo.isEmpty() ) {
      String t = todo.poll();
      for ( int i : out.get( t ) ) {
        String to = edges.get( i )[ 2 ];
        if ( to.equals( fact ) || onPath( to, t, via ) ) {
          List<String> loop = new ArrayList<>( chain( t, via ) );
          loop.subList( 0, loop.indexOf( to ) ).clear();
          loop.add( to );
          throw problem( "relationships[" + i + "]", "makes a circular join: " + String.join( " \u2192 ", loop ) );
        }
        if ( reachedBy.containsKey( to ) ) {
          List<String> other = chain( to, via );
          List<String> mine = new ArrayList<>( chain( t, via ) );
          mine.add( to );
          throw problem( "relationships[" + i + "]", "reaches \"" + to + "\" a second way (" + String.join( " \u2192 ", mine ) + ", and "
            + String.join( " \u2192 ", other ) + "): a table is reached by one chain of joins, or queries could total its rows twice" );
        }
        reachedBy.put( to, i );
        via.put( to, t );
        todo.add( to );
      }
    }
    for ( String t : byName.keySet() ) {
      if ( !t.equals( fact ) && !reachedBy.containsKey( t ) ) {
        // Tables joined only among themselves, round in a circle.
        List<String> loop = cycle( t, edges, out );
        if ( loop != null ) {
          throw problem( "relationships[" + loop.get( 0 ) + "]", "makes a circular join: " + String.join( " \u2192 ", loop.subList( 1, loop.size() ) ) );
        }
        throw problem( "relationships", "must join \"" + t + "\" to the fact table \"" + fact + "\", directly or through another table" );
      }
    }
    return fact;
  }

  private static String outer( Relationship r ) {
    return r.getJoinType() == JoinType.LEFT_OUTER ? "outer" : "inner";
  }

  /** The tables from the fact table to {@code t}, by the table each was reached from. */
  private static List<String> chain( String t, Map<String, String> via ) {
    List<String> out = new ArrayList<>();
    for ( String x = t; x != null; x = via.get( x ) ) {
      out.add( 0, x );
    }
    return out;
  }

  private static boolean onPath( String table, String from, Map<String, String> via ) {
    return chain( from, via ).contains( table );
  }

  /**
   * A circular join reachable from {@code start}, by following lookups: [index of a relationship in it, tables…, the first
   * table again], or null when there is none.
   */
  private static List<String> cycle( String start, List<String[]> edges, Map<String, List<Integer>> out ) {
    return cycle( start, edges, out, new ArrayList<>(), new HashSet<>() );
  }

  private static List<String> cycle( String t, List<String[]> edges, Map<String, List<Integer>> out, List<String> path, Set<String> done ) {
    if ( done.contains( t ) ) {
      return null;
    }
    path.add( t );
    for ( int i : out.get( t ) ) {
      String to = edges.get( i )[ 2 ];
      int at = path.indexOf( to );
      if ( at >= 0 ) {
        List<String> loop = new ArrayList<>( path.subList( at, path.size() ) );
        loop.add( to );
        loop.add( 0, String.valueOf( i ) );
        return loop;
      }
      List<String> found = cycle( to, edges, out, path, done );
      if ( found != null ) {
        return found;
      }
    }
    path.remove( path.size() - 1 );
    done.add( t );
    return null;
  }

  /** Whether some table is reached through another one (a snowflake), not only straight from the fact table. */
  public boolean isSnowflake() {
    return joins.stream().anyMatch( j -> !j.from.fact );
  }

  /** A join column the user didn't keep is still needed in the table. */
  private static void key( Table t, String column ) {
    if ( !t.columns.containsValue( column ) ) {
      t.keys.add( column );
    }
  }

  private static Table table( String qualified, String sql ) {
    int dot = qualified.lastIndexOf( '.' );
    return new Table( dot < 0 ? null : qualified.substring( 0, dot ), qualified.substring( dot + 1 ), sql );
  }

  static List<Column> kept( DatasetDefinition d ) {
    List<Column> kept = new ArrayList<>();
    for ( Column c : d.getColumns() ) {
      if ( !c.isHidden() ) {
        kept.add( c );
      }
    }
    if ( kept.isEmpty() ) {
      throw problem( "columns", "must keep at least one column to publish" );
    }
    return kept;
  }

  private static String sourceName( Column c ) {
    return c.getSourceName() == null || c.getSourceName().isEmpty() ? c.getName() : c.getSourceName();
  }

  private static DatasetApiException problem( String path, String message ) {
    return new DatasetApiException( Code.VALIDATION_FAILED, path, "The dataset can't be published: " + path + " " + message,
      List.of( new DatasetProblem( path, message ) ), null );
  }

  public String getConnection() {
    return connection;
  }

  public SqlDataSource getDataSource() {
    return dataSource;
  }

  /** The tables, the fact table first. */
  public List<Table> getTables() {
    return tables;
  }

  /** The joins, each from its many side; none with one table. */
  public List<Join> getJoins() {
    return joins;
  }

  /** The table column of each kept definition column, by the definition column's name. */
  public Map<String, String> getColumns() {
    Map<String, String> all = new LinkedHashMap<>();
    tables.forEach( t -> all.putAll( t.columns ) );
    return all;
  }

  /** The table a kept definition column is read from. */
  public Table tableOf( String column ) {
    for ( Table t : tables ) {
      if ( t.columns.containsKey( column ) ) {
        return t;
      }
    }
    return null;
  }
}
