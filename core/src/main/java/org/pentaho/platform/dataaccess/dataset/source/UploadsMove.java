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

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Supplier;

/**
 * Copies files uploaded to datasets from where they were kept before ({@code system/data-access/uploads}, inside the
 * plugin's own folder, which an upgrade may replace) to {@code system/helix-data/uploads} (CWBA-754), once.
 * <ul>
 *   <li>Nothing is ever deleted from the old folder; until the copy is done, {@link DatasetFiles} reads from both.</li>
 *   <li>Only names of the shape the server gives stored files ({@code <dataset id>/<uuid>.<ext>}) are copied; links and
 *   anything else, such as a name leaving the folder, are left alone and logged.</li>
 *   <li>A file already in the new folder is kept as it is; copies are owner-only.</li>
 *   <li>When every file is copied, a marker file in the new folder stops later starts from looking again.</li>
 * </ul>
 */
public class UploadsMove {
  private static final Log LOG = LogFactory.getLog( UploadsMove.class );
  static final String MARKER = ".copied-from-data-access";

  private final Supplier<Path> from;
  private final Supplier<Path> to;
  private Thread thread;

  /** For Spring: the platform's folders. */
  public UploadsMove() {
    this( SourceAdapters::oldUploadsFolder, SourceAdapters::uploadsFolder );
  }

  public UploadsMove( Supplier<Path> from, Supplier<Path> to ) {
    this.from = from;
    this.to = to;
  }

  /** What one run did. */
  public static final class Result {
    int copied;
    int kept;
    int refused;
    int failed;
    boolean skipped;

    public int getCopied() {
      return copied;
    }

    public int getKept() {
      return kept;
    }

    public int getRefused() {
      return refused;
    }

    public int getFailed() {
      return failed;
    }

    /** True when the marker said it was done before, or there was nothing to copy from. */
    public boolean isSkipped() {
      return skipped;
    }
  }

  /** Starts the copy in a thread of its own, so a large folder doesn't hold up the server's start. */
  public void start() {
    thread = new Thread( () -> {
      try {
        run();
      } catch ( RuntimeException e ) {
        LOG.warn( "Copying uploaded files to their new folder stopped; they are still read from the old one", e );
      }
    }, "Helix uploads copy" );
    thread.setDaemon( true );
    thread.start();
  }

  public void stop() {
    if ( thread != null ) {
      thread.interrupt();
    }
  }

  /** Copies what is left to copy, in this thread. */
  public Result run() {
    Result r = new Result();
    Path source = from.get();
    Path target = to.get();
    if ( source == null || target == null || !Files.isDirectory( source, LinkOption.NOFOLLOW_LINKS )
      || Files.exists( target.resolve( MARKER ) ) ) {
      r.skipped = true;
      return r;
    }
    Path src = source.toAbsolutePath().normalize();
    Path dst = target.toAbsolutePath().normalize();
    if ( src.equals( dst ) ) {
      r.skipped = true;
      return r;
    }
    try {
      Files.createDirectories( dst );
      OwnerOnly.folder( dst );
    } catch ( IOException e ) {
      LOG.warn( "The uploads folder " + dst + " couldn't be made; uploaded files are still read from " + src, e );
      r.failed++;
      return r;
    }
    try ( DirectoryStream<Path> datasets = Files.newDirectoryStream( src ) ) {
      for ( Path folder : datasets ) {
        if ( Thread.currentThread().isInterrupted() ) {
          r.failed++;
          break;
        }
        String id = folder.getFileName().toString();
        if ( !Files.isDirectory( folder, LinkOption.NOFOLLOW_LINKS ) || !id.matches( "[a-z0-9][a-z0-9-]{0,59}" ) ) {
          refuse( r, folder );
          continue;
        }
        try ( DirectoryStream<Path> files = Files.newDirectoryStream( folder ) ) {
          for ( Path file : files ) {
            copy( r, src, dst, id + "/" + file.getFileName() );
          }
        }
      }
    } catch ( IOException e ) {
      LOG.warn( "The old uploads folder " + src + " couldn't be read through; what wasn't copied is still read from there", e );
      r.failed++;
    }
    if ( r.failed == 0 ) {
      try {
        Files.writeString( dst.resolve( MARKER ), "Copied from " + src + "\n" );
      } catch ( IOException e ) {
        LOG.warn( "Couldn't mark the uploads as copied; the next start looks again", e );
      }
    }
    LOG.info( "Uploaded files copied from " + src + " to " + dst + ": " + r.copied + " copied, " + r.kept + " already there, "
      + r.refused + " left alone, " + r.failed + " failed. Nothing was deleted from " + src + "." );
    return r;
  }

  private void copy( Result r, Path src, Path dst, String name ) {
    Path file = src.resolve( name ).normalize();
    if ( !DatasetFiles.isStored( name ) || !file.startsWith( src ) || !Files.isRegularFile( file, LinkOption.NOFOLLOW_LINKS ) ) {
      if ( !name.contains( "/.upload-" ) ) { // an upload that was cut short
        refuse( r, file );
      }
      return;
    }
    Path into = dst.resolve( name ).normalize();
    if ( !into.startsWith( dst ) ) {
      refuse( r, file );
      return;
    }
    if ( Files.exists( into, LinkOption.NOFOLLOW_LINKS ) ) {
      r.kept++;
      return;
    }
    Path temp = null;
    try {
      Path folder = into.getParent();
      Files.createDirectories( folder );
      OwnerOnly.folder( folder );
      temp = Files.createTempFile( folder, ".copy-", ".part" );
      OwnerOnly.file( temp );
      Files.copy( file, temp, StandardCopyOption.REPLACE_EXISTING );
      OwnerOnly.file( temp );
      Files.move( temp, into, StandardCopyOption.ATOMIC_MOVE );
      temp = null;
      if ( !Files.exists( file, LinkOption.NOFOLLOW_LINKS ) ) {
        // deleted while it was copied (the dataset or the file): the copy mustn't bring it back
        Files.deleteIfExists( into );
        return;
      }
      r.copied++;
    } catch ( IOException e ) {
      LOG.warn( "The uploaded file " + name + " couldn't be copied; it is still read from " + src, e );
      r.failed++;
    } finally {
      if ( temp != null ) {
        try {
          Files.deleteIfExists( temp );
        } catch ( IOException e ) {
          LOG.debug( "A partial copy was left: " + temp, e );
        }
      }
    }
  }

  private static void refuse( Result r, Path p ) {
    LOG.warn( "Not copying " + p + ": it isn't a file this server stored for a dataset" );
    r.refused++;
  }
}
