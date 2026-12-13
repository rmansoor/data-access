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

import com.azure.core.http.HttpClient;
import com.azure.core.http.okhttp.OkHttpAsyncHttpClientBuilder;
import com.azure.core.util.Context;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.models.BlobHttpHeaders;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobRequestConditions;
import com.azure.storage.blob.models.BlobStorageException;
import com.azure.storage.blob.models.ListBlobsOptions;
import com.azure.storage.blob.options.BlobUploadFromFileOptions;
import com.azure.storage.common.StorageSharedKeyCredential;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Azure Blob Storage, and Data Lake Storage Gen2 through its blob endpoint, with the Azure Storage Blob SDK
 * (CWBA-376), over OkHttp (the plugin's own; no Netty). The container is the connection's bucket. Signs in with the
 * account key, a SAS token or a service principal; an endpoint covers sovereign clouds, private endpoints and Azurite.
 */
final class AzureStore implements CloudFiles.Store {
  private static final Duration TIMEOUT = Duration.ofMinutes( 30 );
  private final BlobContainerClient container;

  AzureStore( CloudFiles.Opened c ) {
    CloudConnection conn = c.connection;
    String account = conn.getSettings().get( "accountName" );
    String endpoint = CloudTypes.blankToNull( conn.getSettings().get( "endpoint" ) );
    HttpClient http = new OkHttpAsyncHttpClientBuilder().connectionTimeout( Duration.ofSeconds( 15 ) ).readTimeout( Duration.ofMinutes( 2 ) ).build();
    BlobServiceClientBuilder b = new BlobServiceClientBuilder()
      .endpoint( endpoint != null ? endpoint : "https://" + account + ".blob.core.windows.net" )
      .httpClient( http );
    switch ( CloudTypes.AZURE.method( conn ) ) {
      case "sas":
        b.sasToken( c.secrets.get( "sasToken" ) );
        break;
      case "servicePrincipal":
        b.credential( new ClientSecretCredentialBuilder().tenantId( conn.getSettings().get( "tenantId" ) )
          .clientId( conn.getSettings().get( "clientId" ) ).clientSecret( c.secrets.get( "clientSecret" ) ).httpClient( http ).build() );
        break;
      default:
        b.credential( new StorageSharedKeyCredential( account, c.secrets.get( "sharedKey" ) ) );
    }
    this.container = b.buildClient().getBlobContainerClient( conn.getBucket() );
  }

  private Iterable<BlobItem> entries( String prefix, Integer max ) {
    ListBlobsOptions o = new ListBlobsOptions().setPrefix( prefix );
    if ( max != null ) {
      o.setMaxResultsPerPage( max );
    }
    return container.listBlobsByHierarchy( "/", o, TIMEOUT );
  }

  @Override
  public List<RemoteFiles.Found> files( String dir, Pattern match ) {
    String prefix = CloudFiles.prefix( dir );
    List<RemoteFiles.Found> out = new ArrayList<>();
    for ( BlobItem i : entries( prefix, null ) ) {
      if ( Boolean.TRUE.equals( i.isPrefix() ) ) {
        continue;
      }
      String name = i.getName().substring( prefix.length() );
      if ( !name.isEmpty() && match.matcher( name ).matches() ) {
        Instant modified = i.getProperties() == null || i.getProperties().getLastModified() == null ? Instant.EPOCH
          : i.getProperties().getLastModified().toInstant();
        long size = i.getProperties() == null || i.getProperties().getContentLength() == null ? 0 : i.getProperties().getContentLength();
        out.add( new RemoteFiles.Found( name, modified, size ) );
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
    for ( BlobItem i : entries( prefix, null ) ) {
      if ( Boolean.TRUE.equals( i.isPrefix() ) ) {
        String name = i.getName().substring( prefix.length() );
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
    try {
      return container.getBlobClient( key ).openInputStream();
    } catch ( BlobStorageException e ) {
      if ( e.getStatusCode() == 404 ) {
        throw new IOException( "No file " + key.substring( key.lastIndexOf( '/' ) + 1 ) + " there" );
      }
      throw e;
    }
  }

  @Override
  public void write( String key, Path file, String contentType, boolean overwrite ) throws IOException {
    BlobClient blob = container.getBlobClient( key );
    BlobUploadFromFileOptions o = new BlobUploadFromFileOptions( file.toString() );
    if ( contentType != null ) {
      o.setHeaders( new BlobHttpHeaders().setContentType( contentType ) );
    }
    if ( !overwrite ) {
      o.setRequestConditions( new BlobRequestConditions().setIfNoneMatch( "*" ) ); // a conditional create
    }
    try {
      blob.uploadFromFileWithResponse( o, TIMEOUT, Context.NONE );
    } catch ( BlobStorageException e ) {
      if ( e.getStatusCode() == 409 || e.getStatusCode() == 412 ) {
        throw new CloudFiles.AlreadyExists( key );
      }
      throw e;
    }
  }

  @Override
  public void probe( String dir ) {
    entries( CloudFiles.prefix( dir ), 1 ).iterator().hasNext();
  }

  @Override
  public void close() {
    // the SDK's clients hold no resources of their own past the HTTP client's pool, which idles out
  }
}
