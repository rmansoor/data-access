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

package org.pentaho.platform.dataaccess.secure;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.api.engine.security.ISecureSettings;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The grants of CWBA-573: who gets a handle, which file it reaches, and which values it can open. */
public class SecureSettingsGrantsTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  /** The administrator-only folder, in memory; it records which files were touched. */
  static final class MemoryFiles implements SecureSettingsGrants.Files {
    final Map<String, String> files = new HashMap<>();
    final List<String> touched = new ArrayList<>();

    @Override
    public String read( String name ) {
      touched.add( "read " + name );
      return files.get( name );
    }

    @Override
    public void write( String name, byte[] content ) {
      touched.add( "write " + name );
      files.put( name, new String( content, StandardCharsets.UTF_8 ) );
    }

    @Override
    public boolean delete( String name ) {
      touched.add( "delete " + name );
      return files.remove( name ) != null;
    }
  }

  MemoryFiles files;
  CloudSecrets secrets;
  AtomicInteger migrations;
  SecureSettingsGrants grants;

  @Before
  public void setUp() throws Exception {
    files = new MemoryFiles();
    Path key = folder.getRoot().toPath().resolve( "secrets.key" );
    secrets = new CloudSecrets( () -> key );
    migrations = new AtomicInteger();
    grants = new SecureSettingsGrants( files, secrets, migrations::incrementAndGet );
  }

  static String connections( String id, String field, String stored ) {
    return "{\"version\":1,\"connections\":[{\"id\":\"" + id + "\",\"name\":\"n-" + id + "\",\"secrets\":{\"" + field
      + "\":\"" + stored + "\"}}]}";
  }

  ISecureSettings handle() {
    return grants.forPlugin( SecureSettingsGrants.CLOUD_STORAGE ).orElseThrow();
  }

  @Test
  public void onlyTheCloudStoragePluginGetsAHandle() {
    for ( String other : new String[] { "data-access", "studio-reporting", "Helix-Cloud-Storage", "helix-cloud-storage ",
      "", null } ) {
      assertEquals( String.valueOf( other ), Optional.empty(), grants.forPlugin( other ) );
    }
    assertEquals( 0, migrations.get() );
    assertEquals( "helix-cloud-storage", handle().pluginId() );
    assertEquals( "handing out a handle reads nothing", 0, migrations.get() );
  }

  @Test
  public void theFormerFileIsMovedOverOnceBeforeTheFirstUse() throws Exception {
    ISecureSettings h = handle();
    h.read();
    handle().read();
    h.open( "c1", "secretKey" );
    assertEquals( "the former file is moved over once, before the first use", 1, migrations.get() );
  }

  /** CWBA-573: on a fresh server the repository refuses the system while plugins load; that may not cost the plugin its handle. */
  @Test
  public void aHandleIsGivenOutWhileTheUpgradeCantRunYetAndItsUseTriesAgain() throws Exception {
    AtomicInteger tries = new AtomicInteger();
    SecureSettingsGrants starting = new SecureSettingsGrants( files, secrets, () -> {
      if ( tries.incrementAndGet() == 1 ) {
        throw new IllegalStateException( "refused: the server is starting" );
      }
    } );
    ISecureSettings h = starting.forPlugin( SecureSettingsGrants.CLOUD_STORAGE ).orElseThrow();
    assertEquals( 0, tries.get() );
    try {
      h.read();
      fail( "a use before the upgrade has run fails" );
    } catch ( IllegalStateException expected ) {
      assertEquals( 1, tries.get() );
    }
    assertEquals( Optional.empty(), h.read() );
    h.read();
    assertEquals( 2, tries.get() );
  }

  @Test
  public void aHandleReachesOnlyItsOwnFile() throws Exception {
    files.files.put( "api-connections.json", "{\"other\":true}" );
    ISecureSettings h = handle();
    assertEquals( Optional.empty(), h.read() );
    h.write( "{\"version\":1,\"connections\":[]}".getBytes( StandardCharsets.UTF_8 ) );
    assertEquals( "{\"version\":1,\"connections\":[]}", new String( h.read().orElseThrow(), StandardCharsets.UTF_8 ) );
    assertTrue( h.delete() );
    assertFalse( h.delete() );
    for ( String t : files.touched ) {
      assertTrue( t, t.endsWith( " vfs-connections.json" ) );
    }
    assertEquals( "{\"other\":true}", files.files.get( "api-connections.json" ) );
  }

  @Test
  public void aSealedValueOpensUnderItsEntryAndField() throws Exception {
    ISecureSettings h = handle();
    String sealed = h.seal( "c1", "secretKey", "s3cr3t" );
    assertNotEquals( "s3cr3t", sealed );
    assertTrue( CloudSecrets.isSealed( sealed ) );
    files.files.put( "vfs-connections.json", connections( "c1", "secretKey", sealed ) );
    assertEquals( Optional.of( "s3cr3t" ), h.open( "c1", "secretKey" ) );
    assertEquals( Optional.empty(), h.open( "c1", "accessKey" ) );
    assertEquals( Optional.empty(), h.open( "c2", "secretKey" ) );
  }

  /** CWBA-573: a locked key (two different keys) reaches the plugin marked as such, with no path and nothing of the keys. */
  @Test
  public void aLockedKeyReachesThePluginMarkedAsLocked() throws Exception {
    Path newKey = folder.getRoot().toPath().resolve( "new/secrets.key" );
    Path oldKey = folder.getRoot().toPath().resolve( "old/secrets.key" );
    java.nio.file.Files.createDirectories( newKey.getParent() );
    java.nio.file.Files.createDirectories( oldKey.getParent() );
    String sealed = new CloudSecrets( () -> oldKey ).seal( "s3cr3t", "cloud-connection/c1/secretKey" );
    new CloudSecrets( () -> newKey ).seal( "other", "x" );
    files.files.put( "vfs-connections.json", connections( "c1", "secretKey", sealed ) );
    ISecureSettings h = new SecureSettingsGrants( files, new CloudSecrets( () -> newKey, () -> oldKey ), () -> { } )
      .forPlugin( SecureSettingsGrants.CLOUD_STORAGE ).orElseThrow();
    IllegalStateException open = assertThrows( IllegalStateException.class, () -> h.open( "c1", "secretKey" ) );
    assertTrue( open.getCause() instanceof CloudSecrets.SecretKeyLocked );
    assertFalse( open.getMessage(), open.getMessage().contains( folder.getRoot().toString() ) );
    IllegalStateException seal = assertThrows( IllegalStateException.class, () -> h.seal( "c1", "secretKey", "y" ) );
    assertTrue( seal.getCause() instanceof CloudSecrets.SecretKeyLocked );
  }

  @Test
  public void storedSecretsOpenAsTheyAre() throws Exception {
    // a value the VFS connections service sealed before the move, with its binding: no one enters it again
    String before = secrets.seal( "s3cr3t", "cloud-connection/c1/secretKey" );
    files.files.put( "vfs-connections.json", connections( "c1", "secretKey", before ) );
    assertEquals( Optional.of( "s3cr3t" ), handle().open( "c1", "secretKey" ) );
  }

  @Test
  public void aHandleCantOpenValuesKeptElsewhere() throws Exception {
    // the same key and binding, but in another file: the handle never reads it
    String elsewhere = secrets.seal( "api-secret", "cloud-connection/c9/secretKey" );
    files.files.put( "api-connections.json", connections( "c9", "secretKey", elsewhere ) );
    files.files.put( "vfs-connections.json", connections( "c1", "secretKey", handle().seal( "c1", "secretKey", "x" ) ) );
    assertEquals( Optional.empty(), handle().open( "c9", "secretKey" ) );
    assertFalse( files.touched.contains( "read api-connections.json" ) );
  }

  @Test
  public void aValueMovedToAnotherEntryOrFieldDoesntOpen() throws Exception {
    String sealed = handle().seal( "c1", "secretKey", "s3cr3t" );
    for ( String[] moved : new String[][] { { "c2", "secretKey" }, { "c1", "accessKey" } } ) {
      files.files.put( "vfs-connections.json", connections( moved[ 0 ], moved[ 1 ], sealed ) );
      IllegalStateException e = assertThrows( IllegalStateException.class, () -> handle().open( moved[ 0 ], moved[ 1 ] ) );
      assertFalse( e.getMessage(), String.valueOf( e.getMessage() ).contains( "s3cr3t" ) );
    }
    // a value not sealed at all (edited by hand) is refused, never handed back as it is
    files.files.put( "vfs-connections.json", connections( "c1", "secretKey", "plain-text" ) );
    assertThrows( IllegalStateException.class, () -> handle().open( "c1", "secretKey" ) );
  }

  @Test
  public void anotherServersKeyDoesntOpen() throws Exception {
    Path other = folder.getRoot().toPath().resolve( "another-server.key" );
    String foreign = new CloudSecrets( () -> other ).seal( "s3cr3t", "cloud-connection/c1/secretKey" );
    files.files.put( "vfs-connections.json", connections( "c1", "secretKey", foreign ) );
    IllegalStateException e = assertThrows( IllegalStateException.class, () -> handle().open( "c1", "secretKey" ) );
    assertFalse( String.valueOf( e.getMessage() ).contains( "s3cr3t" ) );
  }

  @Test
  public void sealingNeedsAnEntryAndAField() {
    assertThrows( IllegalArgumentException.class, () -> handle().seal( "", "secretKey", "x" ) );
    assertThrows( IllegalArgumentException.class, () -> handle().seal( "c1", null, "x" ) );
  }

  @Test
  public void theCloudStoragePluginStillOpensSecretsSealedWithTheKeyInItsOldPlace() throws Exception {
    // CWBA-755: a server from before kept the key in system/data-access; the handle reads through the same CloudSecrets
    Path oldKey = folder.getRoot().toPath().resolve( "data-access/secrets.key" );
    Path newKey = folder.getRoot().toPath().resolve( "helix-data/secrets.key" );
    java.nio.file.Files.createDirectories( oldKey.getParent() );
    String sealed = new CloudSecrets( () -> oldKey ).seal( "s3cr3t", "cloud-connection/c1/secretKey" );
    files.files.put( "vfs-connections.json", connections( "c1", "secretKey", sealed ) );
    grants = new SecureSettingsGrants( files, new CloudSecrets( () -> newKey, () -> oldKey ), migrations::incrementAndGet );
    assertEquals( Optional.of( "s3cr3t" ), handle().open( "c1", "secretKey" ) );
    java.nio.file.Files.delete( oldKey ); // the plugin's folder is replaced
    grants = new SecureSettingsGrants( files, new CloudSecrets( () -> newKey, () -> oldKey ), migrations::incrementAndGet );
    assertEquals( Optional.of( "s3cr3t" ), handle().open( "c1", "secretKey" ) );
  }
}
