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

import com.fasterxml.jackson.annotation.JsonInclude;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.MovedFrom;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.model.PublishedIds;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.StagingDefault;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Moves the data of datasets loaded from files to another database (CWBA-413): a dry run first, then, in the
 * background, for each dataset, a copy of its staged table on the target, a row count compared, the record switched
 * to the copy (with the version check) and a published dataset republished under the same names. The old table is
 * kept and recorded ({@link MovedFrom}) until the move is finished. A dataset that fails keeps its old table and goes
 * on working; running the move again moves what is left. Moves between different database products are refused for
 * now, and so are moves onto the server's own databases.
 */
public class StagingMove {
  private static final Log LOG = LogFactory.getLog( StagingMove.class );
  /** Who moved which dataset's data where, and the outcome; never a value of the data. */
  public static final String AUDIT_LOGGER = "org.pentaho.platform.datasets.audit";
  static final int BATCH = 1000;

  /** What the move needs from the server. */
  public interface Environment {
    List<StoredDataset> list();

    Optional<StoredDataset> load( String id );

    StoredDataset update( DatasetDefinition d, String expectedVersion );

    Connection open( String connection ) throws SQLException;

    boolean exists( String connection );

    /** Whether a load of the dataset is running now. */
    boolean loading( String id );

    /** Whether the dataset's files are all still there, so it can be loaded again; null when it fetches them itself. */
    Boolean reloadable( FileSource file );

    boolean canPublish();

    void republish( DatasetDefinition d );

    /** Where uploaded files are loaded from now on. */
    void stageInto( String connection, String schema );

    String user();

    void audit( String line );

    CsvStager stager();

    /** Data Source Wizard models that weren't upgraded to datasets; they stay where they are. */
    List<String> wizardModels();
  }

  public enum State { DRY_RUN, RUNNING, DONE }

  public enum ItemState { READY, MOVED, SKIPPED, FAILED }

  /** One dataset in a move. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class Item {
    private final String id;
    private final String name;
    private final String connection;
    private final String table;
    private Long rows;
    private final int appended;
    private Boolean reloadable;
    private final boolean published;
    private boolean canMove;
    private String reason;
    private volatile ItemState state;
    private volatile String movedTo;
    private volatile String error;
    private volatile String warning;

    Item( StoredDataset sd ) {
      DatasetDefinition d = sd.getDefinition();
      FileSource f = d.getSource().getFile();
      this.id = d.getId();
      this.name = d.getName();
      this.connection = d.getSource().getConnection();
      this.table = f.getStagingTable();
      this.appended = f.getAppended() == null ? 0 : f.getAppended().size();
      this.published = PublishedIds.published( d );
    }

    public String getId() {
      return id;
    }

    public String getName() {
      return name;
    }

    public String getConnection() {
      return connection;
    }

    public String getTable() {
      return table;
    }

    public Long getRows() {
      return rows;
    }

    public int getAppended() {
      return appended;
    }

    /** False: a file it was loaded from is gone, so it can't be loaded again (its data still moves). */
    public Boolean getReloadable() {
      return reloadable;
    }

    public boolean isPublished() {
      return published;
    }

    public boolean isCanMove() {
      return canMove;
    }

    public String getReason() {
      return reason;
    }

    public ItemState getState() {
      return state;
    }

    public String getMovedTo() {
      return movedTo;
    }

    public String getError() {
      return error;
    }

    public String getWarning() {
      return warning;
    }

