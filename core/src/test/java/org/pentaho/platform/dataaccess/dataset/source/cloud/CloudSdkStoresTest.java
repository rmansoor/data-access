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

import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.common.StorageSharedKeyCredential;
import org.junit.Assume;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * CWBA-376: the vendor SDK adapters against real stores: MinIO for S3 (and the S3-compatible path) and Azurite for
 * Azure. Each part is skipped when its emulator isn't running (CLOUD_MINIO / CLOUD_AZURITE, or the defaults below).
 */
public class CloudSdkStoresTest {
  static final String MINIO = env( "CLOUD_MINIO", "http://127.0.0.1:9310" );
  static final String MINIO_USER = env( "CLOUD_MINIO_USER", "cc367admin" );
  static final String MINIO_PASS = env( "CLOUD_MINIO_PASS", "cc367-throwaway-pass" );
  static final String AZURITE = env( "CLOUD_AZURITE", "http://127.0.0.1:10000/devstoreaccount1" );
  /** Azurite's documented development account key: public, works only against the emulator. */
  static final String AZURITE_KEY = "Eby8vdM02xNOcqFlqUwJPLlmEtlCDXJ1OUzFT50uSRZ6IFsuFq2UVErCz4I6tq/K1SZFPTOtr/KBHBeksoGMGw==";

  private static String env( String name, String dflt ) {
    String v = System.getenv( name );
    return v == null || v.isBlank() ? dflt : v;
  }

  private static boolean up( String url ) {
    try {
      HttpURLConnection c = (HttpURLConnection) URI.create( url ).toURL().openConnection();
      c.setConnectTimeout( 1000 );
      c.setReadTimeout( 2000 );
      return c.getResponseCode() > 0;
    } catch ( IOException e ) {
      return false;
    }
  }

  private static CloudFiles.Opened opened( CloudConnection c, Map<String, String> secrets ) {
    c.setId( UUID.randomUUID().toString() );
    c.setChanged( String.valueOf( System.nanoTime() ) );
    return new CloudFiles.Opened( c, secrets );
  }

