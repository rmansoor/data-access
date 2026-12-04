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

import org.apache.commons.vfs2.FileObject;
import org.apache.commons.vfs2.FileType;
import org.pentaho.di.connections.ConnectionDetails;
import org.pentaho.di.connections.ConnectionManager;
import org.pentaho.di.core.bowl.DefaultBowl;
import org.pentaho.di.core.vfs.KettleVFS;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Files in cloud storage, through PDI's named VFS connections (CWBA-77): S3, Azure Blob, Google Cloud Storage, or any
 * other connection type PDI has a plugin for. Credentials stay in the connection; a dataset names it.
 */
public interface RemoteFiles {

  /** A file found: its name in the folder, when it last changed, its size. */
  final class Found {
    public final String name;
    public final Instant modified;
    public final long size;

    public Found( String name, Instant modified, long size ) {
      this.name = name;
      this.modified = modified;
      this.size = size;
    }
  }

  /** A connection a dataset may read from. */
  final class Connection {
    public final String name;
    public final String type;

    public Connection( String name, String type ) {
      this.name = name;
      this.type = type;
    }

    public String getName() {
      return name;
    }

    public String getType() {
      return type;
    }
  }

  List<Connection> connections();

  /** The files of {@code folder} whose names match {@code pattern} (a glob; any when blank), newest first. */
  List<Found> list( String connection, String folder, String pattern ) throws IOException;

  InputStream open( String connection, String folder, String name ) throws IOException;

  /** A glob ({@code *}, {@code ?}) as a pattern on whole names, case-sensitive as object stores are. */
  static Pattern glob( String pattern ) {
    if ( pattern == null || pattern.isBlank() ) {
      return Pattern.compile( ".*" );
    }
    StringBuilder b = new StringBuilder();
    for ( char c : pattern.trim().toCharArray() ) {
      b.append( c == '*' ? ".*" : c == '?' ? "." : Pattern.quote( String.valueOf( c ) ) );
    }
    return Pattern.compile( b.toString() );
  }

  /** Newest first, then by name. */
  Comparator<Found> NEWEST = Comparator.comparing( ( Found f ) -> f.modified ).reversed().thenComparing( f -> f.name );

  /** PDI's connections, read as {@code pvfs://<connection>/<folder>/<name>}. */
  final class Vfs implements RemoteFiles {

    @Override
    public List<Connection> connections() {
      ConnectionManager manager = ConnectionManager.getInstance();
      List<Connection> out = new ArrayList<>();
      for ( String name : manager.getNames() ) {
        ConnectionDetails d = manager.getConnectionDetails( name );
        out.add( new Connection( name, d == null ? null : d.getType() ) );
      }
      out.sort( Comparator.comparing( c -> c.name.toLowerCase( Locale.ROOT ) ) );
      return out;
    }

    @Override
    public List<Found> list( String connection, String folder, String pattern ) throws IOException {
      Pattern p = glob( pattern );
      List<Found> out = new ArrayList<>();
      FileObject dir = resolve( connection, folder );
      if ( !dir.exists() || dir.getType() != FileType.FOLDER ) {
        throw new IOException( "No folder " + folder + " on connection " + connection );
      }
      for ( FileObject f : dir.getChildren() ) {
        String name = f.getName().getBaseName();
        if ( f.getType() == FileType.FILE && p.matcher( name ).matches() ) {
          out.add( new Found( name, Instant.ofEpochMilli( f.getContent().getLastModifiedTime() ), f.getContent().getSize() ) );
        }
      }
      out.sort( NEWEST );
      return out;
    }

    @Override
    public InputStream open( String connection, String folder, String name ) throws IOException {
      return resolve( connection, folder + "/" + name ).getContent().getInputStream();
    }

    private static FileObject resolve( String connection, String path ) throws IOException {
      if ( connection.contains( "/" ) || connection.contains( ":" ) ) {
        throw new IOException( "\"" + connection + "\" isn't a connection name" );
      }
      String clean = path.replace( '\\', '/' ).replaceAll( "^/+", "" );
      if ( clean.contains( "../" ) || clean.endsWith( ".." ) ) {
        throw new IOException( "\"" + path + "\" leaves the connection's folders" );
      }
      try {
        return KettleVFS.getInstance( DefaultBowl.getInstance() ).getFileObject( "pvfs://" + connection + "/" + clean );
      } catch ( Exception e ) {
        throw new IOException( e.getMessage(), e );
      }
    }
  }
}
