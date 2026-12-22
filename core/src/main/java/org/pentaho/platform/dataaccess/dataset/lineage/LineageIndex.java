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

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * The lineage index (CWBA-80): each report file the last scan read, what it reads and when it last changed, so the next
 * scan reads only the files changed since.
 */
@JsonIgnoreProperties( ignoreUnknown = true )
@JsonInclude( JsonInclude.Include.NON_EMPTY )
public final class LineageIndex {

  /** One report file. */
  @JsonIgnoreProperties( ignoreUnknown = true )
  @JsonInclude( JsonInclude.Include.NON_EMPTY )
  public static final class Entry {
    private String path;
    private String type;
    private long lastModified;
    private List<ReportReference> references = new ArrayList<>();
    /** Other reports it shows (a dashboard's). */
    private Set<String> uses = new LinkedHashSet<>();

    public Entry() {
    }

    public Entry( String path, long lastModified, ReportScanner.Found found ) {
      this.path = path;
      this.type = ReportScanner.type( path );
      this.lastModified = lastModified;
      this.references = found.references;
      this.uses = found.uses;
    }

    public String getPath() {
      return path;
    }

    public void setPath( String path ) {
      this.path = path;
    }

    public String getType() {
      return type;
    }

    public void setType( String type ) {
      this.type = type;
    }

    public long getLastModified() {
      return lastModified;
    }

    public void setLastModified( long lastModified ) {
      this.lastModified = lastModified;
    }

    public List<ReportReference> getReferences() {
      return references;
    }

    public void setReferences( List<ReportReference> references ) {
      this.references = references == null ? new ArrayList<>() : references;
    }

    public Set<String> getUses() {
      return uses;
    }

    public void setUses( Set<String> uses ) {
      this.uses = uses == null ? new LinkedHashSet<>() : uses;
    }
  }

  /** Report files by path; only those that read a domain or catalog, or show another report. */
  private Map<String, Entry> files = new TreeMap<>();
  /** Every file seen, with when it last changed, so an unchanged one isn't read again. */
  private Map<String, Long> seen = new TreeMap<>();
  private String scannedAt;
  private long scanMillis;
  private int scanned;
  private int read;
  /** Changed report files a time-boxed scan left for the next one. */
  private int pending;
  /** Report files too large to read ({@link Lineage#MAX_FILE_BYTES}): what they use isn't known. */
  private List<String> skipped = new ArrayList<>();

  public Map<String, Entry> getFiles() {
    return files;
  }

  public void setFiles( Map<String, Entry> files ) {
    this.files = files == null ? new TreeMap<>() : new TreeMap<>( files );
  }

  public Map<String, Long> getSeen() {
    return seen;
  }

  public void setSeen( Map<String, Long> seen ) {
    this.seen = seen == null ? new TreeMap<>() : new TreeMap<>( seen );
  }

  /** When the last scan finished (ISO-8601), or null before the first. */
  public int getPending() {
    return pending;
  }

  public void setPending( int pending ) {
    this.pending = pending;
  }

  public List<String> getSkipped() {
    return skipped;
  }

  public void setSkipped( List<String> skipped ) {
    this.skipped = skipped == null ? new ArrayList<>() : skipped;
  }

  public String getScannedAt() {
    return scannedAt;
  }

  public void setScannedAt( String scannedAt ) {
    this.scannedAt = scannedAt;
  }

  public long getScanMillis() {
    return scanMillis;
  }

  public void setScanMillis( long scanMillis ) {
    this.scanMillis = scanMillis;
  }

  /** How many report files the last scan listed. */
  public int getScanned() {
    return scanned;
  }

  public void setScanned( int scanned ) {
    this.scanned = scanned;
  }

  /** How many of them it read (new or changed since the scan before). */
  public int getRead() {
    return read;
  }

  public void setRead( int read ) {
    this.read = read;
  }

  /** Where the index is kept. */
  public interface Store {
    LineageIndex get();

    void set( LineageIndex index );
  }

  public static final class InMemory implements Store {
    private LineageIndex index = new LineageIndex();

    @Override
    public synchronized LineageIndex get() {
      return MAPPER.convertValue( index, LineageIndex.class );
    }

    @Override
    public synchronized void set( LineageIndex index ) {
      this.index = MAPPER.convertValue( index, LineageIndex.class );
    }
  }

  /**
   * In the repository at {@code /etc/datasets/lineage.json}, as the system. It names files and data sources of all
   * users, so only administrators may open the file itself; everybody else sees lineage through the checked API.
   */
  public static final class InRepository implements Store {
    static final String PATH = DatasetPaths.ROOT + "/lineage.json";
    private final Supplier<IUnifiedRepository> repository;
    /** Whether the stored file's permissions were checked since the start: a file from an earlier version may lack them. */
    private final AtomicBoolean checked = new AtomicBoolean();

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public LineageIndex get() {
      return asSystem( () -> {
        IUnifiedRepository repo = repository.get();
        RepositoryFile file = repo.getFile( PATH );
        if ( file == null ) {
          return new LineageIndex();
        }
        if ( checked.compareAndSet( false, true ) ) {
          SecureFiles.keepForAdministrators( repo, file );
        }
        try ( InputStream in = repo.getDataForRead( file.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
          return MAPPER.readValue( in, LineageIndex.class );
        }
      } );
    }

    @Override
    public void set( LineageIndex index ) {
      asSystem( () -> {
        IUnifiedRepository repo = repository.get();
        SimpleRepositoryFileData data = new SimpleRepositoryFileData( new ByteArrayInputStream( MAPPER.writeValueAsBytes( index ) ),
          StandardCharsets.UTF_8.name(), "application/json" );
        RepositoryFile file = repo.getFile( PATH );
        if ( file != null ) {
          repo.updateFile( file, data, "Lineage scan" );
          SecureFiles.keepForAdministrators( repo, file );
          return null;
        }
        RepositoryFile root = repo.getFile( DatasetPaths.ROOT );
        if ( root == null ) {
          root = repo.createFolder( repo.getFile( "/etc" ).getId(), new RepositoryFile.Builder( "datasets" ).folder( true ).build(),
            "Create the datasets folder" );
        }
        SecureFiles.keepForAdministrators( repo,
          repo.createFile( root.getId(), new RepositoryFile.Builder( "lineage.json" ).build(), data, "Lineage scan" ) );
        checked.set( true );
        return null;
      } );
    }

    private static <T> T asSystem( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( "The lineage index could not be read or written", e );
      }
    }
  }

  static final ObjectMapper MAPPER = new ObjectMapper();
}
