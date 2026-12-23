/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset.service;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * CWBA-828: the draft tables the dataset editor's previews read before a file dataset is saved, one per dataset, user
 * and HTTP session, on this server node only. A table is found only with the same three, so neither another user nor
 * another session of the same user (nor a call without a session) reaches it; its name is never sent to anyone.
 * <p>
 * A table is dropped when its dataset loads, is deleted or changes its file, when the editor cancels, when its session
 * ends, after {@link #IDLE_MILLIS} unused, and, past {@link #MAX_TABLES}, the longest unused first. Tables left by a
 * restart or a crash are dropped at start ({@code CsvStager#dropAllDrafts}). On a cluster, another node has none of
 * this node's tables, and its previews fall back to the words for a file not yet loaded.
 */
public final class DraftTables {

  private static final Log LOG = LogFactory.getLog( DraftTables.class );

  /** The most rows a draft table holds. */
  public static final int ROW_CAP = 1000;
  /** The most characters of values read for a draft table (about 2 MB of text). */
  public static final long CHAR_CAP = 2_000_000L;
  /** The most draft tables on this node at once. */
  public static final int MAX_TABLES = 20;
  /** Unused this long, a draft table is dropped. */
  public static final long IDLE_MILLIS = TimeUnit.MINUTES.toMillis( 30 );
  /** How often idle tables are looked for. */
  static final long SWEEP_MILLIS = TimeUnit.MINUTES.toMillis( 5 );

  private static final DraftTables SHARED = new DraftTables( System::currentTimeMillis );

  /** This node's draft tables. */
  public static DraftTables shared() {
    return SHARED;
  }

  /** Who a draft table is for. */
  public record Key( String datasetId, String user, String session ) {
  }

  /** Drops a table; called outside the registry's lock, and expected not to throw. */
  @FunctionalInterface
  public interface Drop {
    void run();
  }

  /** A draft table: where it is, which file it holds, its columns, and how to drop it. */
  public static final class Entry {
    final String connection;
    final String table;
    final String file;
    final List<DatasetDefinition.StagedColumn> columns;
    final long rows;
    final boolean capped;
    final Drop drop;
    volatile long used;

    public Entry( String connection, String table, String file, List<DatasetDefinition.StagedColumn> columns, long rows,
                  boolean capped, Drop drop ) {
      this.connection = connection;
      this.table = table;
      this.file = file;
      this.columns = List.copyOf( columns );
      this.rows = rows;
      this.capped = capped;
      this.drop = drop;
    }

    public String connection() {
      return connection;
    }

    public String table() {
      return table;
    }

    /** Which file (and appended files) it was loaded from. */
    public String file() {
      return file;
    }

    public List<DatasetDefinition.StagedColumn> columns() {
      return columns;
    }

    public long rows() {
      return rows;
    }

    public boolean capped() {
      return capped;
    }
  }

  private final Map<Key, Entry> tables = new ConcurrentHashMap<>();
  private final LongSupplier clock;
  private ScheduledExecutorService sweeper;

  DraftTables( LongSupplier clock ) {
    this.clock = clock;
  }

  /** Keeps {@code entry} for {@code key}, dropping the table it replaces and, past the limit, the longest unused. */
  public void put( Key key, Entry entry ) {
    List<Entry> dropped = new ArrayList<>();
    synchronized ( this ) {
      entry.used = clock.getAsLong();
      Entry old = tables.put( key, entry );
      if ( old != null && old != entry ) {
        dropped.add( old );
      }
      while ( tables.size() > MAX_TABLES ) {
        Map.Entry<Key, Entry> oldest = tables.entrySet().stream().filter( e -> e.getValue() != entry )
          .min( Comparator.comparingLong( e -> e.getValue().used ) ).orElse( null );
        if ( oldest == null ) {
          break;
        }
        tables.remove( oldest.getKey() );
        dropped.add( oldest.getValue() );
      }
      startSweeper();
    }
    drop( dropped );
  }

  /** The table for exactly this dataset, user and session, marked as used now. */
  public Optional<Entry> use( Key key ) {
    if ( key == null || key.session() == null ) {
      return Optional.empty();
    }
    Entry e = tables.get( key );
    if ( e != null ) {
      e.used = clock.getAsLong();
    }
    return Optional.ofNullable( e );
  }

  /** Whether {@code table} is this dataset's draft table for this user and session. */
  public boolean holds( Key key, String table ) {
    if ( key == null || key.session() == null || table == null ) {
      return false;
    }
    Entry e = tables.get( key );
    return e != null && table.equals( e.table );
  }

  /** Drops the table for this dataset, user and session (the editor cancelled, or the file changed). */
  public void remove( Key key ) {
    if ( key == null ) {
      return;
    }
    Entry e = tables.remove( key );
    if ( e != null ) {
      drop( List.of( e ) );
    }
  }

  /** Drops every draft table of a dataset: it loaded its file, or it was deleted. */
  public void removeDataset( String datasetId ) {
    removeIf( k -> k.datasetId().equals( datasetId ) );
  }

  /** Drops every draft table of an HTTP session that ended. */
  public void removeSession( String session ) {
    if ( session != null ) {
      removeIf( k -> session.equals( k.session() ) );
    }
  }

  /** Drops the tables unused for {@link #IDLE_MILLIS}; returns how many. */
  public int sweepIdle() {
    long now = clock.getAsLong();
    List<Entry> dropped = new ArrayList<>();
    synchronized ( this ) {
      tables.entrySet().removeIf( e -> {
        if ( now - e.getValue().used >= IDLE_MILLIS ) {
          dropped.add( e.getValue() );
          return true;
        }
        return false;
      } );
    }
    drop( dropped );
    return dropped.size();
  }

  /** Drops every table and stops the sweep (the plugin is unloaded). */
  public void clear() {
    List<Entry> dropped;
    synchronized ( this ) {
      dropped = new ArrayList<>( tables.values() );
      tables.clear();
      if ( sweeper != null ) {
        sweeper.shutdownNow();
        sweeper = null;
      }
    }
    drop( dropped );
  }

  /** How many draft tables this node holds. */
  public int size() {
    return tables.size();
  }

  private void removeIf( java.util.function.Predicate<Key> which ) {
    List<Entry> dropped = new ArrayList<>();
    synchronized ( this ) {
      tables.entrySet().removeIf( e -> {
        if ( which.test( e.getKey() ) ) {
          dropped.add( e.getValue() );
          return true;
        }
        return false;
      } );
    }
    drop( dropped );
  }

  private static void drop( List<Entry> entries ) {
    for ( Entry e : entries ) {
      try {
        e.drop.run();
      } catch ( RuntimeException x ) {
        LOG.warn( "Could not drop a draft table", x );
      }
    }
  }

  private void startSweeper() {
    if ( sweeper != null || this != SHARED ) {
      return;
    }
    sweeper = Executors.newSingleThreadScheduledExecutor( r -> {
      Thread t = new Thread( r, "dataset-draft-tables" );
      t.setDaemon( true );
      return t;
    } );
    sweeper.scheduleWithFixedDelay( () -> {
      try {
        sweepIdle();
      } catch ( RuntimeException e ) {
        LOG.warn( "The draft table sweep failed", e );
      }
    }, SWEEP_MILLIS, SWEEP_MILLIS, TimeUnit.MILLISECONDS );
  }
}
