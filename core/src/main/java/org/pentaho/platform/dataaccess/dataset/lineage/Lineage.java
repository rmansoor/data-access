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
package org.pentaho.platform.dataaccess.dataset.lineage;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Which reports use what a dataset publishes (CWBA-80). A scan reads the repository's report files into the
 * {@link LineageIndex}, only those new or changed since the scan before; it runs nightly, on demand, and before a
 * delete. Lookups read the index.
 */
public final class Lineage {

  private static final Log LOG = LogFactory.getLog( Lineage.class );
  private final LineageFiles files;
  private final LineageIndex.Store store;
  /**
   * The one nightly scan of this server (CWBA-759). Each dataset service builds a Lineage; before, each started a scan
   * of its own that was never stopped, and one ran into the repository after it had closed.
   */
  private static ScheduledExecutorService nightly;

  public Lineage( LineageFiles files, LineageIndex.Store store ) {
    this.files = files;
    this.store = store;
  }

  /** A report that uses a dataset: directly, or through a report it shows ({@code via}). */
  @JsonInclude( JsonInclude.Include.NON_EMPTY )
  @JsonPropertyOrder( { "path", "title", "type", "via", "references" } )
  public static final class Report {
    private final String path;
    private final String title;
    private final String type;
    private final String via;
    private final List<ReportReference> references;

    Report( String path, String title, String type, String via, List<ReportReference> references ) {
      this.path = path;
      this.title = title;
      this.type = type;
      this.via = via;
      this.references = references;
    }

    public String getPath() {
      return path;
    }

    /** The file name without its extension. */
    public String getTitle() {
      return title;
    }

    public String getType() {
      return type;
    }

    /** For a dashboard: the report on it that uses the dataset. */
    public String getVia() {
      return via;
    }

    /** What of the dataset it reads, with the fields when the file says. */
    public List<ReportReference> getReferences() {
      return references;
    }
  }

  /** Whether the caller may open the report. */
  public boolean visible( String path ) {
    return files.visible( path );
  }

  public LineageIndex index() {
    return store.get();
  }

  /** Report files larger than this aren't read (a 2 GB .prpt, or a crafted one, would take the heap); they're logged. */
  public static final long MAX_FILE_BYTES = 50L * 1024 * 1024;

  /** Reads the report files changed since the last scan, drops those gone, and keeps the index. */
  public LineageIndex refresh() {
    return refresh( null );
  }

  /**
   * As {@link #refresh()}, but reads changed files only for {@code budget} (null: no limit). Files left are kept as
   * they were and counted in {@link LineageIndex#getPending()}, so the next scan reads them.
   */
  public synchronized LineageIndex refresh( Duration budget ) {
    long start = System.nanoTime();
    long deadline = budget == null ? Long.MAX_VALUE : start + budget.toNanos();
    int pending = 0;
    List<String> skipped = new ArrayList<>();
    LineageIndex before = store.get();
    LineageIndex after = new LineageIndex();
    Map<String, LineageIndex.Entry> files = new TreeMap<>();
    Map<String, Long> seen = new TreeMap<>();
    int read = 0;
    List<LineageFiles.File> listed = this.files.list();
    for ( LineageFiles.File f : listed ) {
      seen.put( f.path, f.lastModified );
      Long was = before.getSeen().get( f.path );
      if ( was != null && was == f.lastModified ) {
        if ( before.getSkipped().contains( f.path ) ) {
          skipped.add( f.path );
        }
        LineageIndex.Entry kept = before.getFiles().get( f.path );
        if ( kept != null ) {
          files.put( f.path, kept );
        }
        continue;
      }
      if ( System.nanoTime() > deadline ) {
        // Out of time: as it was, to be read next time.
        pending++;
        if ( was != null ) {
          seen.put( f.path, was );
        } else {
          seen.remove( f.path );
        }
        LineageIndex.Entry kept = before.getFiles().get( f.path );
        if ( kept != null ) {
          files.put( f.path, kept );
        }
        continue;
      }
      if ( f.size > MAX_FILE_BYTES ) {
        skipped.add( f.path );
        LOG.warn( "Lineage skipped " + f.path + ": " + f.size + " bytes, more than " + MAX_FILE_BYTES + "; what it uses isn't known" );
        continue;
      }
      read++;
      try {
        ReportScanner.Found found = ReportScanner.scan( f.path, this.files.read( f.path ) );
        if ( !found.references.isEmpty() || !found.uses.isEmpty() ) {
          files.put( f.path, new LineageIndex.Entry( f.path, f.lastModified, found ) );
        }
      } catch ( RuntimeException e ) {
        LOG.info( "Lineage couldn't read " + f.path + ": " + e.getMessage() );
      }
    }
    after.setFiles( files );
    after.setSeen( seen );
    after.setScanned( listed.size() );
    after.setRead( read );
    after.setPending( pending );
    after.setSkipped( skipped );
    after.setScannedAt( Instant.now().toString() );
    after.setScanMillis( Duration.ofNanos( System.nanoTime() - start ).toMillis() );
    store.set( after );
    LOG.info( "Lineage scan: " + listed.size() + " report files, " + read + " read, " + files.size() + " use data, in "
      + after.getScanMillis() + " ms" );
    return after;
  }

