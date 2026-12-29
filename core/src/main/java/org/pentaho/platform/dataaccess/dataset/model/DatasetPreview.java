/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.metadata.model.Category;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.LogicalTable;
import org.pentaho.metadata.model.concept.types.AggregationType;
import org.pentaho.metadata.query.impl.sql.MappedQuery;
import org.pentaho.metadata.query.impl.sql.SqlGenerator;
import org.pentaho.metadata.query.model.Order;
import org.pentaho.metadata.query.model.Query;
import org.pentaho.metadata.query.model.Selection;
import org.pentaho.metadata.model.SqlDataSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Measure;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider;
import org.pentaho.platform.dataaccess.dataset.source.DriverUnavailableException;
import org.pentaho.platform.dataaccess.dataset.source.JdbcValues;
import org.pentaho.platform.dataaccess.dataset.source.Sample;
import org.pentaho.platform.dataaccess.dataset.source.SourceColumn;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * A preview of what reports will see (CWBA-67): a small query on the dataset's generated reporting model, through
 * Pentaho Metadata's SQL generator as Interactive Reports and Report Designer query it. Fields are grouped by and
 * measures totalled with the model's aggregation; with no measures, the fields' rows. The row cap and the query timeout
 * are applied here, on the server.
 */
public final class DatasetPreview {

  private static final org.apache.commons.logging.Log LOG = org.apache.commons.logging.LogFactory.getLog( DatasetPreview.class );

  public static final int DEFAULT_ROWS = 100;
  public static final int MAX_ROWS = 1000;
  /** The most fields, and the most measures, one preview may ask for. */
  public static final int MAX_SELECTIONS = 20;
  /** How long the database may take, in seconds. */
  public static final int TIMEOUT_SECONDS = 15;
  /** Fields shown when none are asked for and the model has no measures. */
  static final int DEFAULT_FIELDS = 8;

  /** What to preview: definition columns to group by, model measures to total, and how many rows. */
  public static final class Request {
    private List<String> fields;
    private List<String> measures;
    private Integer limit;
    /** Administrators: the rows a member of this role would see (CWBA-75). */
    private String asRole;

    public String getAsRole() {
      return asRole;
    }

    public void setAsRole( String asRole ) {
      this.asRole = asRole;
    }

    public List<String> getFields() {
      return fields;
    }

    public void setFields( List<String> fields ) {
      this.fields = fields;
    }

    public List<String> getMeasures() {
      return measures;
    }

    public void setMeasures( List<String> measures ) {
      this.measures = measures;
    }

    public Integer getLimit() {
      return limit;
    }

    public void setLimit( Integer limit ) {
      this.limit = limit;
    }
  }

  /** A column of the preview: a definition column (FIELD) or a model measure (MEASURE). */
  @JsonPropertyOrder( { "name", "label", "role", "type", "aggregation", "format" } )
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class PreviewColumn {
    public enum Role { FIELD, MEASURE }

    private final String name;
    private final String label;
    private final Role role;
    private final ColumnType type;
    private final DatasetDefinition.Aggregation aggregation;
    private final String format;

    PreviewColumn( String name, String label, Role role, ColumnType type, DatasetDefinition.Aggregation aggregation, String format ) {
      this.name = name;
      this.label = label;
      this.role = role;
      this.type = type;
      this.aggregation = aggregation;
      this.format = format;
    }

    public String getName() {
      return name;
    }

    public String getLabel() {
      return label;
    }

    public Role getRole() {
      return role;
    }

    public ColumnType getType() {
      return type;
    }

    public DatasetDefinition.Aggregation getAggregation() {
      return aggregation;
    }

    public String getFormat() {
      return format;
    }
  }

  @JsonPropertyOrder( { "columns", "rows", "truncated", "millis" } )
  public static final class Result {
    private final List<PreviewColumn> columns;
    private final List<List<Object>> rows;
    private final boolean truncated;
    private final long millis;

    Result( List<PreviewColumn> columns, List<List<Object>> rows, boolean truncated, long millis ) {
      this.columns = List.copyOf( columns );
      this.rows = rows;
      this.truncated = truncated;
      this.millis = millis;
    }

    public List<PreviewColumn> getColumns() {
      return columns;
    }

    public List<List<Object>> getRows() {
      return rows;
    }

    /** True when there were more rows than the limit. */
    public boolean isTruncated() {
      return truncated;
    }

    /** How long the preview took on the server, generating the model included. */
    public long getMillis() {
      return millis;
    }
  }

  private DatasetPreview() {
  }

