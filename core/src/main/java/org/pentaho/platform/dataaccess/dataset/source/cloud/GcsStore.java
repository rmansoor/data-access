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

import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageException;
import com.google.cloud.storage.StorageOptions;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Google Cloud Storage with Google's storage SDK over its HTTP transport (CWBA-376; no gRPC). Signs in with a service
 * account key only: Google's general credential loader also accepts "external account" files, which can fetch
 * addresses or run commands on the server, so other credential types are refused.
 */
final class GcsStore implements CloudFiles.Store {
  private final Storage storage;
  private final String bucket;

  GcsStore( CloudFiles.Opened c ) {
    CloudConnection conn = c.connection;
    String json = c.secrets.get( "serviceAccountKey" );
    ServiceAccountCredentials creds;
    try {
      creds = ServiceAccountCredentials.fromStream( new ByteArrayInputStream( ( json == null ? "" : json ).getBytes( StandardCharsets.UTF_8 ) ) );
    } catch ( IOException e ) {
      throw new UncheckedIOException( new IOException( "The service account key isn't a Google service account key (JSON)" ) );
    }
    StorageOptions.Builder b = StorageOptions.http().setCredentials( creds ).setProjectId( creds.getProjectId() );
    String endpoint = CloudTypes.blankToNull( conn.getSettings().get( "endpoint" ) );
    if ( endpoint != null ) {
      b.setHost( endpoint );
    }
    this.storage = b.build().getService();
    this.bucket = conn.getBucket();
  }

  @Override
  public List<RemoteFiles.Found> files( String dir, Pattern match ) {
    String prefix = CloudFiles.prefix( dir );
    List<RemoteFiles.Found> out = new ArrayList<>();
    for ( Blob o : storage.list( bucket, Storage.BlobListOption.prefix( prefix ), Storage.BlobListOption.currentDirectory() ).iterateAll() ) {
      if ( o.isDirectory() ) {
        continue;
      }
      String name = o.getName().substring( prefix.length() );
      if ( !name.isEmpty() && match.matcher( name ).matches() ) {
        Instant modified = o.getUpdateTimeOffsetDateTime() == null ? Instant.EPOCH : o.getUpdateTimeOffsetDateTime().toInstant();
        out.add( new RemoteFiles.Found( name, modified, o.getSize() == null ? 0 : o.getSize() ) );
        if ( out.size() >= CloudFiles.MAX_ENTRIES ) {
          break;
        }
      }
    }
    return out;
  }

  @Override
  public List<String> folders( String dir ) {
    String prefix = CloudFiles.prefix( dir );
    List<String> out = new ArrayList<>();
    for ( Blob o : storage.list( bucket, Storage.BlobListOption.prefix( prefix ), Storage.BlobListOption.currentDirectory() ).iterateAll() ) {
      if ( o.isDirectory() ) {
        String name = o.getName().substring( prefix.length() );
        out.add( name.endsWith( "/" ) ? name.substring( 0, name.length() - 1 ) : name );
        if ( out.size() >= CloudFiles.MAX_ENTRIES ) {
          break;
        }
      }
    }
    return out;
  }

  @Override
  public InputStream read( String key ) throws IOException {
    if ( storage.get( BlobId.of( bucket, key ) ) == null ) {
      throw new IOException( "No file " + key.substring( key.lastIndexOf( '/' ) + 1 ) + " there" );
    }
    return Channels.newInputStream( storage.reader( BlobId.of( bucket, key ) ) );
  }

  @Override
  public void write( String key, Path file, String contentType, boolean overwrite ) throws IOException {
    BlobInfo.Builder info = BlobInfo.newBuilder( bucket, key );
    if ( contentType != null ) {
      info.setContentType( contentType );
    }
    try {
      if ( overwrite ) {
        storage.createFrom( info.build(), file );
      } else {
        storage.createFrom( info.build(), file, Storage.BlobWriteOption.doesNotExist() ); // a conditional create
      }
    } catch ( StorageException e ) {
      if ( e.getCode() == 412 ) {
        throw new CloudFiles.AlreadyExists( key );
      }
      throw e;
    }
  }

  @Override
  public void probe( String dir ) {
    storage.list( bucket, Storage.BlobListOption.prefix( CloudFiles.prefix( dir ) ), Storage.BlobListOption.currentDirectory(),
      Storage.BlobListOption.pageSize( 1 ) ).getValues().iterator().hasNext();
  }

  @Override
  public void close() {
    try {
      storage.close();
    } catch ( Exception e ) {
      // nothing to keep
    }
  }
}
