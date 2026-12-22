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

package org.pentaho.platform.dataaccess.dataset;

import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Aggregation;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Dimension;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Measure;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Model;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Refresh;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Relationship;
import org.pentaho.platform.dataaccess.dataset.model.PhysicalSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RowRule;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;

import java.nio.charset.Charset;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Checks that a definition is complete and consistent before it is saved or published: required
 * fields, unique names, and that the model, relationships and security only refer to columns and
 * tables that exist. Every problem names its field as a JSON path, so the console can show it next
 * to that field. Checks that need a database or a file (does the table exist, does the SQL parse)
 * belong to the source adapters, not here.
 */
public final class DatasetValidator {

  /** Repository-safe ids: letters, digits, dot, dash and underscore; starts with a letter or digit. */
  static final String ID_PATTERN = "[A-Za-z0-9][A-Za-z0-9_.-]{0,99}";
  static final int MAX_NAME = 200;

  private static final Set<ColumnType> NUMERIC = EnumSet.of( ColumnType.INTEGER, ColumnType.DECIMAL );
  private static final Set<Aggregation> ANY_TYPE = EnumSet.of( Aggregation.COUNT, Aggregation.COUNT_DISTINCT );

  /** Every problem found; empty when the definition is valid. */
  public List<DatasetProblem> validate( DatasetDefinition d ) {
    List<DatasetProblem> problems = new ArrayList<>();
    if ( d == null ) {
      problems.add( new DatasetProblem( "", "is missing" ) );
      return problems;
    }
    Run run = new Run( problems );

    if ( blank( d.getId() ) ) {
      run.add( "id", "is required" );
    } else if ( !d.getId().matches( ID_PATTERN ) ) {
      run.add( "id", "may use letters, digits, '.', '-' and '_', start with a letter or digit, and be at most 100 characters" );
    }
    if ( blank( d.getName() ) ) {
      run.add( "name", "is required" );
    } else if ( d.getName().length() > MAX_NAME ) {
      run.add( "name", "must be at most " + MAX_NAME + " characters" );
    }

    Set<String> tables = source( d.getSource(), run );
    Map<String, Column> columns = columns( d, tables, run );
    model( d.getModel(), columns, run );
    excludedColumns( d, tables, columns, run );
    relationships( d, tables, run );
    security( d, columns, run );
    refresh( d.getRefresh(), run );
    connectorOutput( d, run );
    if ( live( d ) && d.getRefresh() != null && d.getRefresh().getMode() == DatasetDefinition.RefreshMode.SCHEDULED ) {
      run.add( "refresh.mode", "can't be SCHEDULED for a live transformation: reports query it each time, nothing is reloaded" );
    }
    return problems;
  }

  /** @return the source's tables (empty for SQL and FILE) */
  private static Set<String> source( Source s, Run run ) {
    if ( s == null ) {
      run.add( "source", "is required" );
      return Collections.emptySet();
    }
    if ( s.getType() == null ) {
      run.add( "source.type", "is required" );
      return Collections.emptySet();
    }
    Set<String> tables = new HashSet<>();
    switch ( s.getType() ) {
      case TABLES:
        requireConnection( s, run );
        if ( s.getTables().isEmpty() ) {
          run.add( "source.tables", "needs at least one table" );
        }
        for ( int i = 0; i < s.getTables().size(); i++ ) {
          String table = s.getTables().get( i );
          if ( blank( table ) ) {
            run.add( "source.tables[" + i + "]", "is empty" );
          } else if ( !tables.add( table ) ) {
            run.add( "source.tables[" + i + "]", "\"" + table + "\" is listed twice" );
          }
        }
        notAllowed( s.getSql() != null, "source.sql", "TABLES", run );
        notAllowed( s.getFile() != null, "source.file", "TABLES", run );
        aliases( s, run );
        break;
      case SQL:
        requireConnection( s, run );
        if ( blank( s.getSql() ) ) {
          run.add( "source.sql", "is required" );
        }
        notAllowed( !s.getTables().isEmpty(), "source.tables", "SQL", run );
        notAllowed( !s.getAliases().isEmpty(), "source.aliases", "SQL", run );
        notAllowed( s.getFile() != null, "source.file", "SQL", run );
        break;
      case FILE:
        file( s.getFile(), run );
        notAllowed( !s.getTables().isEmpty(), "source.tables", "FILE", run );
        notAllowed( !s.getAliases().isEmpty(), "source.aliases", "FILE", run );
        notAllowed( s.getSql() != null, "source.sql", "FILE", run );
        break;
      default:
        break;
    }
    return tables;
  }

