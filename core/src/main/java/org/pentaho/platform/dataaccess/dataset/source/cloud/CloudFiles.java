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
package org.pentaho.platform.dataaccess.dataset.source.cloud;

import org.apache.commons.vfs2.FileObject;
import org.apache.commons.vfs2.FileType;
import org.pentaho.di.connections.ConnectionDetails;
import org.pentaho.di.connections.ConnectionManager;
import org.pentaho.di.core.bowl.BaseBowl;
import org.pentaho.di.core.bowl.DefaultBowl;
import org.pentaho.di.core.variables.VariableSpace;
import org.pentaho.di.core.variables.Variables;
import org.pentaho.di.core.vfs.KettleVFS;
import org.pentaho.di.shared.SharedObjectsIO;
import org.pentaho.metastore.api.IMetaStore;
import org.pentaho.metastore.stores.memory.MemoryMetaStore;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads the files of a cloud connection (CWBA-367): a folder's files and subfolders, a file's content, and a test that
 * the root can be listed. Every path is relative to the connection's root ({@link CloudPaths}).
 */
public interface CloudFiles {

  /** A connection ready to read: as stored, plus its secrets in clear (never kept, logged or returned). */
  final class Opened {
    public final CloudConnection connection;
    public final Map<String, String> secrets;

    public Opened( CloudConnection connection, Map<String, String> secrets ) {
      this.connection = connection;
      this.secrets = secrets;
    }
  }

  /** PDI's installed connection types (such as s3, abfss, gs): the cloud types offered are those with a plugin. */
  List<String> pdiTypes();

  /** The files in {@code folder} matching {@code pattern} (a glob; any when blank), newest first. */
  List<RemoteFiles.Found> list( Opened c, String folder, String pattern ) throws IOException;

  /** The subfolders of {@code folder}, by name. */
  List<String> folders( Opened c, String folder ) throws IOException;

  InputStream open( Opened c, String folder, String name ) throws IOException;

  /** Lists the root; throws with the reason when it can't. */
  void test( Opened c ) throws IOException;

  /**
   * Through PDI's own connection types: for each request the connection is made in memory, in a metastore of its own,
   * and read through {@code pvfs://}. It is never saved where PDI keeps connections, so it isn't one of PDI's named
   * connections and nothing else on the server can use it.
   */
  final class Pdi implements CloudFiles {

    private static final com.fasterxml.jackson.databind.ObjectMapper SETTER = new com.fasterxml.jackson.databind.ObjectMapper()
      .configure( com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false )
      .setVisibility( com.fasterxml.jackson.annotation.PropertyAccessor.ALL, com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.NONE )
      .setVisibility( com.fasterxml.jackson.annotation.PropertyAccessor.SETTER, com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.PUBLIC_ONLY );

    /** A bowl whose only connection is the one being read. */
    private static final class OneConnection extends BaseBowl {
      private final IMetaStore store = new MemoryMetaStore();

      @Override
      public IMetaStore getMetastore() {
        return store;
      }

      @Override
      public SharedObjectsIO getSharedObjectsIO() {
        return DefaultBowl.getInstance().getSharedObjectsIO();
      }

      @Override
      public VariableSpace getADefaultVariableSpace() {
        // No server variables: nothing in a path or setting can expand to one.
        return new Variables();
      }
    }

    @Override
    public List<String> pdiTypes() {
      List<String> out = new ArrayList<>();
      ConnectionManager.getInstance().getProviders().forEach( p -> out.add( p.getKey() ) );
      return out;
    }

    @Override
    public List<RemoteFiles.Found> list( Opened c, String folder, String pattern ) throws IOException {
      Pattern p = RemoteFiles.glob( pattern );
      List<RemoteFiles.Found> out = new ArrayList<>();
      for ( FileObject f : children( c, folder ) ) {
        String name = f.getName().getBaseName();
        if ( f.getType() == FileType.FILE && p.matcher( name ).matches() ) {
          out.add( new RemoteFiles.Found( name, Instant.ofEpochMilli( f.getContent().getLastModifiedTime() ), f.getContent().getSize() ) );
        }
      }
      out.sort( RemoteFiles.NEWEST );
      return out;
    }

    @Override
    public List<String> folders( Opened c, String folder ) throws IOException {
      List<String> out = new ArrayList<>();
      for ( FileObject f : children( c, folder ) ) {
        if ( f.getType() == FileType.FOLDER ) {
          out.add( f.getName().getBaseName() );
        }
      }
      out.sort( String::compareTo );
      return out;
    }

    @Override
    public InputStream open( Opened c, String folder, String name ) throws IOException {
      String problem = CloudPaths.nameProblem( name );
      if ( problem != null ) {
        throw new IOException( "The file name " + problem );
      }
      String path = CloudPaths.underRoot( c.connection, folder );
      FileObject f = resolve( c, path.isEmpty() ? name : path + "/" + name );
      if ( f.getType() != FileType.FILE ) {
        throw new IOException( "No file " + name + " in " + ( folder == null || folder.isEmpty() ? "the root folder" : folder ) );
      }
      return f.getContent().getInputStream();
    }

