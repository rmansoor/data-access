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

import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Reads and writes the files of a cloud connection (CWBA-367, CWBA-376): a folder's files and subfolders, a file's
 * content, writing a file, and a test that the root can be listed. Every path is relative to the connection's root
 * ({@link CloudPaths}); nothing outside it is reachable.
 */
public interface CloudFiles {

  /** A connection ready to use: as stored, plus its secrets in clear (never kept, logged or returned). */
  final class Opened {
    public final CloudConnection connection;
    public final Map<String, String> secrets;

    public Opened( CloudConnection connection, Map<String, String> secrets ) {
      this.connection = connection;
      this.secrets = secrets;
    }
  }

  /** A file written: its key in the bucket and its size. */
  final class Written {
    public final String key;
    public final long size;

    public Written( String key, long size ) {
      this.key = key;
      this.size = size;
    }
  }

  /** A write refused because a file of that name is there and overwriting wasn't asked for. */
  final class AlreadyExists extends IOException {
    public AlreadyExists( String key ) {
      super( "A file named " + key.substring( key.lastIndexOf( '/' ) + 1 ) + " is already there; it isn't replaced unless overwriting is on" );
    }
  }

  /** The files in {@code folder} matching {@code pattern} (a glob; any when blank), newest first. */
  List<RemoteFiles.Found> list( Opened c, String folder, String pattern ) throws IOException;

  /** The subfolders of {@code folder}, by name. */
  List<String> folders( Opened c, String folder ) throws IOException;

  InputStream open( Opened c, String folder, String name ) throws IOException;

  /**
   * Writes a local file as {@code name} in {@code folder} (CWBA-376, for CWBA-377's scheduled output). An existing
   * file of that name is replaced only when {@code overwrite}; otherwise {@link AlreadyExists}, checked by the store
   * itself (a conditional create), so two writers can't both win.
   */
  Written write( Opened c, String folder, String name, Path file, String contentType, boolean overwrite ) throws IOException;

  /** Lists the root; throws with the reason when it can't. */
  void test( Opened c ) throws IOException;

  /** One bucket of one provider, through its SDK; paths are keys in the bucket ("" is the bucket's top). */
  interface Store extends AutoCloseable {
    /** The files directly in {@code dir} (no trailing slash; "" for the top) whose names match. */
    List<RemoteFiles.Found> files( String dir, Pattern match ) throws IOException;

    List<String> folders( String dir ) throws IOException;

    InputStream read( String key ) throws IOException;

    /** Writes {@code file} at {@code key}; {@link AlreadyExists} unless {@code overwrite} when one is there. */
    void write( String key, Path file, String contentType, boolean overwrite ) throws IOException;

    /** A request that needs the credentials and the bucket: listing at most one entry in {@code dir}. */
    void probe( String dir ) throws IOException;

    @Override
    void close();
  }

  /** The most entries one listing returns (a folder with more lists its first ones). */
  int MAX_ENTRIES = 10_000;

  /**
   * Through each vendor's own SDK (CWBA-376): AWS SDK v2 for S3 and S3-compatible stores, Azure Storage Blob, and
   * Google Cloud Storage. A client is made per connection version (every save changes the "changed" stamp) and kept
   * while used, the least recently used closed past {@link #MAX_CLIENTS}.
   */
  final class Sdk implements CloudFiles {
    static final int MAX_CLIENTS = 64;
    private final Function<Opened, Store> factory;
    private final Map<String, Store> clients = new LinkedHashMap<>( 16, 0.75f, true ) {
      @Override
      protected boolean removeEldestEntry( Map.Entry<String, Store> eldest ) {
        if ( size() > MAX_CLIENTS ) {
          eldest.getValue().close();
          return true;
        }
        return false;
      }
    };

    public Sdk() {
      this( Sdk::make );
    }

    /** With another way to make a store (tests). */
    public Sdk( Function<Opened, Store> factory ) {
      this.factory = factory;
    }