  private static void requireConnection( Source s, Run run ) {
    if ( blank( s.getConnection() ) ) {
      run.add( "source.connection", "is required" );
    }
  }

  private static void notAllowed( boolean present, String path, String type, Run run ) {
    if ( present ) {
      run.add( path, "is not used by a " + type + " source; remove it" );
    }
  }

  private static void file( FileSource f, Run run ) {
    if ( f == null ) {
      run.add( "source.file", "is required" );
      return;
    }
    if ( f.getFormat() == null ) {
      run.add( "source.file.format", "is required" );
    }
    if ( blank( f.getPath() ) && f.getRemote() == null ) {
      run.add( "source.file.path", "is required" );
    }
    if ( f.getRemote() != null ) {
      remote( f.getRemote(), run );
    }
    if ( f.getFormat() == DatasetDefinition.FileFormat.JSON && f.getJsonPath() != null ) {
      try {
        org.pentaho.platform.dataaccess.dataset.source.JsonRows.check( f.getJsonPath() );
      } catch ( IllegalArgumentException e ) {
        run.add( "source.file.jsonPath", e.getMessage() );
      }
    }
    if ( f.getEncoding() != null ) {
      try {
        if ( !Charset.isSupported( f.getEncoding() ) ) {
          run.add( "source.file.encoding", "\"" + f.getEncoding() + "\" is not an encoding this server supports" );
        }
      } catch ( IllegalArgumentException e ) {
        run.add( "source.file.encoding", "\"" + f.getEncoding() + "\" is not a valid encoding name" );
      }
    }
    if ( f.getDelimiter() != null && f.getDelimiter().length() != 1 ) {
      run.add( "source.file.delimiter", "must be a single character" );
    }
    if ( f.getEnclosure() != null && f.getEnclosure().length() > 1 ) {
      run.add( "source.file.enclosure", "must be a single character or empty" );
    }
  }

  /** Where the rows are written (CWBA-628): a file dataset's, to a connection's table, APPEND or REPLACE. */
  private static void connectorOutput( DatasetDefinition d, Run run ) {
    DatasetDefinition.ConnectorOutput o = d.getConnectorOutput();
    if ( o == null ) {
      return;
    }
    if ( d.getSource() == null || d.getSource().getType() != SourceType.FILE ) {
      run.add( "connectorOutput", "is for datasets loaded into staging (file sources)" );
    }
    if ( blank( o.getNativeConnection() ) ) {
      run.add( "connectorOutput.nativeConnection", "is required" );
    }
    if ( o.getNativeTable() == null || blank( o.getNativeTable().getName() ) ) {
      run.add( "connectorOutput.nativeTable.name", "is required: the table the rows are written to" );
    } else {
      if ( o.getNativeTable().getNamespace().stream().anyMatch( DatasetValidator::blank ) ) {
        run.add( "connectorOutput.nativeTable.namespace", "may not have an empty part" );
      }
      if ( !o.getNativeTable().getColumns().isEmpty() ) {
        run.add( "connectorOutput.nativeTable.columns", "aren't chosen here: the dataset's columns are written" );
      }
    }
    if ( o.getMode() == null ) {
      run.add( "connectorOutput.mode", "is required: APPEND, REPLACE or UPSERT" );
    }
    List<String> keys = o.getKeys();
    if ( o.getMode() == DatasetDefinition.ConnectorOutput.Mode.UPSERT ) {
      if ( keys.isEmpty() ) {
        run.add( "connectorOutput.keys", "are required for UPSERT: the columns a row is matched on" );
      }
      java.util.Set<String> written = new java.util.HashSet<>();
      for ( DatasetDefinition.Column c : d.getColumns() ) {
        if ( ( c.getExpression() == null || c.getExpression().isBlank() ) && c.getSourceName() != null ) {
          written.add( c.getName() );
        }
      }
      java.util.Set<String> seen = new java.util.HashSet<>();
      for ( int i = 0; i < keys.size(); i++ ) {
        String k = keys.get( i );
        if ( blank( k ) ) {
          run.add( "connectorOutput.keys[" + i + "]", "is blank" );
        } else if ( !seen.add( k ) ) {
          run.add( "connectorOutput.keys[" + i + "]", "names " + k + " twice" );
        } else if ( !written.contains( k ) ) {
          run.add( "connectorOutput.keys[" + i + "]", "must be a loaded column of the dataset: " + k + " isn't" );
        }
      }
    } else if ( !keys.isEmpty() ) {
      run.add( "connectorOutput.keys", "are only for UPSERT" );
    }
  }

