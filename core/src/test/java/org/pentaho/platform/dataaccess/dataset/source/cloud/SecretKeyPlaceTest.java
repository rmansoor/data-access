/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source.cloud;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.dataset.LogCapture;
import org.pentaho.platform.dataaccess.dataset.source.SecretKeyMove;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** CWBA-755: the key for stored secrets moves out of the plugin's folder; no secret is ever orphaned. */
public class SecretKeyPlaceTest {
  private static final String CONTEXT = "cloud-connection/c1/secretKey";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Path oldKey;
  private Path newKey;

  @Before
  public void setUp() {
    oldKey = folder.getRoot().toPath().resolve( "system/data-access/secrets.key" );
    newKey = folder.getRoot().toPath().resolve( "system/helix-data/secrets.key" );
  }

  private CloudSecrets secrets() {
    return new CloudSecrets( () -> newKey, () -> oldKey );
  }

  /** A secret sealed by a server from before, with its key in the old place. */
  private String sealedTheOldWay() throws Exception {
    Files.createDirectories( oldKey.getParent() );
    return new CloudSecrets( () -> oldKey ).seal( "s3cr3t", CONTEXT );
  }

  private boolean posix() {
    return folder.getRoot().toPath().getFileSystem().supportedFileAttributeViews().contains( "posix" );
  }

