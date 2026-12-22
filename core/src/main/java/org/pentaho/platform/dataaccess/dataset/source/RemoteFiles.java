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
import java.util.Map;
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

  /** The connection types this server can create (key and label), such as s3 "Amazon S3". */
  default List<Connection> types() {
    return List.of();
  }

  /**
   * Creates or replaces a connection of {@code type} named {@code name}, its settings by their PDI property names (for
   * S3: endpoint, accessKey, secretKey, region, pathStyleAccess, authType…). With {@code test}, it is tested first and
   * not saved when the test fails.
   */
  default void save( String type, String name, Map<String, String> properties, boolean test ) throws IOException {
    throw new IOException( "This server can't create file connections" );
  }

  default void delete( String name ) throws IOException {
    throw new IOException( "This server can't delete file connections" );
  }

  /** The files of {@code folder} whose names match {@code pattern} (a glob; any when blank), newest first. */
  List<Found> list( String connection, String folder, String pattern ) throws IOException;

  InputStream open( String connection, String folder, String name ) throws IOException;

  /** The subfolders of {@code folder}, by name (CWBA-367: browsing). */
  default List<String> folders( String connection, String folder ) throws IOException {
    throw new IOException( "This server can't list folders of file connections" );
  }

  /** The most wildcards a pattern may have: more, matched against long names, backtracks badly. */
  int MAX_WILDCARDS = 10;

  /**
   * A glob ({@code *}, {@code ?}) as a pattern on whole names, case-sensitive as object stores are. Repeated {@code *}s
   * are one; more than {@link #MAX_WILDCARDS} wildcards are refused.
   *
   * @throws IllegalArgumentException for too many wildcards
   */
  static Pattern glob( String pattern ) {
    if ( pattern == null || pattern.isBlank() ) {
      return Pattern.compile( ".*" );
    }
    String p = pattern.trim().replaceAll( "\\*+", "*" );
    if ( p.chars().filter( c -> c == '*' || c == '?' ).count() > MAX_WILDCARDS ) {
      throw new IllegalArgumentException( "has more than " + MAX_WILDCARDS + " wildcards" );
    }
    StringBuilder b = new StringBuilder();
    for ( char c : p.toCharArray() ) {
      b.append( c == '*' ? ".*" : c == '?' ? "." : Pattern.quote( String.valueOf( c ) ) );
    }
    return Pattern.compile( b.toString() );
  }

  /** Whether a folder path climbs out of where it starts: a {@code ..} segment (either slash). */
  static boolean climbs( String folder ) {
    if ( folder == null ) {
      return false;
    }
    for ( String segment : folder.replace( '\\', '/' ).split( "/" ) ) {
      if ( segment.trim().equals( ".." ) ) {
        return true;
      }
    }
    return false;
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
    public List<Connection> types() {
      List<Connection> out = new ArrayList<>();
      ConnectionManager.getInstance().getProviders().forEach( p -> out.add( new Connection( p.getKey(), p.getName() ) ) );
      out.sort( Comparator.comparing( c -> c.name ) );
      return out;
    }

    @Override
    public void save( String type, String name, Map<String, String> properties, boolean test ) throws IOException {
      ConnectionManager manager = ConnectionManager.getInstance();
      ConnectionDetails details = manager.createConnectionDetails( type );
      if ( details == null ) {
        throw new IOException( "This server has no connection type \"" + type + "\"" );
      }
      try {
        SETTER.updateValue( details, properties );
      } catch ( com.fasterxml.jackson.databind.JsonMappingException e ) {
        throw new IOException( "The settings don't fit a " + type + " connection: " + e.getOriginalMessage(), e );
      }
      details.setName( name );
      if ( test ) {
        boolean ok;
        try {
          ok = manager.test( details );
        } catch ( Exception e ) {
          throw new IOException( "The connection failed its test: " + e.getMessage(), e );
        }
        if ( !ok ) {
          throw new IOException( "The connection failed its test" );
        }
      }
      if ( !manager.save( details ) ) {
        throw new IOException( "The connection couldn't be saved" );
      }
    }

    @Override
    public void delete( String name ) throws IOException {
      ConnectionManager manager = ConnectionManager.getInstance();
      if ( !manager.exists( name ) ) {
        throw new IOException( "No connection is named \"" + name + "\"" );
      }
      manager.delete( name );
    }

    /** Sets a connection's settings through its setters only; unknown names are ignored. */
    private static final com.fasterxml.jackson.databind.ObjectMapper SETTER = new com.fasterxml.jackson.databind.ObjectMapper()
      .configure( com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false )
      .setVisibility( com.fasterxml.jackson.annotation.PropertyAccessor.ALL, com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.NONE )
      .setVisibility( com.fasterxml.jackson.annotation.PropertyAccessor.SETTER, com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.PUBLIC_ONLY );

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
      return resolve( connection, folder == null || folder.isEmpty() ? name : folder + "/" + name ).getContent().getInputStream();
    }

    @Override
    public List<String> folders( String connection, String folder ) throws IOException {
      List<String> out = new ArrayList<>();
      FileObject dir = resolve( connection, folder );
      if ( !dir.exists() || dir.getType() != org.apache.commons.vfs2.FileType.FOLDER ) {
        throw new IOException( "No folder " + folder + " in " + connection );
      }
      for ( FileObject f : dir.getChildren() ) {
        if ( f.getType() == org.apache.commons.vfs2.FileType.FOLDER ) {
          out.add( f.getName().getBaseName() );
        }
      }
      out.sort( String::compareTo );
      return out;
    }

    private static FileObject resolve( String connection, String path ) throws IOException {
      if ( connection.contains( "/" ) || connection.contains( ":" ) ) {
        throw new IOException( "\"" + connection + "\" isn't a connection name" );
      }
      String clean = path == null ? "" : path.replace( '\\', '/' ).replaceAll( "^/+", "" );
      if ( RemoteFiles.climbs( clean ) ) {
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