  /** A remote file (CWBA-77): a VFS connection and folder, or an API connection and a path under it; never both. */
  private static void remote( DatasetDefinition.RemoteSource r, Run run ) {
    boolean vfs = !blank( r.getConnection() );
    boolean api = !blank( r.getApiConnection() );
    boolean ktr = !blank( r.getTransformation() );
    boolean connector = r.readsConnector();
    if ( ( vfs ? 1 : 0 ) + ( api ? 1 : 0 ) + ( ktr ? 1 : 0 ) + ( connector ? 1 : 0 ) != 1 ) {
      run.add( "source.file.remote", "needs one of a file connection, an API connection, a transformation or a connector connection" );
      return;
    }
    if ( connector ) {
      DatasetDefinition.NativeTable t = r.getNativeTable();
      if ( t == null || blank( t.getName() ) ) {
        run.add( "source.file.remote.nativeTable.name", "is required: the table the connection reads" );
      } else {
        if ( t.getNamespace().stream().anyMatch( DatasetValidator::blank ) ) {
          run.add( "source.file.remote.nativeTable.namespace", "may not have an empty part" );
        }
        if ( t.getColumns().stream().anyMatch( DatasetValidator::blank ) || new java.util.HashSet<>( t.getColumns() ).size() != t.getColumns().size() ) {
          run.add( "source.file.remote.nativeTable.columns", "must name each column once" );
        }
      }
      if ( r.getFolder() != null || r.getPattern() != null || r.getUrl() != null || r.isOnlyNew() || !blank( r.getDataServiceConnection() ) ) {
        run.add( "source.file.remote", "mixes a connector connection with a folder, a path or a data service" );
      }
      return;
    }
    if ( r.getNativeTable() != null ) {
      run.add( "source.file.remote.nativeTable", "only goes with a connector connection" );
    }
    if ( ktr ) {
      if ( !r.getTransformation().trim().startsWith( "/" ) || !r.getTransformation().trim().toLowerCase( java.util.Locale.ROOT ).endsWith( ".ktr" ) ) {
        run.add( "source.file.remote.transformation", "must be a transformation's path in the repository, such as /public/etl/orders.ktr" );
      }
      if ( blank( r.getStep() ) ) {
        run.add( "source.file.remote.step", "is required: the step whose rows the dataset reads" );
      }
      if ( r.getFolder() != null || r.getPattern() != null || r.getUrl() != null ) {
        run.add( "source.file.remote", "mixes a transformation with a folder or a path" );
      }
      if ( !blank( r.getDataServiceConnection() ) && !r.getParameters().isEmpty() ) {
        run.add( "source.file.remote.parameters", "apply only when the transformation is staged: a live data service runs it with "
          + "its parameters' defaults" );
      }
      return;
    }
    if ( !blank( r.getDataServiceConnection() ) ) {
      run.add( "source.file.remote.dataServiceConnection", "only goes with a transformation" );
    }
    // An empty or missing folder is the connection's root (CWBA-515); only spaces are a mistake, not the root.
    if ( vfs && r.getFolder() != null && !r.getFolder().isEmpty() && r.getFolder().isBlank() ) {
      run.add( "source.file.remote.folder", "is only spaces: leave it empty for the connection's root" );
    } else if ( vfs && org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.climbs( r.getFolder() ) ) {
      run.add( "source.file.remote.folder", "may not contain .." );
    }
    if ( vfs && r.getPattern() != null ) {
      try {
        org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.glob( r.getPattern() );
      } catch ( IllegalArgumentException e ) {
        run.add( "source.file.remote.pattern", e.getMessage() );
      }
    }
    if ( vfs && r.getPattern() != null && ( r.getPattern().contains( "/" ) || r.getPattern().contains( "\\" ) ) ) {
      run.add( "source.file.remote.pattern", "matches file names, without folders" );
    }
    if ( api && ( blank( r.getUrl() ) || r.getUrl().contains( "://" ) || r.getUrl().startsWith( "//" ) ) ) {
      run.add( "source.file.remote.url", "must be a path under the API connection's address, such as /v1/orders" );
    }
    if ( vfs && r.getUrl() != null || api && ( r.getFolder() != null || r.getPattern() != null ) ) {
      run.add( "source.file.remote", "mixes a file connection's folder with an API connection's path" );
    }
  }