  /**
   * Runs the preview.
   *
   * @param started when the request started (System.nanoTime), for {@link Result#getMillis()}
   * @throws DatasetApiException INVALID_REQUEST for an unknown field or measure or a limit out of range; SOURCE_FAILED
   *                             when the database fails or takes longer than {@link #TIMEOUT_SECONDS}
   */
  public static Result run( DatasetDefinition d, PhysicalSource source, DatasetModelGenerator.Generated generated,
                            ConnectionProvider connections, Request request, long started ) {
    return run( d, source, generated, connections, request, started, null );
  }

  /** The preview query each caller is running, so that a newer preview stops it (the editor previews as you type). */
  private static final Map<String, Running> RUNNING = new java.util.concurrent.ConcurrentHashMap<>();

  private static final class Running {
    final Statement statement;
    volatile boolean superseded;

    Running( Statement statement ) {
      this.statement = statement;
    }
  }

  /**
   * As {@link #run(DatasetDefinition, PhysicalSource, DatasetModelGenerator.Generated, ConnectionProvider, Request, long)};
   * with {@code caller}, a newer preview of the same caller stops this one's query (one preview query per caller).
   */
  public static Result run( DatasetDefinition d, PhysicalSource source, DatasetModelGenerator.Generated generated,
                            ConnectionProvider connections, Request request, long started, String caller ) {
    return run( d, source, generated, connections, request, started, caller, null, List.of(), null );
  }