    private Item refuse( String why ) {
      canMove = false;
      reason = why;
      state = ItemState.SKIPPED;
      return this;
    }
  }

  /** A dry run, or a move running or done. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class Report {
    private final String to;
    private final String schema;
    private volatile State state;
    private final String by;
    private final String started;
    private volatile String finished;
    private final List<Item> datasets;
    private final List<String> wizardModels;

    Report( String to, String schema, State state, String by, List<Item> datasets, List<String> wizardModels ) {
      this.to = to;
      this.schema = schema;
      this.state = state;
      this.by = by;
      this.started = Instant.now().toString();
      this.datasets = Collections.unmodifiableList( datasets );
      this.wizardModels = wizardModels;
    }

    public String getTo() {
      return to;
    }

    public String getSchema() {
      return schema;
    }

    public State getState() {
      return state;
    }

    public String getBy() {
      return by;
    }

    public String getStarted() {
      return started;
    }

    public String getFinished() {
      return finished;
    }

    public List<Item> getDatasets() {
      return datasets;
    }

    public List<String> getWizardModels() {
      return wizardModels;
    }

    public long getMoved() {
      return count( ItemState.MOVED );
    }

    public long getFailed() {
      return count( ItemState.FAILED );
    }

    public long getLeft() {
      return datasets.stream().filter( i -> i.canMove && i.state != ItemState.MOVED ).count();
    }

    private long count( ItemState s ) {
      return datasets.stream().filter( i -> i.state == s ).count();
    }
  }

  private final Environment env;
  private final AtomicReference<Report> last;
  /** Runs after a dataset's table was copied and before the copy is checked; for tests. */
  Runnable afterCopy = () -> { };

  public StagingMove( Environment env, AtomicReference<Report> last ) {
    this.env = env;
    this.last = last;
  }

  /** What a move to {@code to} would do; nothing is changed. */
  public Report plan( String to, String schema ) {
    checkTarget( to, schema );
    return new Report( to.trim(), blank( schema ), State.DRY_RUN, env.user(), items( to.trim() ), env.wizardModels() );
  }

  /** The move running now, or the last one; empty when there was none since the server started. */
  public Optional<Report> status() {
    return Optional.ofNullable( last.get() );
  }

  /**
   * Starts a move in a thread of its own and returns at once. One at a time: a second start while one runs gets
   * the running one back ({@link Report#getTo()} says where it goes).
   */
  public Report start( String to, String schema ) {
    checkTarget( to, schema );
    Report running = last.get();
    if ( running != null && running.state == State.RUNNING ) {
      return running;
    }
    Report report = new Report( to.trim(), blank( schema ), State.RUNNING, env.user(), items( to.trim() ), env.wizardModels() );
    if ( !last.compareAndSet( running, report ) ) {
      return last.get(); // another administrator started one meanwhile
    }
    String user = report.by;
    Thread t = new Thread( () -> run( report, user ), "Helix staging move" );
    t.setDaemon( true );
    t.start();
    return report;
  }

  /** Runs a move in this thread; for tests and {@link #start}. */
  Report runNow( String to, String schema ) {
    checkTarget( to, schema );
    Report report = new Report( to.trim(), blank( schema ), State.RUNNING, env.user(), items( to.trim() ), env.wizardModels() );
    last.set( report );
    run( report, report.by );
    return report;
  }

  private void run( Report report, String user ) {
    try {
      for ( Item item : report.datasets ) {
        if ( item.canMove ) {
          move( report, item, user );
        }
      }
      // From now on uploaded files load into the target; a dataset that didn't move keeps working where it is.
      env.stageInto( report.to, report.schema );
    } catch ( RuntimeException e ) {
      LOG.error( "The move of uploaded data to " + report.to + " stopped: " + e.getMessage(), e );
    } finally {
      report.finished = Instant.now().toString();
      report.state = State.DONE;
      env.audit( "user=" + user + " action=staging-move to=" + report.to + " moved=" + report.getMoved() + " failed="
        + report.getFailed() + " left=" + report.getLeft() );
    }
  }

  private void checkTarget( String to, String schema ) {
    if ( to == null || to.isBlank() ) {
      throw invalid( "to", "Name the connection to move the data to" );
    }
    if ( StagingDefault.platformDatabase( to ) ) {
      throw invalid( "to", "\"" + to.trim() + "\" is one of the server's own databases; uploaded data goes in a database of its own,"
        + " such as " + StagingDefault.DATASETS );
    }
    if ( schema != null && !schema.isBlank() && !schema.trim().matches( "[A-Za-z_][A-Za-z0-9_$]{0,127}" ) ) {
      throw invalid( "schema", "The schema must be a plain schema name (letters, digits, _ and $)" );
    }
    if ( !env.exists( to.trim() ) ) {
      throw invalid( "to", "The connection \"" + to.trim() + "\" can't be opened" );
    }
  }

  private static DatasetApiException invalid( String path, String message ) {
    return new DatasetApiException( DatasetApiException.Code.VALIDATION_FAILED, path, message,
      List.of( new DatasetProblem( path, message ) ), null );
  }

  /** The datasets loaded from a file, each with whether and why it can or can't move. */
  private List<Item> items( String to ) {
    List<StoredDataset> staged = new ArrayList<>();
    for ( StoredDataset sd : env.list() ) {
      DatasetDefinition d = sd.getDefinition();
      if ( d != null && d.getSource() != null && d.getSource().getType() == SourceType.FILE && d.getSource().getFile() != null
        && d.getSource().getFile().getStagingTable() != null && d.getSource().getConnection() != null ) {
        staged.add( sd );
      }
    }
    staged.sort( java.util.Comparator.comparing( sd -> String.valueOf( sd.getDefinition().getName() ).toLowerCase( Locale.ROOT ) ) );
    List<Item> out = new ArrayList<>();
    Database target = describe( to );
    for ( StoredDataset sd : staged ) {
      out.add( check( new Item( sd ), sd.getDefinition(), to, target ) );
    }
    return out;
  }

  private Item check( Item item, DatasetDefinition d, String to, Database target ) {
    FileSource f = d.getSource().getFile();
    item.reloadable = env.reloadable( f );
    item.state = ItemState.READY;
    if ( f.getMovedFrom() != null ) {
      return item.refuse( "Moved before, from " + f.getMovedFrom().getConnection() + ": undo or finish that move first" );
    }
    if ( item.connection.trim().equalsIgnoreCase( to ) ) {
      return item.refuse( "Already on " + to );
    }
    Database source = describe( item.connection );
    if ( source.error != null ) {
      return item.refuse( "Its connection can't be opened: " + source.error );
    }
    if ( target.error != null ) {
      return item.refuse( "The target can't be opened: " + target.error );
    }
    if ( source.sameAs( target ) ) {
      return item.refuse( "Already in that database (" + item.connection + " and " + to + " reach the same one)" );
    }
    if ( !source.product.equalsIgnoreCase( target.product ) ) {
      return item.refuse( "Moving between different database products (" + source.product + " to " + target.product
        + ") isn't supported yet" );
    }
    try ( Connection c = env.open( item.connection ) ) {
      item.rows = count( c, item.table );
    } catch ( SQLException | RuntimeException e ) {
      return item.refuse( "Its table " + item.table + " can't be read: " + e.getMessage() );
    }
    if ( env.loading( item.id ) ) {
      item.reason = "Loading now: it moves once the load has finished, if the move is run again";
    }
    item.canMove = true;
    return item;
  }

  private void move( Report report, Item item, String user ) {
    String to = report.to;
    StoredDataset sd = env.load( item.id ).orElse( null );
    DatasetDefinition d = sd == null ? null : sd.getDefinition();
    FileSource f = d == null || d.getSource() == null ? null : d.getSource().getFile();
    if ( f == null || !Objects.equals( item.connection, d.getSource().getConnection() ) || !Objects.equals( item.table, f.getStagingTable() )
      || f.getMovedFrom() != null ) {
      skip( item, user, to, "It changed since the move started (loaded again, moved or deleted); run the move again" );
      return;
    }
    if ( env.loading( item.id ) ) {
      skip( item, user, to, "It was loading; run the move again once the load has finished" );
      return;
    }
    String copy = null;
    long rows;
    try ( Connection source = env.open( item.connection ); Connection target = env.open( to ) ) {
      DatabaseMetaData tmd = target.getMetaData();
      String name = env.stager().newTableName( tmd, item.id );
      copy = report.schema == null ? name : report.schema + "." + name;
      rows = copy( source, item.table, target, copy );
      afterCopy.run();
      long there = count( target, copy );
      long here = count( source, item.table );
      if ( there != here || there != rows ) {
        drop( target, copy );
        fail( item, user, to, "The copy has " + there + " rows and the table " + here + "; nothing was changed", null );
        return;
      }
    } catch ( SQLException | RuntimeException e ) {
      if ( copy != null ) {
        dropQuietly( to, copy );
      }
      fail( item, user, to, "Copying its table failed; nothing was changed: " + e.getMessage(), e );
      return;
    }
    d.getSource().setConnection( to );
    f.setStagingTable( copy );
    f.setKeptTable( null );
    f.setMovedFrom( new MovedFrom( item.connection, item.table, to, copy, Instant.now().toString(), user ) );
    StoredDataset moved;
    try {
      moved = env.update( d, sd.getVersion() );
    } catch ( RuntimeException e ) {
      dropQuietly( to, copy );
      fail( item, user, to, "It changed while its data was copied; nothing was changed: " + e.getMessage(), null );
      return;
    }
    item.state = ItemState.MOVED;
    item.movedTo = copy;
    item.rows = rows;
    if ( item.published && env.canPublish() ) {
      try {
        env.republish( moved.getDefinition() );
      } catch ( RuntimeException e ) {
        LOG.warn( "Dataset " + item.id + " moved, but couldn't be republished", e );
        item.warning = "Moved, but republishing failed, so its reports read the old table until it is published again: "
          + e.getMessage();
      }
    }
    env.audit( "user=" + user + " action=staging-move dataset=" + item.id + " from=" + item.connection + "/" + item.table + " to="
      + to + "/" + copy + " rows=" + rows + " result=moved" + ( item.warning == null ? "" : " republished=false" ) );
  }

  private void skip( Item item, String user, String to, String why ) {
    item.state = ItemState.SKIPPED;
    item.reason = why;
    env.audit( "user=" + user + " action=staging-move dataset=" + item.id + " from=" + item.connection + "/" + item.table + " to=" + to
      + " result=skipped" );
  }

  private void fail( Item item, String user, String to, String why, Exception e ) {
    item.state = ItemState.FAILED;
    item.error = why;
    if ( e != null ) {
      LOG.warn( "Dataset " + item.id + " couldn't be moved to " + to, e );
    }
    env.audit( "user=" + user + " action=staging-move dataset=" + item.id + " from=" + item.connection + "/" + item.table + " to=" + to
      + " result=failed" );
  }

  /** Creates {@code into} on the target with the source table's columns and types, and copies the rows in one transaction. */
  static long copy( Connection source, String table, Connection target, String into ) throws SQLException {
    DatabaseMetaData smd = source.getMetaData();
    DatabaseMetaData tmd = target.getMetaData();
    List<String> names = new ArrayList<>();
    StringBuilder ddl = new StringBuilder( "CREATE TABLE " ).append( CsvStager.qualified( tmd, into ) ).append( " (" );
    try ( Statement s = source.createStatement(); ResultSet r = s.executeQuery( "SELECT * FROM " + CsvStager.qualified( smd, table )
      + " WHERE 1 = 0" ) ) {
      ResultSetMetaData m = r.getMetaData();
      for ( int i = 1; i <= m.getColumnCount(); i++ ) {
        names.add( m.getColumnName( i ) );
        ddl.append( i == 1 ? "" : ", " ).append( CsvStager.quote( tmd, m.getColumnName( i ) ) ).append( ' ' ).append( type( m, i ) );
        if ( m.isNullable( i ) == ResultSetMetaData.columnNoNulls ) {
          ddl.append( " NOT NULL" );
        }
      }
    }
    ddl.append( ')' );
    StringBuilder select = new StringBuilder( "SELECT " );
    StringBuilder insert = new StringBuilder( "INSERT INTO " ).append( CsvStager.qualified( tmd, into ) ).append( " (" );
    StringBuilder marks = new StringBuilder();
    for ( int i = 0; i < names.size(); i++ ) {
      select.append( i == 0 ? "" : ", " ).append( CsvStager.quote( smd, names.get( i ) ) );
      insert.append( i == 0 ? "" : ", " ).append( CsvStager.quote( tmd, names.get( i ) ) );
      marks.append( i == 0 ? "?" : ", ?" );
    }
    select.append( " FROM " ).append( CsvStager.qualified( smd, table ) );
    insert.append( ") VALUES (" ).append( marks ).append( ')' );
    boolean autoCommit = target.getAutoCommit();
    target.setAutoCommit( false );
    long rows = 0;
    try {
      try ( Statement create = target.createStatement() ) {
        create.execute( ddl.toString() );
      }
      try ( Statement read = source.createStatement(); PreparedStatement write = target.prepareStatement( insert.toString() ) ) {
        read.setFetchSize( BATCH );
        try ( ResultSet r = read.executeQuery( select.toString() ) ) {
          int width = names.size();
          int pending = 0;
          while ( r.next() ) {
            for ( int c = 1; c <= width; c++ ) {
              write.setObject( c, r.getObject( c ) );
            }
            write.addBatch();
            rows++;
            if ( ++pending == BATCH ) {
              write.executeBatch();
              pending = 0;
            }
          }
          if ( pending > 0 ) {
            write.executeBatch();
          }
        }
      }
      target.commit();
      return rows;
    } catch ( SQLException | RuntimeException e ) {
      try {
        target.rollback();
      } catch ( SQLException ignored ) {
        // the caller drops what may be left
      }
      throw e;
    } finally {
      target.setAutoCommit( autoCommit );
    }
  }

  /** The column's type as the database names it, with its length or precision where the type takes one. */
  static String type( ResultSetMetaData m, int i ) throws SQLException {
    String name = m.getColumnTypeName( i );
    int p = m.getPrecision( i );
    int s = m.getScale( i );
    switch ( m.getColumnType( i ) ) {
      case Types.CHAR:
      case Types.VARCHAR:
      case Types.NCHAR:
      case Types.NVARCHAR:
      case Types.VARBINARY:
      case Types.BINARY:
        return p > 0 && !name.contains( "(" ) ? name + "(" + p + ")" : name;
      case Types.DECIMAL:
      case Types.NUMERIC:
        return p > 0 && !name.contains( "(" ) ? name + "(" + p + "," + Math.max( 0, s ) + ")" : name;
      default:
        return name;
    }
  }

  static long count( Connection c, String table ) throws SQLException {
    try ( Statement s = c.createStatement(); ResultSet r = s.executeQuery( "SELECT COUNT(*) FROM "
      + CsvStager.qualified( c.getMetaData(), table ) ) ) {
      r.next();
      return r.getLong( 1 );
    }
  }

  private static void drop( Connection c, String table ) throws SQLException {
    boolean autoCommit = c.getAutoCommit();
    c.setAutoCommit( true );
    try ( Statement s = c.createStatement() ) {
      s.execute( "DROP TABLE " + CsvStager.qualified( c.getMetaData(), table ) );
    } finally {
      c.setAutoCommit( autoCommit );
    }
  }

  private void dropQuietly( String connection, String table ) {
    try ( Connection c = env.open( connection ) ) {
      drop( c, table );
    } catch ( SQLException | RuntimeException e ) {
      LOG.warn( "The copy " + table + " on " + connection + " couldn't be dropped; drop it by hand", e );
    }
  }

  private static String blank( String s ) {
    return s == null || s.isBlank() ? null : s.trim();
  }

  /** What a connection reaches: its database product, its address, and for HSQLDB the name the database gives itself. */
  private Database describe( String connection ) {
    Database d = new Database();
    try ( Connection c = env.open( connection ) ) {
      DatabaseMetaData md = c.getMetaData();
      d.product = String.valueOf( md.getDatabaseProductName() );
      d.url = md.getURL();
      if ( d.product.toLowerCase( Locale.ROOT ).contains( "hsql" ) ) {
        try ( Statement s = c.createStatement(); ResultSet r = s.executeQuery( "CALL DATABASE_NAME()" ) ) {
          d.name = r.next() ? r.getString( 1 ) : null;
        } catch ( SQLException e ) {
          LOG.debug( "An HSQLDB database didn't give its name", e );
        }
      }
    } catch ( SQLException | RuntimeException e ) {
      d.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
    return d;
  }

  private static final class Database {
    String product = "";
    String url;
    String name;
    String error;

    boolean sameAs( Database o ) {
      if ( name != null && name.equals( o.name ) ) {
        return true;
      }
      return url != null && url.equalsIgnoreCase( o.url );
    }
  }
}