  /** @return columns by name (first occurrence wins) */
  private static Map<String, Column> columns( DatasetDefinition d, Set<String> tables, Run run ) {
    Map<String, Column> byName = new HashMap<>();
    Set<String> seen = new HashSet<>();
    if ( d.getColumns().isEmpty() ) {
      run.add( "columns", "needs at least one column" );
    }
    boolean several = tables.size() > 1;
    for ( int i = 0; i < d.getColumns().size(); i++ ) {
      Column c = d.getColumns().get( i );
      String at = "columns[" + i + "]";
      if ( c == null ) {
        run.add( at, "is empty" );
        continue;
      }
      if ( blank( c.getName() ) ) {
        run.add( at + ".name", "is required" );
      } else if ( !seen.add( c.getName().toLowerCase( Locale.ROOT ) ) ) {
        run.add( at + ".name", "\"" + c.getName() + "\" is used by another column" );
      } else {
        byName.put( c.getName(), c );
      }
      if ( c.getType() == null ) {
        run.add( at + ".type", "is required" );
      }
      if ( c.getTable() != null && !tables.contains( c.getTable() ) ) {
        run.add( at + ".table", "\"" + c.getTable() + "\" is not one of the source's tables" );
      } else if ( several && c.getTable() == null && !c.isCalculated() ) {
        run.add( at + ".table", "is required when the source has more than one table" );
      }
    }
    for ( int i = 0; i < d.getColumns().size(); i++ ) {
      Column c = d.getColumns().get( i );
      if ( c != null && c.isCalculated() ) {
        calculatedColumn( c, "columns[" + i + "]", byName, several, run );
      }
    }
    return byName;
  }

  /**
   * A calculated column (CWBA-74) reads columns of the source, all of one table (where it is worked out, row by row);
   * an expression that can't be read is flagged with where.
   */
  private static void calculatedColumn( Column c, String at, Map<String, Column> columns, boolean several, Run run ) {
    if ( !blank( c.getSourceName() ) ) {
      run.add( at + ".sourceName", "is not used by a calculated column; remove it" );
    }
    org.pentaho.platform.dataaccess.dataset.expression.Expression e;
    try {
      e = org.pentaho.platform.dataaccess.dataset.expression.Expression.parse( c.getExpression() );
      e.checkReferences( n -> columns.containsKey( n ) && !columns.get( n ).isCalculated() && !n.equals( c.getName() ),
        n -> n.equals( c.getName() ) ? "is this column itself"
          : columns.containsKey( n ) ? "is a calculated column; a calculation reads the source's columns"
          : "is not a column of this dataset" );
    } catch ( org.pentaho.platform.dataaccess.dataset.expression.Expression.Problem p ) {
      run.add( at + ".expression", p.describe() );
      return;
    }
    Set<String> read = new java.util.LinkedHashSet<>();
    for ( String n : e.references() ) {
      String t = columns.get( n ).getTable();
      read.add( t == null ? "" : t );
    }
    if ( read.size() > 1 ) {
      run.add( at + ".expression", "reads columns of several tables (" + String.join( ", ", read )
        + "); a calculated column is worked out on each row of one table" );
    } else if ( read.isEmpty() ) {
      run.add( at + ".expression", "names no column; a calculated column is worked out from the source's columns" );
    } else if ( c.getTable() != null && several && !c.getTable().equals( read.iterator().next() ) ) {
      run.add( at + ".table", "is \"" + c.getTable() + "\" but the expression reads \"" + read.iterator().next() + "\"" );
    }
  }

