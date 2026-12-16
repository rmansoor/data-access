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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsOutputCheck;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnections;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-392: the upgrade from today's store. {@code cwba-367-cloud-connections.json} is the file the cloud connections
 * (CWBA-367) write today, made by that code with a key of its own ({@code cwba-367-secrets.key}). The upgrade keeps ids,
 * sharing and secrets, and the connections keep working with the same key.
 */
public class VfsUpgradeTest {

  private static final String SALES_ID = "6d1c1c5e-7a54-4b7e-9d0e-0a4a5d3b9c11";
  private static final String ARCHIVE_ID = "0f9e7c3a-2b1d-4c8e-8a6f-5e4d3c2b1a00";
  private static final String SECRET_KEY = "wJalrXUtnFEMI-K7MDENG-bPxRfiCYEXAMPLEKEY";
  private static final String SESSION_TOKEN = "FwoGZXIvYXdzEXAMPLETOKEN-0123456789";
  private static final String SHARED_KEY = "Zm9vYmFyLWFjY291bnQta2V5LWV4YW1wbGU9PQ-SHAREDKEY";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  private final ObjectMapper mapper = new ObjectMapper();
  private final AtomicReference<String> document = new AtomicReference<>();
  private final AtomicInteger writes = new AtomicInteger();
  private final Map<String, List<String>> roles = new HashMap<>();
  private CloudConnections.InMemory former;
  private String formerJson;
  private VfsConnectionStore.InRepository store;
  private final MemoryProvider s3 = new MemoryProvider( "s3", false );
  private final MemoryProvider azure = new MemoryProvider( "azure", false );
  private VfsConnectionServiceImpl service;

  private String resource( String name ) throws IOException {
    try ( InputStream in = getClass().getResourceAsStream( name ) ) {
      assertNotNull( name, in );
      return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
    }
  }

  @Before
  public void setUp() throws Exception {
    formerJson = resource( "cwba-367-cloud-connections.json" );
    former = new CloudConnections.InMemory();
    former.set( mapper.readValue( formerJson, new TypeReference<List<CloudConnection>>() {
    } ) );
    store = new VfsConnectionStore.InRepository( new VfsConnectionStore.Document() {
      @Override
      public String read() {
        return document.get();
      }

      @Override
      public void write( byte[] json ) {
        writes.incrementAndGet();
        document.set( new String( json, StandardCharsets.UTF_8 ) );
      }
    }, former, () -> "Administrator" );
    Path key = folder.getRoot().toPath().resolve( "secrets.key" ); // the key today's server has
    Files.writeString( key, resource( "cwba-367-secrets.key" ) );
    roles.put( "admin", List.of( "Administrator" ) );
    roles.put( "suzy", List.of( "Business Analyst" ) );
    roles.put( "tiffany", List.of( "Power User" ) );
    roles.put( "olga", List.of( "Report Author" ) );
    roles.put( "kim", List.of( "Authenticated" ) );
    service = new VfsConnectionServiceImpl( store, new CloudSecrets( () -> key ), u -> roles.getOrDefault( u, List.of() ), "Administrator",
      type -> "s3".equals( type ) ? Optional.of( s3 ) : "azure".equals( type ) ? Optional.of( azure ) : Optional.empty(), line -> { } );
  }

  private VfsConnectionRecord migrated( String id ) {
    return store.byId( id ).orElseThrow( () -> new AssertionError( "no connection " + id ) );
  }

  @Test
  public void everyConnectionComesOverWithItsIdNameTypeSettingsRootAndStamps() {
    assertEquals( 2, store.get().size() );
    VfsConnectionRecord sales = migrated( SALES_ID );
    assertEquals( "Sales bucket", sales.getName() );
    assertEquals( "s3", sales.getType() );
    assertEquals( Map.of( "auth", "keys", "accessKey", "AKIAEXAMPLE", "region", "us-east-1" ), sales.getSettings() );
    assertEquals( "data", sales.getContainer() );
    assertEquals( "exports", sales.getPrefix() );
    assertEquals( "admin", sales.getCreatedBy() );
    assertEquals( "2026-12-01T10:00:00Z", sales.getCreated() );
    assertEquals( "admin", sales.getChangedBy() );
    assertEquals( "2026-12-10T09:30:00Z", sales.getChanged() );
    VfsConnectionRecord archive = migrated( ARCHIVE_ID );
    assertEquals( "Archive", archive.getName() );
    assertEquals( "azure", archive.getType() );
    assertEquals( "archive", archive.getContainer() );
    assertNull( archive.getPrefix() );
  }