  /**
   * The reports that read the metadata domain or Mondrian catalog, and the dashboards that show one of those.
   *
   * @param domainId the domain the dataset publishes (with or without ".xmi")
   * @param catalog  the catalog it publishes, or null when it publishes none
   */
  public List<Report> downstream( String domainId, String catalog ) {
    LineageIndex index = store.get();
    List<Report> out = new ArrayList<>();
    Map<String, Report> direct = new HashMap<>();
    for ( LineageIndex.Entry e : index.getFiles().values() ) {
      List<ReportReference> refs = e.getReferences().stream()
        .filter( r -> r.reads( ReportReference.Kind.DOMAIN, domainId ) || ( catalog != null && r.reads( ReportReference.Kind.CATALOG, catalog ) ) )
        .collect( Collectors.toList() );
      if ( !refs.isEmpty() ) {
        Report r = new Report( e.getPath(), title( e.getPath() ), e.getType(), null, refs );
        out.add( r );
        direct.put( e.getPath(), r );
      }
    }
    for ( LineageIndex.Entry e : index.getFiles().values() ) {
      if ( direct.containsKey( e.getPath() ) ) {
        continue;
      }
      e.getUses().stream().filter( direct::containsKey ).findFirst().ifPresent( via ->
        out.add( new Report( e.getPath(), title( e.getPath() ), e.getType(), via, List.of() ) ) );
    }
    out.sort( ( a, b ) -> a.getPath().compareToIgnoreCase( b.getPath() ) );
    return out;
  }

  private static String title( String path ) {
    String name = path.substring( path.lastIndexOf( '/' ) + 1 );
    int dot = name.lastIndexOf( '.' );
    return dot > 0 ? name.substring( 0, dot ) : name;
  }

  /**
   * Scans every night at {@code at}, server time, and once a minute after start when the index was never built. One
   * scan per server: later calls, from other dataset services, change nothing until {@link #stopScans()}.
   */
  public void scanNightly( LocalTime at ) {
    synchronized ( Lineage.class ) {
      if ( nightly != null ) {
        return;
      }
      nightly = Executors.newSingleThreadScheduledExecutor( r -> {
        Thread t = new Thread( r, "dataset-lineage-scan" );
        t.setDaemon( true );
        return t;
      } );
      nightly.schedule( () -> safely( true ), 1, TimeUnit.MINUTES );
      LocalDateTime now = LocalDateTime.now();
      LocalDateTime next = now.toLocalDate().atTime( at );
      if ( !next.isAfter( now ) ) {
        next = next.plusDays( 1 );
      }
      long delay = Duration.between( now.atZone( ZoneId.systemDefault() ), next.atZone( ZoneId.systemDefault() ) ).toMinutes();
      nightly.scheduleAtFixedRate( () -> safely( false ), delay, TimeUnit.DAYS.toMinutes( 1 ), TimeUnit.MINUTES );
    }
  }

  /** Stops the server's scan; the plugin is unloaded or the server stops. */
  public static void stopScans() {
    synchronized ( Lineage.class ) {
      if ( nightly != null ) {
        nightly.shutdownNow();
        nightly = null;
      }
    }
  }

  static boolean scanning() {
    synchronized ( Lineage.class ) {
      return nightly != null;
    }
  }

  /** The server is stopping: its repository may have closed already, so no scan starts (CWBA-759). */
  private static boolean serverStopping() {
    try {
      return org.pentaho.platform.api.engine.IServerStatusProvider.LOCATOR.getProvider().getStatus()
        == org.pentaho.platform.api.engine.IServerStatusProvider.ServerStatus.STOPPING;
    } catch ( RuntimeException | LinkageError e ) {
      return false;
    }
  }

  private void safely( boolean onlyIfNever ) {
    if ( serverStopping() ) {
      return;
    }
    try {
      if ( onlyIfNever && store.get().getScannedAt() != null ) {
        return;
      }
      refresh();
    } catch ( RuntimeException e ) {
      LOG.warn( "The lineage scan failed", e );
    }
  }
}
