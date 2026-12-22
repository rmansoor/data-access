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
import org.pentaho.platform.dataaccess.vfs.VfsConnectionStore.InRepository.Migration;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnections;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-392: the upgrade from the former store; since CWBA-573 also run on its own when data-access starts
 * ({@link VfsConnectionStore.InRepository#migrate}), for the cloud storage plugin, which doesn't read the former file. {@code cwba-367-cloud-connections.json} is the file the cloud connections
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
  /** The bytes of each write, as written. */
  private final List<byte[]> written = new java.util.ArrayList<>();
  private final AtomicInteger writes = new AtomicInteger();
  private CloudConnections.InMemory former;
  private String formerJson;
  private VfsConnectionStore.InRepository store;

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
        written.add( json.clone() );
        document.set( new String( json, StandardCharsets.UTF_8 ) );
      }
    }, former, () -> "Administrator" );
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

  // ------------------------------------------------------------------------------------------------
  // CWBA-573: the start-up step

  @Test
  public void theStartUpStepMovesTheConnectionsOnceAndASecondRunChangesNothing() throws Exception {
    assertEquals( Migration.MOVED, store.migrate() );
    assertEquals( 1, writes.get() );
    byte[] first = written.get( 0 ).clone();
    String formerBefore = mapper.writeValueAsString( former.get() );

    assertEquals( Migration.ALREADY_THERE, store.migrate() );
    assertEquals( "the second run writes nothing", 1, writes.get() );
    assertTrue( "the file is the same, byte for byte", Arrays.equals( first, document.get().getBytes( StandardCharsets.UTF_8 ) ) );
    assertEquals( "the former file is untouched", formerBefore, mapper.writeValueAsString( former.get() ) );
    assertEquals( mapper.readTree( formerJson ), mapper.readTree( formerBefore ) );
    // and reading afterwards finds the same connections, without moving them again
    assertEquals( 2, store.get().size() );
    assertEquals( 1, writes.get() );
  }

  @Test
  public void theStartUpStepWritesWhatTheFirstReadWouldHaveWritten() throws Exception {
    store.migrate();
    byte[] byStartUp = written.get( 0 );
    document.set( null );
    written.clear();
    store.get();
    assertTrue( Arrays.equals( byStartUp, written.get( 0 ) ) );
    // ids kept, secrets byte for byte
    List<CloudConnection> old = former.get();
    assertEquals( old.get( 0 ).getId(), store.get().get( 0 ).getId() );
    assertEquals( old.get( 0 ).getSecrets(), store.get().get( 0 ).getSecrets() );
    assertEquals( old.get( 1 ).getSecrets(), store.get().get( 1 ).getSecrets() );
  }

  @Test
  public void theStartUpStepLeavesAnExistingFileAlone() {
    document.set( "{\"version\":1,\"connections\":[]}" );
    assertEquals( Migration.ALREADY_THERE, store.migrate() );
    assertEquals( 0, writes.get() );
    assertEquals( "{\"version\":1,\"connections\":[]}", document.get() );
  }

  @Test
  public void theStartUpStepWithoutFormerConnectionsWritesNothing() {
    former.set( List.of() );
    assertEquals( Migration.NOTHING_TO_MOVE, store.migrate() );
    assertEquals( Migration.NOTHING_TO_MOVE, store.migrate() );
    assertEquals( 0, writes.get() );
    assertNull( document.get() );
  }

  @Test
  public void aFormerFileThatCantBeTrustedIsLeftAsItIsAndNothingIsWritten() {
    CloudConnections.Store untrusted = new CloudConnections.Store() {
      @Override
      public List<CloudConnection> get() {
        throw new CloudConnections.Untrusted( "The former file isn't administrator-only", null );
      }

      @Override
      public void set( List<CloudConnection> connections ) {
        fail( "the former file is never changed" );
      }
    };
    VfsConnectionStore.InRepository s = new VfsConnectionStore.InRepository( new VfsConnectionStore.Document() {
      @Override
      public String read() {
        return null;
      }

      @Override
      public void write( byte[] json ) {
        fail( "nothing is written" );
      }
    }, untrusted, () -> "Administrator" );
    assertEquals( Migration.UNTRUSTED, s.migrate() );
    assertEquals( Migration.UNTRUSTED, s.migrate() );
  }

  @Test
  public void aNewFileThatCantBeTrustedIsLeftAsItIs() {
    VfsConnectionStore.InRepository s = new VfsConnectionStore.InRepository( new VfsConnectionStore.Document() {
      @Override
      public String read() {
        throw new VfsConnectionStore.Untrusted( "vfs-connections.json isn't administrator-only", null );
      }

      @Override
      public void write( byte[] json ) {
        fail( "nothing is written" );
      }
    }, former, () -> "Administrator" );
    assertEquals( Migration.UNTRUSTED, s.migrate() );
    assertEquals( 2, former.get().size() );
  }
}