  @Test
  public void sharingKeepsItsMeaning() {
    // Sales was shared with two roles and a user, with scheduled output allowed: they could read and send output.
    // Administrators could use every connection, so they could send output too.
    Map<String, Set<String>> sales = shares( migrated( SALES_ID ) );
    assertEquals( Set.of( "READ", "SCHEDULED_OUTPUT" ), sales.get( "role:Business Analyst" ) );
    assertEquals( Set.of( "READ", "SCHEDULED_OUTPUT" ), sales.get( "role:Report Author" ) );
    assertEquals( Set.of( "READ", "SCHEDULED_OUTPUT" ), sales.get( "user:tiffany" ) );
    assertEquals( Set.of( "SCHEDULED_OUTPUT" ), sales.get( "role:Administrator" ) );
    assertEquals( 4, sales.size() );
    // Archive: one user, no output
    assertEquals( Map.of( "user:suzy", Set.of( "READ" ) ), shares( migrated( ARCHIVE_ID ) ) );
    // and nobody was given WRITE, which is new
    for ( VfsConnectionRecord r : store.get() ) {
      for ( VfsConnectionRecord.Share s : r.getShares() ) {
        assertFalse( s.getAccess().contains( "WRITE" ) );
      }
    }
  }

  private static Map<String, Set<String>> shares( VfsConnectionRecord r ) {
    Map<String, Set<String>> out = new HashMap<>();
    for ( VfsConnectionRecord.Share s : r.getShares() ) {
      out.put( s.getKind() + ":" + s.getName(), Set.copyOf( s.getAccess() ) );
    }
    return out;
  }

  @Test
  public void secretsComeOverEncryptedByteForByteAndNeverInClear() {
    List<CloudConnection> old = former.get();
    assertEquals( old.get( 0 ).getSecrets(), migrated( SALES_ID ).getSecrets() );
    assertEquals( old.get( 1 ).getSecrets(), migrated( ARCHIVE_ID ).getSecrets() );
    store.get();
    String written = document.get();
    assertNotNull( written );
    for ( String clear : List.of( SECRET_KEY, SESSION_TOKEN, SHARED_KEY ) ) {
      assertFalse( "the new file holds " + clear, written.contains( clear ) );
    }
    assertTrue( written.contains( "aesgcm1:" ) );
  }

  @Test
  public void theMigratedConnectionsWorkWithTodaysKeyAndTheSecretsReachTheProviderIntact() throws Exception {
    s3.objects.put( "data/exports/sales/q1.csv", "x".getBytes( StandardCharsets.UTF_8 ) );
    assertEquals( 1, service.list( "tiffany", SALES_ID, "sales", null, 0, null ).entries().size() ); // tiffany: a user share
    assertEquals( Map.of( "secretKey", SECRET_KEY, "sessionToken", SESSION_TOKEN ), s3.lastSecrets );
    assertEquals( "keys", s3.lastConnection.authMethod() );
    assertEquals( "data", s3.lastConnection.container() );
    assertEquals( "exports", s3.lastConnection.prefix().toString() );
    assertEquals( Map.of( "accessKey", "AKIAEXAMPLE", "region", "us-east-1" ), s3.lastConnection.settings() );
    service.list( "suzy", ARCHIVE_ID, "", null, 0, null );
    assertEquals( Map.of( "sharedKey", SHARED_KEY ), azure.lastSecrets );
  }