  private static void model( Model m, Map<String, Column> columns, Run run ) {
    if ( m == null ) {
      return;
    }
    // Dimension names are unique among dimensions and measure names among measures, as in Mondrian ([Measures] is a
    // dimension of its own): the Data Source Wizard named a column's dimension and measure alike (CWBA-64).
    Set<String> names = new HashSet<>();
    Set<String> measureNames = new HashSet<>();
    for ( int i = 0; i < m.getDimensions().size(); i++ ) {
      Dimension dim = m.getDimensions().get( i );
      String at = "model.dimensions[" + i + "]";
      if ( dim == null ) {
        run.add( at, "is empty" );
        continue;
      }
      uniqueName( dim.getName(), at, names, "dimension", run );
      if ( dim.getLevels().isEmpty() ) {
        run.add( at + ".levels", "needs at least one level" );
      }
      for ( int j = 0; j < dim.getLevels().size(); j++ ) {
        knownColumn( dim.getLevels().get( j ), at + ".levels[" + j + "]", columns, run );
      }
    }
    for ( int i = 0; i < m.getMeasures().size(); i++ ) {
      Measure measure = m.getMeasures().get( i );
      String at = "model.measures[" + i + "]";
      if ( measure == null ) {
        run.add( at, "is empty" );
        continue;
      }
      uniqueName( measure.getName(), at, measureNames, "measure", run );
      if ( measure.isCalculated() ) {
        calculatedMeasure( measure, at, m, run );
        continue;
      }
      Column column = knownColumn( measure.getColumn(), at + ".column", columns, run );
      if ( measure.getAggregation() == null ) {
        run.add( at + ".aggregation", "is required" );
      } else if ( column != null && column.getType() != null && !ANY_TYPE.contains( measure.getAggregation() )
        && !NUMERIC.contains( column.getType() ) ) {
        run.add( at + ".aggregation", measure.getAggregation() + " needs a number column; \"" + column.getName()
          + "\" is " + column.getType() + " (use COUNT or COUNT_DISTINCT)" );
      }
    }
  }

  /**
   * A calculated measure (CWBA-74) is worked out from the totals of the model's other measures, such as [Profit] /
   * [Sales]; it has no column or aggregation of its own.
   */
  private static void calculatedMeasure( Measure measure, String at, Model m, Run run ) {
    if ( !blank( measure.getColumn() ) ) {
      run.add( at + ".column", "is not used by a calculated measure; remove it" );
    }
    if ( measure.getAggregation() != null ) {
      run.add( at + ".aggregation", "is not used by a calculated measure: it is worked out from the other measures' totals" );
    }
    Map<String, Measure> byName = new HashMap<>();
    m.getMeasures().stream().filter( x -> x != null && x.getName() != null ).forEach( x -> byName.putIfAbsent( x.getName(), x ) );
    try {
      org.pentaho.platform.dataaccess.dataset.expression.Expression e =
        org.pentaho.platform.dataaccess.dataset.expression.Expression.parse( measure.getExpression() );
      e.checkReferences( n -> byName.containsKey( n ) && !byName.get( n ).isCalculated(),
        n -> n.equals( measure.getName() ) ? "is this measure itself"
          : byName.containsKey( n ) ? "is a calculated measure; a calculation reads the other measures"
          : "is not a measure of the model" );
      if ( e.references().isEmpty() ) {
        run.add( at + ".expression", "names no measure; a calculated measure is worked out from the other measures" );
      }
    } catch ( org.pentaho.platform.dataaccess.dataset.expression.Expression.Problem p ) {
      run.add( at + ".expression", p.describe() );
    }
  }