    static Store make( Opened c ) {
      CloudTypes.Type t = CloudTypes.of( c.connection.getType() )
        .orElseThrow( () -> new IllegalArgumentException( "Unknown connection type " + c.connection.getType() ) );
      if ( t == CloudTypes.S3 ) {
        return new S3Store( c );
      }
      if ( t == CloudTypes.AZURE ) {
        return new AzureStore( c );
      }
      return new GcsStore( c );
    }

    private Store store( Opened c ) throws IOException {
      String bucketProblem = CloudPaths.nameProblem( c.connection.getBucket() );
      if ( bucketProblem != null ) {
        throw new IOException( "The connection's bucket " + bucketProblem );
      }
      String key = digest( c.connection.getId() + "\n" + c.connection.getChanged() + "\n" + c.connection.getType() );
      synchronized ( clients ) {
        Store s = clients.get( key );
        if ( s != null ) {
          return s;
        }
      }
      Store made;
      try {
        made = factory.apply( c );
      } catch ( RuntimeException e ) {
        throw new IOException( scrub( message( e ), c.secrets ), e );
      }
      synchronized ( clients ) {
        Store raced = clients.putIfAbsent( key, made );
        if ( raced != null ) {
          made.close();
          return raced;
        }
        return made;
      }
    }

    @Override
    public List<RemoteFiles.Found> list( Opened c, String folder, String pattern ) throws IOException {
      Pattern p = RemoteFiles.glob( pattern );
      List<RemoteFiles.Found> out = call( c, s -> s.files( dir( c, folder ), p ) );
      out = new ArrayList<>( out );
      out.sort( RemoteFiles.NEWEST );
      return out;
    }

    @Override
    public List<String> folders( Opened c, String folder ) throws IOException {
      List<String> out = new ArrayList<>( call( c, s -> s.folders( dir( c, folder ) ) ) );
      out.sort( String::compareTo );
      return out;
    }

    @Override
    public InputStream open( Opened c, String folder, String name ) throws IOException {
      String key = key( c, folder, name );
      return call( c, s -> s.read( key ) );
    }

    @Override
    public Written write( Opened c, String folder, String name, Path file, String contentType, boolean overwrite ) throws IOException {
      String key = key( c, folder, name );
      long size = Files.size( file );
      call( c, s -> {
        s.write( key, file, contentType, overwrite );
        return null;
      } );
      return new Written( key, size );
    }

    @Override
    public void test( Opened c ) throws IOException {
      call( c, s -> {
        s.probe( dir( c, "" ) );
        return null;
      } );
    }

    /** The folder's key under the connection's root; a path that would leave it is an IOException like any other. */
    private static String dir( Opened c, String folder ) throws IOException {
      try {
        return CloudPaths.underRoot( c.connection, folder );
      } catch ( IllegalArgumentException e ) {
        throw new IOException( e.getMessage() );
      }
    }

    private static String key( Opened c, String folder, String name ) throws IOException {
      String problem = CloudPaths.nameProblem( name );
      if ( problem != null ) {
        throw new IOException( "The file name " + problem );
      }
      String path = dir( c, folder );
      return path.isEmpty() ? name : path + "/" + name;
    }

    private interface Call<T> {
      T on( Store s ) throws IOException;
    }

    /** A store call whose failures never carry a secret. */
    private <T> T call( Opened c, Call<T> call ) throws IOException {
      Store s = store( c );
      try {
        return call.on( s );
      } catch ( AlreadyExists e ) {
        throw e;
      } catch ( IOException | RuntimeException e ) {
        throw new IOException( scrub( message( e ), c.secrets ), e );
      }
    }

    private static String message( Throwable e ) {
      String m = e.getMessage();
      return m == null || m.isBlank() ? e.getClass().getSimpleName() : m;
    }

    static String digest( String s ) {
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

  /** The folder prefix of {@code dir} for a listing: "" for the top, else "dir/". */
  static String prefix( String dir ) {
    return dir == null || dir.isEmpty() ? "" : dir + "/";
  }
}