  @Test
  public void whoCouldUseAConnectionBeforeCanStillUseIt_andNoOneElse() throws Exception {
    assertEquals( Set.of( VfsAccess.READ, VfsAccess.SCHEDULED_OUTPUT ), service.accessOf( "suzy", SALES_ID ) );
    assertEquals( Set.of( VfsAccess.READ, VfsAccess.SCHEDULED_OUTPUT ), service.accessOf( "olga", SALES_ID ) );
    assertEquals( Set.of( VfsAccess.READ, VfsAccess.SCHEDULED_OUTPUT ), service.accessOf( "tiffany", SALES_ID ) );
    assertEquals( "administrators read everything and could send output to Sales", Set.of( VfsAccess.READ, VfsAccess.SCHEDULED_OUTPUT ),
      service.accessOf( "admin", SALES_ID ) );
    assertEquals( Set.of(), service.accessOf( "kim", SALES_ID ) );
    assertEquals( Set.of( VfsAccess.READ ), service.accessOf( "suzy", ARCHIVE_ID ) );
    assertEquals( Set.of( VfsAccess.READ ), service.accessOf( "admin", ARCHIVE_ID ) );
    assertEquals( "Archive didn't allow output, for anyone", VfsOutputCheck.OUTPUT_NOT_ALLOWED, service.checkOutput( "admin", ARCHIVE_ID, "" ) );
    assertEquals( VfsOutputCheck.OUTPUT_NOT_ALLOWED, service.checkOutput( "suzy", ARCHIVE_ID, "" ) );
    assertEquals( VfsOutputCheck.OK, service.checkOutput( "olga", SALES_ID, "reports" ) );
    assertEquals( VfsOutputCheck.OK, service.checkOutput( "admin", SALES_ID, "reports" ) );
    try {
      service.list( "kim", SALES_ID, "", null, 0, null );
      fail();
    } catch ( VfsConnectionException e ) {
      assertEquals( VfsConnectionException.Kind.FORBIDDEN, e.getKind() );
    }
  }

  @Test
  public void theUpgradeHappensOnceAndLeavesTheFormerFileAsItWas() throws Exception {
    assertNull( "nothing is written before the first read", document.get() );
    store.get();
    assertEquals( 1, writes.get() );
    String first = document.get();
    store.get();
    store.get();
    assertEquals( "moved once", 1, writes.get() );
    assertEquals( first, document.get() );
    assertEquals( "the former file is untouched", mapper.readTree( formerJson ), mapper.readTree( mapper.writeValueAsString( former.get() ) ) );
    assertEquals( 2, former.get().size() );
    // a connection added to the former store after the upgrade isn't brought over a second time
    former.set( List.of() );
    assertEquals( 2, store.get().size() );
  }

  @Test
  public void changesAfterTheUpgradeAreKeptInTheNewFileOnly() throws Exception {
    List<VfsConnectionRecord> all = store.get();
    all.removeIf( r -> r.getId().equals( ARCHIVE_ID ) );
    store.set( all );
    assertEquals( 1, store.get().size() );
    assertEquals( "the former store still lists both", 2, former.get().size() );
  }

  @Test
  public void anEmptyFormerStoreWritesNothing() {
    former.set( List.of() );
    assertEquals( 0, store.get().size() );
    assertEquals( 0, writes.get() );
    assertNull( document.get() );
  }

  @Test
  public void aNewFileThatListsNoConnectionsIsNotUpgradedAgain() {
    document.set( "{\"version\":1,\"connections\":[]}" );
    assertEquals( "an administrator deleted them all", 0, store.get().size() );
    assertEquals( 0, writes.get() );
  }

  @Test
  public void aSecretIsNeverSavedUnencrypted() {
    VfsConnectionRecord r = migrated( SALES_ID );
    r.setSecrets( Map.of( "secretKey", "plain-text-secret" ) );
    try {
      store.set( List.of( r ) );
      fail( "a plain secret must not be saved" );
    } catch ( IllegalStateException e ) {
      assertFalse( e.getMessage(), e.getMessage().contains( "plain-text-secret" ) );
    }
  }
}