  private static void uniqueName( String name, String at, Set<String> names, String what, Run run ) {
    if ( blank( name ) ) {
      run.add( at + ".name", "is required" );
    } else if ( !names.add( name.toLowerCase( Locale.ROOT ) ) ) {
      run.add( at + ".name", "\"" + name + "\" is used by another " + what );
    }
  }

  private static Column knownColumn( String name, String at, Map<String, Column> columns, Run run ) {
    if ( blank( name ) ) {
      run.add( at, "is required" );
      return null;
    }
    Column column = columns.get( name );
    if ( column == null ) {
      run.add( at, "\"" + name + "\" is not a column of this dataset" );
    }
    return column;
  }

  private static void relationships( DatasetDefinition d, Set<String> tables, Run run ) {
    List<Relationship> rels = d.getRelationships();
    Source s = d.getSource();
    int before = run.problems.size();
    try {
      if ( rels.isEmpty() ) {
        return;
      }
      if ( s == null || s.getType() != SourceType.TABLES ) {
        run.add( "relationships", "are only used by a TABLES source" );
        return;
      }
      eachRelationship( rels, tables, run );
    } finally {
      // As a whole: one tree from the fact table (a star or a snowflake), with no circular join (CWBA-73).
      if ( run.problems.size() == before ) {
        PhysicalSource.joinProblems( d ).forEach( p -> run.add( p.getPath(), p.getMessage() ) );
      }
    }
  }

  private static void eachRelationship( List<Relationship> rels, Set<String> tables, Run run ) {
    for ( int i = 0; i < rels.size(); i++ ) {
      Relationship r = rels.get( i );
      String at = "relationships[" + i + "]";
      if ( r == null ) {
        run.add( at, "is empty" );
        continue;
      }
      knownTable( r.getFromTable(), at + ".fromTable", tables, run );
      knownTable( r.getToTable(), at + ".toTable", tables, run );
      if ( blank( r.getFromColumn() ) ) {
        run.add( at + ".fromColumn", "is required" );
      }
      if ( blank( r.getToColumn() ) ) {
        run.add( at + ".toColumn", "is required" );
      }
      if ( r.getFromTable() != null && r.getFromTable().equals( r.getToTable() ) ) {
        run.add( at + ".toTable", "must be a different table from fromTable" );
      }
      if ( r.getJoinType() == null ) {
        run.add( at + ".joinType", "is required" );
      }
    }
  }

  /**
   * A table used under other names (CWBA-187): each alias a plain name listed in the tables, for a real table that isn't
   * itself an alias.
   */
  private static void aliases( Source s, Run run ) {
    for ( Map.Entry<String, String> a : s.getAliases().entrySet() ) {
      String at = "source.aliases." + a.getKey();
      if ( a.getKey() == null || !a.getKey().matches( "[A-Za-z_][A-Za-z0-9_]*" ) ) {
        run.add( at, "must be a plain name: letters, digits and underscores, not starting with a digit" );
      } else if ( SQL_RESERVED.contains( a.getKey().toUpperCase( Locale.ROOT ) ) ) {
        // Mondrian and the metadata SQL put the alias in the queries they write; not every dialect quotes it.
        run.add( at, "is a word SQL reserves; choose another name, such as " + a.getKey().toUpperCase( Locale.ROOT ) + "_1" );
      } else if ( !s.getTables().contains( a.getKey() ) ) {
        run.add( at, "isn't listed in source.tables" );
      } else {
        String clash = tableNamed( s, a.getKey() );
        if ( clash != null ) {
          run.add( at, "is also the name of the table \"" + clash + "\"; choose a name no table has" );
        }
      }
      if ( blank( a.getValue() ) ) {
        run.add( at, "needs the table it names" );
      } else if ( s.getAliases().containsKey( a.getValue() ) ) {
        run.add( at, "names \"" + a.getValue() + "\", which is another alias, not a table" );
      }
    }
  }

