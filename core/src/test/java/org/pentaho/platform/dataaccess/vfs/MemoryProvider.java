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

package org.pentaho.platform.dataaccess.vfs;

import io.github.rmansoor.vfs.Capability;
import io.github.rmansoor.vfs.Page;
import io.github.rmansoor.vfs.VfsClient;
import io.github.rmansoor.vfs.VfsConnection;
import io.github.rmansoor.vfs.VfsEntry;
import io.github.rmansoor.vfs.VfsException;
import io.github.rmansoor.vfs.VfsField;
import io.github.rmansoor.vfs.VfsPath;
import io.github.rmansoor.vfs.VfsProvider;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A storage that lives in a map, for tests: type {@code mem}, an access key, and a secret key that must be
 * {@link #GOOD_SECRET}. A wrong secret fails <b>with the secret in the message</b>, as a careless provider might, so that
 * tests can check the service masks it. Keys are {@code <container>/<prefix>/<path>}.
 */
public final class MemoryProvider implements VfsProvider {
  public static final String GOOD_SECRET = "wJalrXUtnFEMI-K7MDENG-bPxRfiCYEXAMPLEKEY";

  private final String type;
  private final boolean strict;
  /** What the last {@code open} was given: the secrets in clear, to check they arrive intact. */
  public volatile Map<String, String> lastSecrets = Map.of();
  public volatile VfsConnection lastConnection;

  /** Type {@code mem}, whose access key and secret key are required and which refuses a secret other than GOOD_SECRET. */
  public MemoryProvider() {
    this( "mem", true );
  }

  /** Another type that accepts any secrets, with every field optional (for connections made elsewhere). */
  public MemoryProvider( String type, boolean strict ) {
    this.type = type;
    this.strict = strict;
  }

  /** Every object by key; a folder is a key ending in "/". */
  public final Map<String, byte[]> objects = new TreeMap<>();
  /** When an object was last modified, by key; the default when none is set. */
  public final Map<String, Instant> modified = new TreeMap<>();
  public final AtomicInteger opened = new AtomicInteger();
  public final AtomicInteger closed = new AtomicInteger();
  /** When set, listing a folder fails with it, as a real store does for a folder or bucket that isn't there. */
  public volatile VfsException listFailure;
  /** When set, every write fails with it. */
  public volatile VfsException writeFailure;
  /** The content type each object was last written with. */
  public final Map<String, String> contentTypes = new java.util.concurrent.ConcurrentHashMap<>();

  @Override
  public String type() {
    return type;
  }

  @Override
  public String label() {
    return "Memory";
  }

  @Override
  public List<VfsField> fields() {
    if ( !strict ) {
      return List.of( VfsField.string( "accessKey", "Access key" ), VfsField.secret( "secretKey", "Secret key" ),
        VfsField.secret( "sessionToken", "Session token" ), VfsField.string( "region", "Region" ), VfsField.string( "accountName", "Account" ),
        VfsField.secret( "sharedKey", "Account key" ) );
    }
    return List.of( VfsField.string( "accessKey", "Access key" ).asRequired(), VfsField.secret( "secretKey", "Secret key" ).asRequired(),
      VfsField.string( "region", "Region" ) );
  }

  @Override
  public List<String> authMethods() {
    return strict ? List.of( "keys" ) : List.of( "keys", "sharedKey" );
  }

  @Override
  public Set<Capability> capabilities() {
    return Set.of();
  }

  private static String key( VfsConnection c, VfsPath p ) {
    String prefix = c.prefix().isRoot() ? "" : c.prefix() + "/";
    return c.container() + "/" + prefix + p;
  }

  @Override
  public VfsClient open( VfsConnection c, Map<String, String> secrets ) throws VfsException {
    String secret = secrets.get( "secretKey" );
    lastSecrets = Map.copyOf( secrets );
    lastConnection = c;
    if ( strict && !GOOD_SECRET.equals( secret ) ) {
      throw new VfsException.AccessDenied( "The request signature does not match (key " + secret + ")" );
    }
    opened.incrementAndGet();
    return new VfsClient() {
      private boolean isClosed;

      private String dir( VfsPath folder ) {
        String k = key( c, folder );
        return k.endsWith( "/" ) ? k : k + "/";
      }

      @Override
      public Page list( VfsPath folder, String glob, int limit, String pageToken ) throws VfsException {
        if ( listFailure != null ) {
          throw listFailure;
        }
        String d = dir( folder );
        TreeSet<String> names = new TreeSet<>();
        for ( String k : objects.keySet() ) {
          if ( k.startsWith( d ) && k.length() > d.length() ) {
            String rest = k.substring( d.length() );
            int slash = rest.indexOf( '/' );
            names.add( slash < 0 ? rest : rest.substring( 0, slash + 1 ) );
          }
        }
        List<VfsEntry> out = new ArrayList<>();
        for ( String n : names ) {
          try {
            if ( n.endsWith( "/" ) ) {
              out.add( VfsEntry.folder( folder.child( n.substring( 0, n.length() - 1 ) ) ) );
            } else {
              out.add( VfsEntry.file( folder.child( n ), objects.get( d + n ).length, modified.getOrDefault( d + n, Instant.parse( "2026-12-01T00:00:00Z" ) ) ) );
            }
          } catch ( VfsException.InvalidPath e ) {
            throw new IllegalStateException( e );
          }
        }
        return new Page( out, null );
      }

      @Override
      public VfsEntry stat( VfsPath path ) throws VfsException {
        byte[] b = objects.get( key( c, path ) );
        if ( b != null ) {
          return VfsEntry.file( path, b.length, Instant.parse( "2026-12-01T00:00:00Z" ) );
        }
        if ( objects.containsKey( key( c, path ) + "/" ) || objects.keySet().stream().anyMatch( k -> k.startsWith( key( c, path ) + "/" ) ) ) {
          return VfsEntry.folder( path );
        }
        throw new VfsException.NotFound( "There is no such file or folder." );
      }

      @Override
      public InputStream read( VfsPath file ) throws VfsException {
        byte[] b = objects.get( key( c, file ) );
        if ( b == null ) {
          throw new VfsException.NotFound( "There is no such file." );
        }
        return new ByteArrayInputStream( b );
      }

      @Override
      public VfsEntry write( VfsPath file, InputStream in, long length, String contentType, boolean overwrite ) throws VfsException {
        String k = key( c, file );
        if ( writeFailure != null ) {
          throw writeFailure;
        }
        if ( !overwrite && objects.containsKey( k ) ) {
          throw new VfsException.AlreadyExists( "A file is already there." );
        }
        try {
          objects.put( k, in.readAllBytes() );
          contentTypes.put( k, String.valueOf( contentType ) );
        } catch ( IOException e ) {
          throw new VfsException.Unavailable( "The upload failed." );
        }
        return VfsEntry.file( file, objects.get( k ).length, Instant.parse( "2026-12-01T00:00:00Z" ) );
      }

      @Override
      public void mkdir( VfsPath folder ) {
        objects.put( dir( folder ), new byte[ 0 ] );
      }

      @Override
      public void delete( VfsPath path ) throws VfsException {
        if ( objects.remove( key( c, path ) ) == null && objects.remove( dir( path ) ) == null ) {
          throw new VfsException.NotFound( "There is no such file or folder." );
        }
      }

      @Override
      public void probe() {
      }

      @Override
      public void close() {
        if ( !isClosed ) {
          isClosed = true;
          closed.incrementAndGet();
        }
      }
    };
  }
}
