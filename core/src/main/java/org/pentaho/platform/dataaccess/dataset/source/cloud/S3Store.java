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
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.CommonPrefix;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * S3 and S3-compatible stores through AWS SDK v2 (CWBA-376), over the JDK's HTTP client. With access keys, those;
 * without, the SDK's default chain (the server's IAM role). An endpoint makes it an S3-compatible store: path-style
 * addresses unless turned off, and checksums only where the API requires them (several stores refuse the newer ones).
 */
final class S3Store implements CloudFiles.Store {
  private final S3Client s3;
  private final String bucket;

  S3Store( CloudFiles.Opened c ) {
    CloudConnection conn = c.connection;
    String endpoint = CloudTypes.blankToNull( conn.getSettings().get( "endpoint" ) );
    String region = CloudTypes.blankToNull( conn.getSettings().get( "region" ) );
    String pathStyle = CloudTypes.blankToNull( conn.getSettings().get( "pathStyleAccess" ) );
    S3ClientBuilder b = S3Client.builder()
      .httpClient( UrlConnectionHttpClient.builder().connectionTimeout( Duration.ofSeconds( 15 ) ).socketTimeout( Duration.ofSeconds( 120 ) ).build() )
      .region( Region.of( region == null ? "us-east-1" : region ) )
      .overrideConfiguration( o -> o.apiCallTimeout( Duration.ofMinutes( 30 ) ) );
    if ( "keys".equals( CloudTypes.S3.method( conn ) ) ) {
      String token = CloudTypes.blankToNull( c.secrets.get( "sessionToken" ) );
      String access = conn.getSettings().get( "accessKey" );
      String secret = c.secrets.get( "secretKey" );
      AwsCredentials creds = token == null ? AwsBasicCredentials.create( access, secret ) : AwsSessionCredentials.create( access, secret, token );
      b.credentialsProvider( StaticCredentialsProvider.create( creds ) );
    } else {
      b.credentialsProvider( DefaultCredentialsProvider.builder().build() );
    }
    if ( endpoint != null ) {
      b.endpointOverride( URI.create( endpoint ) )
        .requestChecksumCalculation( RequestChecksumCalculation.WHEN_REQUIRED )
        .responseChecksumValidation( ResponseChecksumValidation.WHEN_REQUIRED );
    }
    b.forcePathStyle( pathStyle == null ? endpoint != null : Boolean.parseBoolean( pathStyle ) );
    this.s3 = b.build();
    this.bucket = conn.getBucket();
  }

  @Override
  public List<RemoteFiles.Found> files( String dir, Pattern match ) {
    String prefix = CloudFiles.prefix( dir );
    List<RemoteFiles.Found> out = new ArrayList<>();
    for ( ListObjectsV2Response page : s3.listObjectsV2Paginator( list( prefix ) ) ) {
      for ( S3Object o : page.contents() ) {
        String name = o.key().substring( prefix.length() );
        if ( !name.isEmpty() && match.matcher( name ).matches() ) {
          out.add( new RemoteFiles.Found( name, o.lastModified(), o.size() == null ? 0 : o.size() ) );
        }
      }
      if ( out.size() >= CloudFiles.MAX_ENTRIES ) {
        break;
      }
    }
    return out;
  }

  @Override
  public List<String> folders( String dir ) {
    String prefix = CloudFiles.prefix( dir );
    List<String> out = new ArrayList<>();
    for ( ListObjectsV2Response page : s3.listObjectsV2Paginator( list( prefix ) ) ) {
      for ( CommonPrefix p : page.commonPrefixes() ) {
        String name = p.prefix().substring( prefix.length() );
        out.add( name.endsWith( "/" ) ? name.substring( 0, name.length() - 1 ) : name );
      }
      if ( out.size() >= CloudFiles.MAX_ENTRIES ) {
        break;
      }
    }
    return out;
  }

  private ListObjectsV2Request list( String prefix ) {
    return ListObjectsV2Request.builder().bucket( bucket ).prefix( prefix ).delimiter( "/" ).build();
  }

  @Override
  public InputStream read( String key ) throws IOException {
    try {
      return s3.getObject( GetObjectRequest.builder().bucket( bucket ).key( key ).build() );
    } catch ( NoSuchKeyException e ) {
      throw new IOException( "No file " + key.substring( key.lastIndexOf( '/' ) + 1 ) + " there" );
    }
  }

  @Override
  public void write( String key, Path file, String contentType, boolean overwrite ) throws IOException {
    PutObjectRequest.Builder req = PutObjectRequest.builder().bucket( bucket ).key( key );
    if ( contentType != null ) {
      req.contentType( contentType );
    }
    if ( !overwrite ) {
      req.ifNoneMatch( "*" ); // a conditional create: the store refuses when the key exists
    }
    try {
      s3.putObject( req.build(), RequestBody.fromFile( file ) );
    } catch ( S3Exception e ) {
      if ( e.statusCode() == 412 || e.statusCode() == 409 ) {
        throw new CloudFiles.AlreadyExists( key );
      }
      if ( !overwrite && ( e.statusCode() == 501 || "NotImplemented".equals( e.awsErrorDetails() == null ? null : e.awsErrorDetails().errorCode() ) ) ) {
        // a store without conditional writes: check, then write (a narrow race; the store can't do better)
        if ( exists( key ) ) {
          throw new CloudFiles.AlreadyExists( key );
        }
        s3.putObject( req.ifNoneMatch( null ).build(), RequestBody.fromFile( file ) );
        return;
      }
      throw e;
    }
  }

  private boolean exists( String key ) {
    try {
      s3.headObject( HeadObjectRequest.builder().bucket( bucket ).key( key ).build() );
      return true;
    } catch ( NoSuchKeyException e ) {
      return false;
    } catch ( S3Exception e ) {
      if ( e.statusCode() == 404 ) {
        return false;
      }
      throw e;
    }
  }

  @Override
  public void probe( String dir ) {
    s3.listObjectsV2( ListObjectsV2Request.builder().bucket( bucket ).prefix( CloudFiles.prefix( dir ) ).delimiter( "/" ).maxKeys( 1 ).build() );
  }

  @Override
  public void close() {
    s3.close();
  }
}