  /** A table the source reads (listed, or named by an alias) whose name, or name without its schema, is {@code alias}. */
  private static String tableNamed( Source s, String alias ) {
    List<String> real = new ArrayList<>();
    s.getTables().stream().filter( t -> !s.getAliases().containsKey( t ) ).forEach( real::add );
    real.addAll( s.getAliases().values() );
    for ( String t : real ) {
      if ( t == null ) {
        continue;
      }
      String bare = t.substring( t.lastIndexOf( '.' ) + 1 );
      if ( t.equalsIgnoreCase( alias ) || bare.equalsIgnoreCase( alias ) ) {
        return t;
      }
    }
    return null;
  }

  /** Words SQL reserves (SQL:2016 and the common dialects): unsafe as a table alias where it isn't quoted. */
  static final Set<String> SQL_RESERVED = Set.of( "ALL", "ALTER", "AND", "ANY", "ARRAY", "AS", "ASC", "BETWEEN", "BIGINT",
    "BINARY", "BOOLEAN", "BOTH", "BY", "CALL", "CASE", "CAST", "CHAR", "CHARACTER", "CHECK", "COLUMN", "CONSTRAINT",
    "CREATE", "CROSS", "CUBE", "CURRENT", "CURRENT_DATE", "CURRENT_TIME", "CURRENT_TIMESTAMP", "CURRENT_USER", "DATE",
    "DAY", "DEC", "DECIMAL", "DEFAULT", "DELETE", "DESC", "DISTINCT", "DOUBLE", "DROP", "ELSE", "END", "EXCEPT",
    "EXISTS", "FALSE", "FETCH", "FILTER", "FLOAT", "FOR", "FOREIGN", "FROM", "FULL", "FUNCTION", "GRANT", "GROUP",
    "GROUPING", "HAVING", "HOUR", "IF", "IN", "INNER", "INSERT", "INT", "INTEGER", "INTERSECT", "INTERVAL", "INTO", "IS",
    "JOIN", "KEY", "LEADING", "LEFT", "LIKE", "LIMIT", "LOCAL", "MERGE", "MINUS", "MINUTE", "MONTH", "NATURAL", "NOT",
    "NULL", "NUMERIC", "OF", "OFFSET", "ON", "OR", "ORDER", "OUTER", "OVER", "PARTITION", "PRIMARY", "RANGE", "REFERENCES",
    "RIGHT", "ROLLUP", "ROW", "ROWNUM", "ROWS", "SECOND", "SELECT", "SET", "SMALLINT", "SOME", "TABLE", "THEN", "TIME",
    "TIMESTAMP", "TO", "TOP", "TRAILING", "TRUE", "UNION", "UNIQUE", "UNKNOWN", "UPDATE", "USER", "USING", "VALUE",
    "VALUES", "VARCHAR", "WHEN", "WHERE", "WINDOW", "WITH", "YEAR" );

  private static void knownTable( String table, String at, Set<String> tables, Run run ) {
    if ( blank( table ) ) {
      run.add( at, "is required" );
    } else if ( !tables.contains( table ) ) {
      run.add( at, "\"" + table + "\" is not one of the source's tables" );
    }
  }