  @Test
  public void aNewServerMakesItsKeyOnlyInTheNewPlace() throws Exception {
    CloudSecrets s = secrets();
    assertThrows( "reading makes no key", CloudSecrets.Unreadable.class, () -> s.unseal( CloudSecrets.PREFIX + "AAAAAAAAAAAAAAAAAAAAAAAA", CONTEXT ) );
    assertFalse( Files.exists( newKey ) );
    String sealed = s.seal( "x", CONTEXT );
    assertTrue( Files.exists( newKey ) );
    assertFalse( Files.exists( oldKey ) );
    assertEquals( "x", secrets().unseal( sealed, CONTEXT ) );
    if ( posix() ) {
      assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( newKey ) ) );
    }
  }

  @Test
  public void anUpgradedServersKeyIsCopiedOnceAndKept() throws Exception {
    String sealed = sealedTheOldWay();
    byte[] before = Files.readAllBytes( oldKey );
    assertEquals( "s3cr3t", secrets().unseal( sealed, CONTEXT ) );
    assertTrue( Files.exists( newKey ) );
    assertTrue( "the old key is never deleted", Files.exists( oldKey ) );
    assertEquals( new String( before ).trim(), Files.readString( newKey ).trim() );
    if ( posix() ) {
      assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( newKey ) ) );
    }
    // the plugin's folder is replaced: the old key is gone, the secret still opens
    Files.delete( oldKey );
    assertEquals( "s3cr3t", secrets().unseal( sealed, CONTEXT ) );
  }

  @Test
  public void aKeyNobodyUsedSurvivesTwoUpgradesThroughTheCopyAtStart() throws Exception {
    String sealed = sealedTheOldWay();
    new SecretKeyMove( () -> oldKey, () -> newKey ).start();
    assertTrue( Files.exists( newKey ) );
    assertTrue( Files.exists( oldKey ) );
    Files.delete( oldKey ); // the next upgrade replaces the plugin's folder
    assertEquals( "s3cr3t", secrets().unseal( sealed, CONTEXT ) );
  }

  @Test
  public void differentKeysLockStoredSecretsAndNameOnlyTheFiles() throws Exception {
    String sealed = sealedTheOldWay();
    Files.createDirectories( newKey.getParent() );
    new CloudSecrets( () -> newKey ).seal( "other", CONTEXT ); // a different key in the new place
    String oldText = Files.readString( oldKey ).trim();
    String newText = Files.readString( newKey ).trim();
    try ( LogCapture log = new LogCapture( CloudSecrets.class.getName() ) ) {
      CloudSecrets s = secrets();
      CloudSecrets.Unreadable read = assertThrows( CloudSecrets.Unreadable.class, () -> s.unseal( sealed, CONTEXT ) );
      CloudSecrets.Unreadable write = assertThrows( CloudSecrets.Unreadable.class, () -> s.seal( "y", CONTEXT ) );
      assertTrue( "marked as locked, for the plugins", read.getCause() instanceof CloudSecrets.SecretKeyLocked );
      assertTrue( write.getCause() instanceof CloudSecrets.SecretKeyLocked );
      new SecretKeyMove( () -> oldKey, () -> newKey ).start();
      assertEquals( "neither key is replaced", oldText, Files.readString( oldKey ).trim() );
      assertEquals( newText, Files.readString( newKey ).trim() );
      List<String> lines = log.lines();
      assertTrue( lines.toString(), lines.stream().anyMatch( l -> l.startsWith( "ERROR" ) && l.contains( oldKey.toString() )
        && l.contains( newKey.toString() ) && l.contains( "saved connections open" ) ) );
      for ( String text : new String[] { read.getMessage(), write.getMessage(), String.join( "\n", lines ) } ) {
        assertFalse( "no key in messages", text.contains( oldText ) || text.contains( newText ) );
        assertFalse( "no part of a key either", text.contains( oldText.substring( 0, 12 ) ) || text.contains( newText.substring( 0, 12 ) ) );
      }
      assertFalse( "the client isn't told where the server keeps its files", read.getMessage().contains( folder.getRoot().toString() ) );
    }
    // the administrator keeps the right one: the one with which the saved connection opens
    Files.copy( oldKey, newKey, java.nio.file.StandardCopyOption.REPLACE_EXISTING );
    Files.delete( oldKey );
    assertEquals( "s3cr3t", secrets().unseal( sealed, CONTEXT ) );
  }

  @Test
  public void equalKeysInBothPlacesAreFine() throws Exception {
    String sealed = sealedTheOldWay();
    Files.createDirectories( newKey.getParent() );
    Files.copy( oldKey, newKey );
    assertEquals( "s3cr3t", secrets().unseal( sealed, CONTEXT ) );
  }

  @Test
  public void aNewPlaceThatCantBeWrittenFallsBackWithoutMakingAKey() throws Exception {
    if ( !posix() ) {
      return;
    }
    String sealed = sealedTheOldWay();
    Files.createDirectories( newKey.getParent() );
    Files.setPosixFilePermissions( newKey.getParent(), PosixFilePermissions.fromString( "r-x------" ) );
    try {
      CloudSecrets s = secrets();
      assertEquals( "s3cr3t", s.unseal( sealed, CONTEXT ) );
      assertEquals( "s3cr3t", s.unseal( s.seal( "s3cr3t", CONTEXT ), CONTEXT ) );
      assertFalse( Files.exists( newKey ) );
    } finally {
      Files.setPosixFilePermissions( newKey.getParent(), PosixFilePermissions.fromString( "rwx------" ) );
    }
    assertEquals( "the old key is still the one", "s3cr3t", secrets().unseal( sealed, CONTEXT ) );
  }

  @Test
  public void theKeyFileSetByPropertyIsTheOnlyOne() throws Exception {
    String sealed = sealedTheOldWay();
    Path set = folder.getRoot().toPath().resolve( "elsewhere/secrets.key" );
    CloudSecrets s = new CloudSecrets( () -> set, () -> null ); // what SourceAdapters gives with the property set
    assertThrows( CloudSecrets.Unreadable.class, () -> s.unseal( sealed, CONTEXT ) );
    assertFalse( Files.exists( set ) );
  }

  @Test
  public void aLinkInTheOldPlaceIsntCopied() throws Exception {
    Path elsewhere = folder.getRoot().toPath().resolve( "elsewhere.key" );
    new CloudSecrets( () -> elsewhere ).seal( "x", CONTEXT );
    Files.createDirectories( oldKey.getParent() );
    Files.createSymbolicLink( oldKey, elsewhere );
    assertFalse( CloudSecrets.copyOldKey( oldKey, newKey ) );
    assertFalse( Files.exists( newKey ) );
  }

  private String perms( Path p ) throws Exception {
    return PosixFilePermissions.toString( Files.getPosixFilePermissions( p ) );
  }

  @Test
  public void aNewKeysFolderIsOwnerOnly() throws Exception {
    org.junit.Assume.assumeTrue( posix() );
    secrets().seal( "x", CONTEXT );
    assertEquals( "rw-------", perms( newKey ) );
    assertEquals( "rwx------", perms( newKey.getParent() ) );
  }

  @Test
  public void aCopiedKeysFolderIsOwnerOnly() throws Exception {
    org.junit.Assume.assumeTrue( posix() );
    sealedTheOldWay();
    new SecretKeyMove( () -> oldKey, () -> newKey ).start();
    assertEquals( "rw-------", perms( newKey ) );
    assertEquals( "rwx------", perms( newKey.getParent() ) );
  }

  @Test
  public void startTightensExistingKeysWithoutChangingThem() throws Exception {
    org.junit.Assume.assumeTrue( posix() );
    sealedTheOldWay();
    Files.createDirectories( newKey.getParent() );
    Files.copy( oldKey, newKey );
    byte[] newBefore = Files.readAllBytes( newKey );
    byte[] oldBefore = Files.readAllBytes( oldKey );
    Files.setPosixFilePermissions( newKey, PosixFilePermissions.fromString( "rw-r--r--" ) );
    Files.setPosixFilePermissions( oldKey, PosixFilePermissions.fromString( "rw-rw-r--" ) );
    Files.setPosixFilePermissions( newKey.getParent(), PosixFilePermissions.fromString( "rwxr-xr-x" ) );
    Files.setPosixFilePermissions( oldKey.getParent(), PosixFilePermissions.fromString( "rwxr-xr-x" ) );

    new SecretKeyMove( () -> oldKey, () -> newKey ).start();

    assertEquals( "rw-------", perms( newKey ) );
    assertEquals( "rwx------", perms( newKey.getParent() ) );
    assertEquals( "rw-------", perms( oldKey ) );
    assertEquals( "the plugin's own folder is left as it is", "rwxr-xr-x", perms( oldKey.getParent() ) );
    assertTrue( java.util.Arrays.equals( newBefore, Files.readAllBytes( newKey ) ) );
    assertTrue( java.util.Arrays.equals( oldBefore, Files.readAllBytes( oldKey ) ) );
  }

  @Test
  public void aKeyFileNamedBySettingKeepsItsFolder() throws Exception {
    org.junit.Assume.assumeTrue( posix() );
    Path own = folder.getRoot().toPath().resolve( "etc/keys/secrets.key" );
    new CloudSecrets( () -> own ).seal( "x", CONTEXT );
    Files.setPosixFilePermissions( own, PosixFilePermissions.fromString( "rw-r--r--" ) );
    Files.setPosixFilePermissions( own.getParent(), PosixFilePermissions.fromString( "rwxr-xr-x" ) );
    new SecretKeyMove( () -> null, () -> own ).start();
    assertEquals( "rw-------", perms( own ) );
    assertEquals( "rwxr-xr-x", perms( own.getParent() ) );
  }

  @Test
  public void tighteningNoKeyDoesNothing() {
    CloudSecrets.tighten( null, true );
    CloudSecrets.tighten( newKey, true );
    assertFalse( Files.exists( newKey ) );
    assertFalse( Files.exists( newKey.getParent() ) );
  }
}