  /** Lists, reads, writes without and with overwrite, and keeps to the root, through {@link CloudFiles.Sdk}. */
  private static void exercise( CloudFiles files, CloudFiles.Opened c ) throws Exception {
    files.test( c );
    Path tmp = Files.createTempFile( "cloud", ".csv" );
    try {
      Files.writeString( tmp, "region,amount\nEast,1\n" );
      String name = "out-" + UUID.randomUUID() + ".csv";
      CloudFiles.Written w = files.write( c, "reports/daily", name, tmp, "text/csv", false );
      assertTrue( w.key, w.key.endsWith( "/reports/daily/" + name ) );
      assertEquals( Files.size( tmp ), w.size );
      // a second write of the same name is refused unless overwriting
      assertThrows( CloudFiles.AlreadyExists.class, () -> files.write( c, "reports/daily", name, tmp, "text/csv", false ) );
      Files.writeString( tmp, "region,amount\nWest,2\n" );
      files.write( c, "reports/daily", name, tmp, "text/csv", true );
      try ( InputStream in = files.open( c, "reports/daily", name ) ) {
        assertEquals( "region,amount\nWest,2\n", new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
      }
      assertTrue( files.folders( c, "" ).contains( "reports" ) );
      assertEquals( List.of( "daily" ), files.folders( c, "reports" ) );
      List<RemoteFiles.Found> found = files.list( c, "reports/daily", "out-*.csv" );
      assertTrue( found.stream().anyMatch( f -> f.name.equals( name ) ) );
      assertTrue( files.list( c, "reports/daily", "*.pdf" ).stream().noneMatch( f -> f.name.equals( name ) ) );
      // nothing outside the root: the paths are checked before any request
      assertThrows( IOException.class, () -> files.open( c, "../outside", "x.csv" ) );
      assertThrows( IOException.class, () -> files.write( c, "reports", "../x.csv", tmp, null, true ) );
    } finally {
      Files.deleteIfExists( tmp );
    }
  }

  @Test
  public void s3CompatibleThroughTheAwsSdk() throws Exception {
    Assume.assumeTrue( "MinIO isn't running at " + MINIO, up( MINIO + "/minio/health/live" ) );
    String bucket = "cwba376-" + Long.toHexString( System.nanoTime() );
    try ( S3Client admin = S3Client.builder().endpointOverride( URI.create( MINIO ) ).region( Region.US_EAST_1 ).forcePathStyle( true )
      .credentialsProvider( StaticCredentialsProvider.create( AwsBasicCredentials.create( MINIO_USER, MINIO_PASS ) ) ).build() ) {
      admin.createBucket( b -> b.bucket( bucket ) );
      CloudConnection c = new CloudConnection();
      c.setType( "s3" );
      c.setBucket( bucket );
      c.setPrefix( "exports" );
      c.getSettings().put( "auth", "keys" );
      c.getSettings().put( "preset", "minio" );
      c.getSettings().put( "accessKey", MINIO_USER );
      c.getSettings().put( "endpoint", MINIO );
      CloudFiles files = new CloudFiles.Sdk();
      exercise( files, opened( c, Map.of( "secretKey", MINIO_PASS ) ) );
      // nothing was written outside the prefix
      assertTrue( admin.listObjectsV2( b -> b.bucket( bucket ) ).contents().stream().allMatch( o -> o.key().startsWith( "exports/" ) ) );
      // a wrong secret fails without saying it
      IOException e = assertThrows( IOException.class, () -> files.test( opened( c, Map.of( "secretKey", "wrong-secret-value" ) ) ) );
      assertFalse( e.getMessage(), e.getMessage().contains( "wrong-secret-value" ) );
      admin.listObjectsV2( b -> b.bucket( bucket ) ).contents().forEach( o -> admin.deleteObject( d -> d.bucket( bucket ).key( o.key() ) ) );
      admin.deleteBucket( b -> b.bucket( bucket ) );
    }
  }

  @Test
  public void azureThroughTheBlobSdk() throws Exception {
    Assume.assumeTrue( "Azurite isn't running at " + AZURITE, up( AZURITE + "?comp=list" ) );
    String container = "cwba376-" + Long.toHexString( System.nanoTime() );
    BlobContainerClient admin = new BlobServiceClientBuilder().endpoint( AZURITE )
      .credential( new StorageSharedKeyCredential( "devstoreaccount1", AZURITE_KEY ) ).buildClient().getBlobContainerClient( container );
    admin.create();
    try {
      CloudConnection c = new CloudConnection();
      c.setType( "azure" );
      c.setBucket( container );
      c.setPrefix( "exports" );
      c.getSettings().put( "auth", "sharedKey" );
      c.getSettings().put( "accountName", "devstoreaccount1" );
      c.getSettings().put( "endpoint", AZURITE );
      CloudFiles files = new CloudFiles.Sdk();
      exercise( files, opened( c, Map.of( "sharedKey", AZURITE_KEY ) ) );
      admin.listBlobs().forEach( b -> assertTrue( b.getName(), b.getName().startsWith( "exports/" ) ) );
    } finally {
      admin.delete();
    }
  }

  @Test
  public void googleTakesOnlyAServiceAccountKey() {
    // an "external account" file would let the SDK fetch an address or run a command on the server
    String external = "{\"type\":\"external_account\",\"audience\":\"x\",\"subject_token_type\":\"x\",\"token_url\":\"https://sts.example/token\","
      + "\"credential_source\":{\"executable\":{\"command\":\"/bin/echo hi\"}}}";
    CloudConnection c = new CloudConnection();
    c.setType( "gcs" );
    c.setBucket( "b" );
    IOException e = assertThrows( IOException.class, () -> new CloudFiles.Sdk().test( opened( c, Map.of( "serviceAccountKey", external ) ) ) );
    assertTrue( e.getMessage(), e.getMessage().contains( "isn't a Google service account key" ) );
  }
}