  private static void security( DatasetDefinition d, Map<String, Column> columns, Run run ) {
    if ( d.getSecurity() == null ) {
      return;
    }
    List<RowRule> rules = d.getSecurity().getRules();
    for ( int i = 0; i < rules.size(); i++ ) {
      RowRule rule = rules.get( i );
      String at = "security.rules[" + i + "]";
      if ( rule == null ) {
        run.add( at, "is empty" );
        continue;
      }
      boolean role = !blank( rule.getRole() );
      boolean user = !blank( rule.getUser() );
      boolean attribute = !blank( rule.getAttribute() );
      if ( role && user ) {
        run.add( at, "needs either a role or a user, not both" );
      } else if ( !role && !user && !attribute ) {
        run.add( at, "needs a role or a user (a rule by user attribute may apply to everyone)" );
      }
      if ( rule.isAllRows() ) {
        // Everything, for those it names: nothing else to say.
        if ( !blank( rule.getColumn() ) || !rule.getValues().isEmpty() || attribute ) {
          run.add( at, "grants all rows, so it takes no column, values or attribute" );
        }
        if ( !role && !user ) {
          run.add( at, "needs a role or a user: all rows for everyone is no security" );
        }
        continue;
      }
      Column c = knownColumn( rule.getColumn(), at + ".column", columns, run );
      if ( c != null && c.isCalculated() ) {
        run.add( at + ".column", "\"" + c.getName() + "\" is calculated; a rule reads a column of the source" );
      }
      if ( attribute && !rule.getValues().isEmpty() ) {
        run.add( at, "matches either values or a user attribute, not both" );
      } else if ( !attribute && rule.getValues().isEmpty() ) {
        run.add( at + ".values", "needs at least one value (or a user attribute)" );
      } else if ( attribute && !rule.getAttribute().matches( "[A-Za-z_][A-Za-z0-9_.-]*" ) ) {
        run.add( at + ".attribute", "must be a plain name: letters, digits, '_', '.' and '-'" );
      }
      if ( c != null && c.getType() != null && !attribute ) {
        for ( int j = 0; j < rule.getValues().size(); j++ ) {
          String problem = org.pentaho.platform.dataaccess.dataset.model.RowSecurity.valueProblem( rule.getValues().get( j ), c.getType() );
          if ( problem != null ) {
            run.add( at + ".values[" + j + "]", problem );
          }
        }
      }
    }
  }

  /** A FILE source fed live by a transformation through a data service (CWBA-197). */
  static boolean live( DatasetDefinition d ) {
    Source s = d.getSource();
    return s != null && s.getType() == SourceType.FILE && s.getFile() != null && s.getFile().getRemote() != null
      && s.getFile().getRemote().isLive();
  }

  private static void refresh( Refresh r, Run run ) {
    if ( r == null ) {
      return;
    }
    if ( r.getMode() == null ) {
      run.add( "refresh.mode", "is required" );
    } else if ( r.getMode() == DatasetDefinition.RefreshMode.SCHEDULED && blank( r.getCron() ) ) {
      run.add( "refresh.cron", "is required for a scheduled refresh" );
    }
    if ( r.getTimeZone() != null ) {
      try {
        ZoneId.of( r.getTimeZone() );
      } catch ( DateTimeException e ) {
        run.add( "refresh.timeZone", "\"" + r.getTimeZone() + "\" is not a known time zone" );
      }
    }
  }

  /** Each left-out column names a source column (of one of the source's tables) that isn't also kept. */
  private static void excludedColumns( DatasetDefinition d, Set<String> tables, Map<String, Column> columns, Run run ) {
    if ( d.getExcludedColumns() == null ) {
      return;
    }
    Set<String> kept = new HashSet<>();
    for ( Column c : columns.values() ) {
      if ( !c.isCalculated() ) {
        kept.add( ( c.getTable() == null ? "" : c.getTable() ) + '\u0000' + ( blank( c.getSourceName() ) ? c.getName() : c.getSourceName() ) );
      }
    }
    for ( int i = 0; i < d.getExcludedColumns().size(); i++ ) {
      DatasetDefinition.ColumnRef ref = d.getExcludedColumns().get( i );
      String at = "excludedColumns[" + i + "]";
      if ( ref == null || blank( ref.getSourceName() ) ) {
        run.add( at + ".sourceName", "is required" );
        continue;
      }
      if ( ref.getTable() != null && !tables.contains( ref.getTable() ) ) {
        run.add( at + ".table", "\"" + ref.getTable() + "\" is not one of the source's tables" );
      }
      if ( kept.contains( ( ref.getTable() == null ? "" : ref.getTable() ) + '\u0000' + ref.getSourceName() ) ) {
        run.add( at, "\"" + ref.getSourceName() + "\" is kept as a column, so it can't also be left out" );
      }
    }
  }

  private static boolean blank( String s ) {
    return s == null || s.trim().isEmpty();
  }

  /** Collects problems in order. */
  private static final class Run {
    private final List<DatasetProblem> problems;

    Run( List<DatasetProblem> problems ) {
      this.problems = problems;
    }

    void add( String path, String message ) {
      problems.add( new DatasetProblem( path, message ) );
    }
  }
}