    @Override
    public void test( Opened c ) throws IOException {
      children( c, "" );
    }

    private FileObject[] children( Opened c, String folder ) throws IOException {
      FileObject dir = resolve( c, CloudPaths.underRoot( c.connection, folder ) );
      if ( !dir.exists() ) {
        throw new IOException( "No folder " + ( folder == null || folder.isEmpty() ? "at the connection's root" : folder ) );
      }
      if ( dir.getType() != FileType.FOLDER ) {
        throw new IOException( ( folder == null || folder.isEmpty() ? "The connection's root" : folder ) + " isn't a folder" );
      }
      return dir.getChildren();
    }

    private FileObject resolve( Opened c, String pathInBucket ) throws IOException {
      CloudTypes.Type t = CloudTypes.of( c.connection.getType() )
        .orElseThrow( () -> new IOException( "Unknown connection type " + c.connection.getType() ) );
      String bucket = c.connection.getBucket();
      String bucketProblem = CloudPaths.nameProblem( bucket );
      if ( bucketProblem != null ) {
        throw new IOException( "The connection's bucket " + bucketProblem );
      }
      Bound b = bind( t, c );
      String url = "pvfs://" + b.name + "/" + bucket + ( pathInBucket.isEmpty() ? "" : "/" + pathInBucket );
      try {
        return KettleVFS.getInstance( b.bowl ).getFileObject( url );
      } catch ( Exception e ) {
        throw new IOException( scrub( e.getMessage(), c.secrets ), e );
      }
    }

    /** A connection made in memory, kept while PDI may use it: PDI holds its manager only weakly. */
    private static final class Bound {
      final OneConnection bowl;
      final ConnectionManager manager;
      final String name;

      Bound( OneConnection bowl, ConnectionManager manager, String name ) {
        this.bowl = bowl;
        this.manager = manager;
        this.name = name;
      }
    }

    private static final int MAX_BOUND = 128;
    private static final java.util.concurrent.atomic.AtomicLong GENERATION = new java.util.concurrent.atomic.AtomicLong();
    /** By connection version, most recently used last. */
    private static final Map<String, Bound> BOUND = new java.util.LinkedHashMap<>( 16, 0.75f, true ) {
      @Override
      protected boolean removeEldestEntry( Map.Entry<String, Bound> eldest ) {
        return size() > MAX_BOUND;
      }
    };

    private Bound bind( CloudTypes.Type t, Opened c ) throws IOException {
      Map<String, Object> settings = CloudTypes.pdiSettings( t, c.connection, c.secrets );
      // Every save changes the connection's "changed" stamp (and each test has its own), so this names one version.
      String key = digest( c.connection.getId() + "\n" + c.connection.getChanged() + "\n" + t.pdiType );
      synchronized ( BOUND ) {
        Bound b = BOUND.get( key );
        if ( b != null ) {
          return b;
        }
      }
      OneConnection bowl = new OneConnection();
      ConnectionManager manager = ConnectionManager.getInstance( bowl );
      ConnectionDetails details = manager.createConnectionDetails( t.pdiType );
      if ( details == null ) {
        throw new IOException( "This server has no " + t.label + " support (PDI's " + t.pdiType + " plugin isn't installed)" );
      }
      try {
        SETTER.updateValue( details, settings );
      } catch ( com.fasterxml.jackson.databind.JsonMappingException e ) {
        throw new IOException( "The settings don't fit a " + t.label + " connection", e );
      }
      // A name never used before: PDI caches file systems by connection name, and one cached for a bowl that was let go
      // can't be used again.
      String name = "cloud-" + key.substring( 0, 12 ) + "-" + GENERATION.incrementAndGet();
      details.setName( name );
      manager.save( details );
      Bound b = new Bound( bowl, manager, name );
      synchronized ( BOUND ) {
        Bound raced = BOUND.putIfAbsent( key, b );
        return raced != null ? raced : b;
      }
    }

    private static String digest( String s ) {
      try {
        byte[] d = MessageDigest.getInstance( "SHA-256" ).digest( s.getBytes( StandardCharsets.UTF_8 ) );
        return HexFormat.of().formatHex( d, 0, 12 );
      } catch ( NoSuchAlgorithmException e ) {
        throw new IllegalStateException( e );
      }
    }
  }

  /** {@code message} with any of the secrets' values masked, for errors shown to administrators or logged. */
  static String scrub( String message, Map<String, String> secrets ) {
    if ( message == null ) {
      return null;
    }
    String m = message;
    for ( String v : secrets.values() ) {
      if ( v != null && v.length() >= 4 ) {
        m = m.replace( v, "****" );
      }
    }
    return m;
  }
}
