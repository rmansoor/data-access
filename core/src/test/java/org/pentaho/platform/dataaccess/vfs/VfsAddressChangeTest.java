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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.rmansoor.vfs.VfsProvider;
import io.github.rmansoor.vfs.VfsProviders;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetPermissions;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * When a connection's address changes, its secrets are entered again, in a save and in a test (CWBA-392). Runs the real
 * S3, Azure and Google providers against two stores on this machine that only note who called.
 */
public class VfsAddressChangeTest {
  private static final Map<String, String> KEYS = Map.of( "secretKey", "example-secret-key", "sessionToken", "example-session-token" );
  private static final Map<String, String> SAS = Map.of( "sasToken", "sv=2024-01-01&sig=ZXhhbXBsZQ%3D%3D" );

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  private final VfsConnectionStore.InMemory store = new VfsConnectionStore.InMemory();
  private final List<String> calls = new CopyOnWriteArrayList<>();
  private final List<HttpServer> servers = new ArrayList<>();
  private final MemoryProvider memory = new MemoryProvider();
  private VfsConnectionAdmin admin;
  /** Two addresses that differ only in their port. */
  private String here;
  private String there;

  @Before
  public void setUp() throws Exception {
    here = server( "here" );
    there = server( "there" );
    List<VfsProvider> providers = new ArrayList<>( VfsProviders.load( getClass().getClassLoader() ) );
    providers.add( memory );
    Path key = folder.getRoot().toPath().resolve( "secrets.key" );
    CloudSecrets secrets = new CloudSecrets( () -> key );
    VfsConnectionServiceImpl service = new VfsConnectionServiceImpl( store, secrets, u -> List.of( "Administrator" ), "Administrator",
      type -> providers.stream().filter( p -> p.type().equals( type ) ).findFirst(), line -> { } );
    admin = new VfsConnectionAdmin( new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true;
      }

      @Override
      public boolean canAdminister() {
        return true;
      }
    }, () -> "admin", store, secrets, service, () -> providers, List::of, List::of, line -> { } );
  }

  @After
  public void tearDown() {
    servers.forEach( s -> s.stop( 0 ) );
  }

  private String server( String name ) throws Exception {
    HttpServer s = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    s.createContext( "/", x -> {
      calls.add( name );
      x.sendResponseHeaders( 403, -1 );
      x.close();
    } );
    s.start();
    servers.add( s );
    return "http://127.0.0.1:" + s.getAddress().getPort();
  }

  /** Settings from name, value, name, value...; a null value clears one. */
  private static Map<String, String> of( String... pairs ) {
    Map<String, String> m = new HashMap<>();
    for ( int i = 0; i < pairs.length; i += 2 ) {
      m.put( pairs[ i ], pairs[ i + 1 ] );
    }
    return m;
  }

  private static VfsConnectionAdmin.Request change( Map<String, String> settings, Map<String, String> secrets ) {
    VfsConnectionAdmin.Request r = new VfsConnectionAdmin.Request();
    r.settings = settings;
    r.secrets = new HashMap<>( secrets );
    return r;
  }

  private String saved( String type, Map<String, String> settings, Map<String, String> secrets ) {
    VfsConnectionAdmin.Request r = change( settings, secrets );
    r.name = type + " " + store.get().size();
    r.type = type;
    r.container = "data";
    return admin.create( r ).id;
  }

  private String s3( String... more ) {
    Map<String, String> settings = of( "auth", "keys", "accessKey", "AKIAEXAMPLE", "region", "us-east-1" );
    settings.putAll( of( more ) );
    return saved( "s3", settings, KEYS );
  }

  private String azure( String... more ) {
    Map<String, String> settings = of( "auth", "sas", "accountName", "salesdata" );
    settings.putAll( of( more ) );
    return saved( "azure", settings, SAS );
  }

  private Map<String, String> googleKey() throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance( "RSA" );
    g.initialize( 2048 );
    String pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString( g.generateKeyPair().getPrivate().getEncoded() )
      + "\n-----END PRIVATE KEY-----\n";
    return Map.of( "serviceAccountKey", new ObjectMapper().writeValueAsString( Map.of( "type", "service_account", "project_id", "example",
      "private_key_id", "1", "private_key", pem, "client_email", "a@example.invalid", "client_id", "1", "token_uri", there + "/token" ) ) );
  }

  private static String refusedAt( Runnable r ) {
    try {
      r.run();
    } catch ( DatasetApiException e ) {
      assertEquals( 422, e.getCode().getStatus() );
      return e.getPath();
    }
    return "accepted";
  }

  private void asksOnSave( String what, String field, String id, VfsConnectionAdmin.Request r ) throws Exception {
    ObjectMapper m = new ObjectMapper();
    String before = m.writeValueAsString( store.get() );
    assertEquals( what, "secrets." + field, refusedAt( () -> admin.update( id, r ) ) );
    assertEquals( what + ": nothing is saved", before, m.writeValueAsString( store.get() ) );
  }

  private void asksOnTest( String field, String id, Map<String, String> settings, Map<String, String> again ) {
    calls.clear();
    assertEquals( "secrets." + field, refusedAt( () -> admin.test( id, change( settings, Map.of() ) ) ) );
    assertEquals( "nothing is called", List.of(), calls );
    admin.test( id, change( settings, again ) );
    assertTrue( "with the secrets entered again the new address is tried", calls.contains( "there" ) );
  }

  // ------------------------------------------------------------------------------------------------ each provider, save and test

  @Test
  public void s3AsksOnSave() throws Exception {
    String id = s3( "endpoint", here );
    asksOnSave( "another address", "secretKey", id, change( of( "endpoint", there ), Map.of() ) );
    admin.update( id, change( of( "endpoint", there ), KEYS ) );
    assertEquals( there, admin.get( id ).settings.get( "endpoint" ) );
    asksOnSave( "and back again: the saved address is what counts", "secretKey", id, change( of( "endpoint", here ), Map.of() ) );
  }

  @Test
  public void s3AsksOnTest() {
    asksOnTest( "secretKey", s3( "endpoint", here ), of( "endpoint", there ), KEYS );
  }

  @Test
  public void azureAsksOnSave() throws Exception {
    String id = azure( "endpoint", here );
    asksOnSave( "another address", "sasToken", id, change( of( "endpoint", there ), Map.of() ) );
    admin.update( id, change( of( "endpoint", there ), SAS ) );
    assertEquals( there, admin.get( id ).settings.get( "endpoint" ) );
  }

  @Test
  public void azureAsksOnTest() {
    asksOnTest( "sasToken", azure( "endpoint", here ), of( "endpoint", there ), SAS );
  }

  @Test
  public void googleAsksOnSave() throws Exception {
    Map<String, String> key = googleKey();
    String id = saved( "gcs", of( "endpoint", here ), key );
    asksOnSave( "another address", "serviceAccountKey", id, change( of( "endpoint", there ), Map.of() ) );
    asksOnSave( "Google's own", "serviceAccountKey", id, change( of( "endpoint", null ), Map.of() ) );
    admin.update( id, change( of( "endpoint", there ), key ) );
    assertEquals( there, admin.get( id ).settings.get( "endpoint" ) );
  }

  @Test
  public void googleAsksOnTest() throws Exception {
    Map<String, String> key = googleKey();
    asksOnTest( "serviceAccountKey", saved( "gcs", of( "endpoint", here ), key ), of( "endpoint", there ), key );
  }

  // ------------------------------------------------------------------------------------------------ each way an address changes

  @Test
  public void everyPartOfAnEndpointCounts() throws Exception {
    String id = s3( "endpoint", "https://s3.example.com/a" );
    for ( String other : new String[] { "https://s3.example.org/a", "http://s3.example.com/a", "https://s3.example.com:8443/a",
      "http://s3.example.com:443/a", "https://s3.example.com/b", "https://s3.example.com/a?b" } ) {
      asksOnSave( other, "secretKey", id, change( of( "endpoint", other ), Map.of() ) );
    }
    asksOnSave( "the endpoint goes", "secretKey", id, change( of( "endpoint", null ), Map.of() ) );
    asksOnSave( "an endpoint where there was none", "secretKey", s3(), change( of( "endpoint", "https://s3.example.com" ), Map.of() ) );
    asksOnSave( "a preset with its endpoint", "secretKey", id,
      change( of( "preset", "wasabi", "endpoint", "https://s3.us-east-1.wasabisys.com", "pathStyleAccess", "false" ), Map.of() ) );
  }

  @Test
  public void aBucketInTheHostNameCounts() throws Exception {
    String id = s3( "endpoint", "https://s3.example.com" );
    asksOnSave( "the bucket moves into the host name", "secretKey", id, change( of( "pathStyleAccess", "false" ), Map.of() ) );
    String hosted = s3( "endpoint", "https://s3.example.com", "pathStyleAccess", "false" );
    VfsConnectionAdmin.Request bucket = change( of(), Map.of() );
    bucket.container = "other";
    asksOnSave( "another bucket in the host name", "secretKey", hosted, bucket );
    admin.update( id, bucket );
    assertEquals( "in the path it isn't part of the address", "other", admin.get( id ).container );
  }

  @Test
  public void theStorageAccountAndTheSignInTenantCount() throws Exception {
    asksOnSave( "another account", "sasToken", azure(), change( of( "accountName", "otherdata" ), Map.of() ) );
    asksOnSave( "another account at the same endpoint", "sasToken", azure( "endpoint", here ), change( of( "accountName", "otherdata" ), Map.of() ) );
    String id = saved( "azure", of( "auth", "servicePrincipal", "accountName", "salesdata", "tenantId", "one", "clientId", "app" ),
      Map.of( "clientSecret", "example-client-secret" ) );
    asksOnSave( "another tenant", "clientSecret", id, change( of( "tenantId", "two" ), Map.of() ) );
  }

  @Test
  public void anAmazonRegionKeepsTheSecretsWithinItsPartition() throws Exception {
    String id = s3();
    admin.update( id, change( of( "region", "eu-west-1" ), Map.of() ) );
    assertEquals( "eu-west-1", admin.get( id ).settings.get( "region" ) );
    assertEquals( true, admin.get( id ).secrets.get( "secretKey" ) );
    asksOnSave( "China", "secretKey", id, change( of( "region", "cn-north-1" ), Map.of() ) );
    for ( String bad : new String[] { "x.example.com", "x/y", "x@example", "x#y", "x?y", "x:1", "x y", "x%2e" } ) {
      assertEquals( bad, "settings.region", refusedAt( () -> admin.update( id, change( of( "region", bad ), KEYS ) ) ) );
    }
  }

  @Test
  public void everySecretTheMethodUsesIsAskedForOptionalOnesToo() throws Exception {
    String id = s3( "endpoint", here );
    asksOnSave( "the session token", "sessionToken", id, change( of( "endpoint", there ), Map.of( "secretKey", "example-secret-key" ) ) );
    asksOnSave( "a secret sent as null", "secretKey", id, change( of( "endpoint", there ), of( "secretKey", null, "sessionToken", "t" ) ) );
    // one that is removed isn't kept, so it needn't be entered
    admin.update( id, change( of( "endpoint", there ), Map.of( "secretKey", "example-secret-key", "sessionToken", "" ) ) );
    assertEquals( false, admin.get( id ).secrets.get( "sessionToken" ) );
  }

  @Test
  public void theOldFieldNamesFollowTheSameRule() throws Exception {
    String id = s3( "endpoint", here, "pathStyleAccess", "false" );
    VfsConnectionAdmin.Request old = new ObjectMapper().readValue( "{\"settings\":{\"endpoint\":\"" + there
      + "\"},\"bucket\":\"data\",\"roles\":[\"Power User\"],\"allowOutput\":true}", VfsConnectionAdmin.Request.class );
    asksOnSave( "an endpoint with the old fields", "secretKey", id, old );
    asksOnSave( "the old name of the bucket", "secretKey", id, new ObjectMapper().readValue( "{\"bucket\":\"other\"}", VfsConnectionAdmin.Request.class ) );
  }

  @Test
  public void anotherTypeNeedsItsOwnSecrets() throws Exception {
    VfsConnectionAdmin.Request r = change( of( "auth", "sas", "accountName", "salesdata" ), Map.of() );
    r.type = "azure";
    asksOnSave( "another type", "sasToken", s3(), r );
  }

  @Test
  public void aTypeNotListedHereAsksForAnySettingButTheRegion() throws Exception {
    String id = saved( "mem", of( "accessKey", "AKIAEXAMPLE" ), Map.of( "secretKey", MemoryProvider.GOOD_SECRET ) );
    asksOnSave( "an unknown setting", "secretKey", id, change( of( "accessKey", "OTHER" ), Map.of() ) );
    admin.update( id, change( of( "region", "eu-west-1" ), Map.of() ) );
  }

  // ------------------------------------------------------------------------------------------------ the same address

  @Test
  public void theSameAddressKeepsTheSecretsHoweverItIsWritten() throws Exception {
    String id = s3( "endpoint", "https://s3.example.com" );
    for ( String same : new String[] { "https://s3.example.com/", "HTTPS://S3.Example.COM", "https://s3.example.com:443" } ) {
      assertEquals( same, "accepted", refusedAt( () -> admin.update( id, change( of( "endpoint", same ), Map.of() ) ) ) );
    }
    assertEquals( "accepted", refusedAt( () -> admin.update( id, change( of( "preset", "minio", "accessKey", "OTHER", "pathStyleAccess", "true" ), Map.of() ) ) ) );
    assertEquals( "accepted", refusedAt( () -> admin.update( azure(), change( of( "endpoint", "https://salesdata.blob.core.windows.net" ), Map.of() ) ) ) );
    String google = saved( "gcs", of(), googleKey() );
    assertEquals( "accepted", refusedAt( () -> admin.update( google, change( of( "endpoint", "https://storage.googleapis.com" ), Map.of() ) ) ) );
    VfsConnectionAdmin.Request bucket = change( of( "pathStyleAccess", "false" ), Map.of() );
    bucket.container = "other";
    assertEquals( "Amazon's own hosts", "accepted", refusedAt( () -> admin.update( s3(), bucket ) ) );
    assertFalse( admin.get( id ).secrets.containsValue( false ) );
  }

  @Test
  public void theSavedConnectionIsTestedWithItsSecretsAtItsAddress() {
    String id = saved( "mem", of( "accessKey", "AKIAEXAMPLE" ), Map.of( "secretKey", MemoryProvider.GOOD_SECRET ) );
    memory.objects.put( "data/a", new byte[ 0 ] );
    assertNull( admin.test( id, change( of(), Map.of() ) ) );
  }
}