  /**
   * As above, showing the rows the dataset's row rules grant {@code user} with {@code roles} and session
   * {@code attributes} (CWBA-75), as reports would.
   */
  public static Result run( DatasetDefinition d, PhysicalSource source, DatasetModelGenerator.Generated generated,
                            ConnectionProvider connections, Request request, long started, String caller,
                            String user, List<String> roles, java.util.function.Function<String, Object> attributes ) {
    Request r = request == null ? new Request() : request;
    int limit = r.getLimit() == null ? DEFAULT_ROWS : r.getLimit();
    if ( limit < 1 || limit > MAX_ROWS ) {
      throw invalid( "limit", "limit must be between 1 and " + MAX_ROWS );
    }
    List<PreviewColumn> columns = new ArrayList<>();
    Query q = query( d, source, generated, r, limit, columns );
    String sql;
    try {
      DatabaseMeta meta = databaseMeta( source.getConnection(), source.getDataSource() );
      // The dataset's row rules (CWBA-75) for this person, as the platform's metadata repository adds them to reports.
      org.pentaho.metadata.repository.InMemoryMetadataDomainRepository rules = new org.pentaho.metadata.repository.InMemoryMetadataDomainRepository() {
        @Override
        public String generateRowLevelSecurityConstraint( LogicalModel model ) {
          return RowSecurity.constraint( model, user, roles, attributes );
        }
      };
      MappedQuery mapped = new SqlGenerator().generateSql( q, DatasetModelGenerator.LOCALE, rules, meta );
      sql = mapped.getQuery();
    } catch ( Exception e ) {
      LOG.warn( "The preview query of dataset " + d.getId() + " could not be written", e );
      throw new DatasetApiException( Code.INTERNAL, "", "The preview query could not be written: " + e.getMessage(), null, e );
    }
    Running mine = null;
    try ( Connection c = connections.open( source.getConnection() ); PreparedStatement st = c.prepareStatement( sql ) ) {
      st.setQueryTimeout( TIMEOUT_SECONDS );
      st.setMaxRows( limit + 1 );
      if ( caller != null ) {
        mine = new Running( st );
        Running before = RUNNING.put( caller, mine );
        if ( before != null ) {
          before.superseded = true;
          try {
            before.statement.cancel();
          } catch ( SQLException | RuntimeException e ) {
            LOG.debug( "Could not stop an earlier preview", e );
          }
        }
      }
      // The columns are read before the rows (CWBA-1256), so no metadata lookup runs while the cursor is open.
      Sample s = JdbcValues.sample( st, null, limit );
      List<SourceColumn> read = s.getColumns();
      List<PreviewColumn> typed = new ArrayList<>();
      for ( int i = 0; i < columns.size(); i++ ) {
        PreviewColumn pc = columns.get( i );
        ColumnType type = pc.type != null ? pc.type : i < read.size() ? read.get( i ).getType() : ColumnType.STRING;
        typed.add( new PreviewColumn( pc.name, pc.label, pc.role, type, pc.aggregation, pc.format ) );
      }
      return new Result( typed, s.getRows(), s.isTruncated(), ( System.nanoTime() - started ) / 1_000_000 );
    } catch ( SQLException e ) {
      if ( mine != null && mine.superseded ) {
        throw new DatasetApiException( Code.SOURCE_FAILED, "", "A newer preview replaced this one", null, e );
      }
      if ( e instanceof DriverUnavailableException ) {
        throw new DatasetApiException( Code.SOURCE_FAILED, "source.connection", e.getMessage(), null, e ); // CWBA-1054
      }
      if ( e instanceof SQLTimeoutException ) {
        throw new DatasetApiException( Code.SOURCE_FAILED, "", "The preview took longer than " + TIMEOUT_SECONDS
          + " seconds; ask for fewer fields, or add a filter to the source", null, e );
      }
      throw new DatasetApiException( Code.SOURCE_FAILED, "", "The preview query failed: " + e.getMessage(), null, e );
    } catch ( NoSuchElementException e ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.connection", "No connection named \""
        + source.getConnection() + "\"", null, e );
    } finally {
      if ( mine != null ) {
        RUNNING.remove( caller, mine );
      }
    }
  }

  /** The Metadata query for a request; {@code columns} receives the preview's columns, in the query's order. */
  static Query query( DatasetDefinition d, PhysicalSource source, DatasetModelGenerator.Generated generated, Request r, int limit,
                      List<PreviewColumn> columns ) {
    LogicalModel reporting = reporting( generated );
    Map<String, Column> byName = new HashMap<>();
    d.getColumns().forEach( c -> byName.put( c.getName(), c ) );
    Map<String, Measure> measuresByName = new HashMap<>();
    List<Measure> modelMeasures = d.getModel() == null ? List.of() : d.getModel().getMeasures();
    modelMeasures.forEach( m -> measuresByName.put( m.getName(), m ) );

    List<String> fields = r.getFields() == null ? null : new ArrayList<>( new LinkedHashSet<>( r.getFields() ) );
    List<String> measures = r.getMeasures() == null ? null : new ArrayList<>( new LinkedHashSet<>( r.getMeasures() ) );
    if ( fields == null && measures == null ) {
      fields = new ArrayList<>();
      measures = new ArrayList<>();
      if ( modelMeasures.isEmpty() ) {
        // No measures: the rows reports list, over the first kept columns.
        for ( Column c : d.getColumns() ) {
          if ( fields.size() < DEFAULT_FIELDS && !c.isHidden() && source.tableOf( c.getName() ) != null ) {
            fields.add( c.getName() );
          }
        }
      } else {
        // The model's totals by its first dimension's top level.
        if ( d.getModel() != null && !d.getModel().getDimensions().isEmpty()
          && !d.getModel().getDimensions().get( 0 ).getLevels().isEmpty() ) {
          fields.add( d.getModel().getDimensions().get( 0 ).getLevels().get( 0 ) );
        }
        for ( Measure m : modelMeasures.subList( 0, Math.min( MAX_SELECTIONS, modelMeasures.size() ) ) ) {
          measures.add( m.getName() );
        }
      }
    }
    fields = fields == null ? List.of() : fields;
    measures = measures == null ? List.of() : measures;
    if ( fields.size() > MAX_SELECTIONS ) {
      throw invalid( "fields", "at most " + MAX_SELECTIONS + " fields" );
    }
    if ( measures.size() > MAX_SELECTIONS ) {
      throw invalid( "measures", "at most " + MAX_SELECTIONS + " measures" );
    }
    if ( fields.isEmpty() && measures.isEmpty() ) {
      throw invalid( "fields", "Choose a field or a measure to preview" );
    }

    Query q = new Query( generated.getDomain(), reporting );
    List<Selection> grouped = new ArrayList<>();
    for ( int i = 0; i < fields.size(); i++ ) {
      String name = fields.get( i );
      Column c = byName.get( name );
      LogicalColumn lc = c == null ? null : logicalColumn( reporting, source, name );
      if ( lc == null ) {
        throw invalid( "fields[" + i + "]", "\"" + name + "\" is not a column the dataset keeps" );
      }
      Selection s = new Selection( category( reporting, lc ), lc, AggregationType.NONE );
      q.getSelections().add( s );
      grouped.add( s );
      columns.add( new PreviewColumn( name, label( c ), PreviewColumn.Role.FIELD, c.getType(), null, c.getFormat() ) );
    }
    for ( int i = 0; i < measures.size(); i++ ) {
      String name = measures.get( i );
      Measure m = measuresByName.get( name );
      if ( m != null && m.isCalculated() ) {
        // Worked out from the other measures' totals by its formula field (CWBA-74): not totalled again.
        LogicalColumn calc = byId( reporting, Calculations.measureColumnId( name ) );
        if ( calc == null ) {
          throw invalid( "measures[" + i + "]", "the calculated measure \"" + name + "\" isn't in the model" );
        }
        q.getSelections().add( new Selection( category( reporting, calc ), calc, AggregationType.NONE ) );
        columns.add( new PreviewColumn( name, name, PreviewColumn.Role.MEASURE, null, null, m.getFormat() ) );
        continue;
      }
      LogicalColumn lc = m == null ? null : logicalColumn( reporting, source, m.getColumn() );
      if ( lc == null ) {
        throw invalid( "measures[" + i + "]", m == null ? "\"" + name + "\" is not a measure of the model"
          : "the measure \"" + name + "\" totals \"" + m.getColumn() + "\", which the dataset doesn't keep" );
      }
      DatasetDefinition.Aggregation agg = m.getAggregation() == null ? DatasetDefinition.Aggregation.SUM : m.getAggregation();
      q.getSelections().add( new Selection( category( reporting, lc ), lc, DatasetModelGenerator.aggregationType( agg ) ) );
      // Counts are whole numbers whatever they count; other totals take their type from the database.
      boolean count = agg == DatasetDefinition.Aggregation.COUNT || agg == DatasetDefinition.Aggregation.COUNT_DISTINCT;
      columns.add( new PreviewColumn( name, name, PreviewColumn.Role.MEASURE, count ? ColumnType.INTEGER : null, agg,
        m.getFormat() ) );
    }
    // Sorted by the fields, so that the first rows are the same each time.
    grouped.forEach( s -> q.getOrders().add( new Order( s, Order.Type.ASC ) ) );
    q.setLimit( limit + 1 );
    return q;
  }

  /**
   * The connection's SQL dialect, as publishing describes it. Built here rather than with ThinModelConverter, which
   * starts the whole Kettle environment when it isn't (only the database types are needed).
   */
  static DatabaseMeta databaseMeta( String connection, SqlDataSource ds ) {
    DatabaseMeta meta = new DatabaseMeta();
    meta.setName( connection );
    meta.setDatabaseType( ds.getDialectType() == null ? "GENERIC" : ds.getDialectType() );
    meta.setAccessType( DatabaseMeta.TYPE_ACCESS_JNDI );
    meta.setDBName( connection );
    if ( ds.getAttributes() != null ) {
      ds.getAttributes().forEach( ( k, v ) -> meta.getAttributes().setProperty( k, v ) );
    }
    meta.setQuoteAllFields( true );
    return meta;
  }

  /** The domain's reporting model: the one without an OLAP cube. */
  private static LogicalModel reporting( DatasetModelGenerator.Generated g ) {
    String id = g.getIds().getModelId();
    for ( LogicalModel m : g.getDomain().getLogicalModels() ) {
      if ( id.equals( m.getId() ) ) {
        return m;
      }
    }
    return g.getDomain().getLogicalModels().get( 0 );
  }

  /** The reporting model's field over a kept definition column, found by the table and column it reads. */
  private static LogicalColumn logicalColumn( LogicalModel reporting, PhysicalSource source, String column ) {
    PhysicalSource.Table t = source.tableOf( column );
    if ( t == null ) {
      return null;
    }
    String key = DatasetModelGenerator.tableIds( source ).get( source.getTables().indexOf( t ) ) + "\u0000" + t.getColumns().get( column );
    for ( LogicalTable lt : reporting.getLogicalTables() ) {
      for ( LogicalColumn lc : lt.getLogicalColumns() ) {
        if ( key.equals( DatasetModelGenerator.fieldKey( lc ) ) ) {
          return lc;
        }
      }
    }
    return null;
  }

  private static LogicalColumn byId( LogicalModel reporting, String id ) {
    for ( LogicalTable lt : reporting.getLogicalTables() ) {
      for ( LogicalColumn lc : lt.getLogicalColumns() ) {
        if ( id.equals( lc.getId() ) ) {
          return lc;
        }
      }
    }
    return null;
  }

  private static Category category( LogicalModel reporting, LogicalColumn lc ) {
    for ( Category c : reporting.getCategories() ) {
      if ( c.getLogicalColumns().contains( lc ) ) {
        return c;
      }
    }
    return reporting.getCategories().isEmpty() ? null : reporting.getCategories().get( 0 );
  }

  private static String label( Column c ) {
    return c.getLabel() != null && !c.getLabel().trim().isEmpty() ? c.getLabel().trim() : c.getName();
  }

  private static DatasetApiException invalid( String path, String message ) {
    return new DatasetApiException( Code.INVALID_REQUEST, path, message, null, null );
  }
}
