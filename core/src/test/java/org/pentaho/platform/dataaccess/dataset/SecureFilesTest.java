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
package org.pentaho.platform.dataaccess.dataset;

import org.junit.Test;
import org.mockito.MockedStatic;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Reviews of #27/#30: secrets in administrator-only files, checked before use, encrypted at rest. */
public class SecureFilesTest {

  private static final RepositoryFileSid ADMIN = new RepositoryFileSid( "Administrator", RepositoryFileSid.Type.ROLE );

  private static RepositoryFileAcl acl( boolean inheriting, RepositoryFileSid... sids ) {
    RepositoryFileAcl.Builder b = new RepositoryFileAcl.Builder( "admin" );
    for ( RepositoryFileSid sid : sids ) {
      b.ace( sid, RepositoryFilePermission.ALL );
    }
    return b.entriesInheriting( inheriting ).build(); // adding an entry turns inheriting off
  }

  @Test
  public void secretsAreStoredEncryptedAndReadBackInClear() {
    String sealed = SecureFiles.seal( "sk-ant-secret-123" );
    assertTrue( sealed, sealed.startsWith( "Encrypted " ) );
    assertFalse( sealed.contains( "secret" ) );
    assertEquals( "sk-ant-secret-123", SecureFiles.unseal( sealed ) );
    assertEquals( "sealing twice changes nothing", sealed, SecureFiles.seal( sealed ) );
    assertEquals( "a value saved before encryption reads as it was", "Bearer abc", SecureFiles.unseal( "Bearer abc" ) );
    assertNull( SecureFiles.seal( null ) );
    assertEquals( "", SecureFiles.seal( "" ) );
  }

  @Test
  public void onlyTheAdministratorRoleWithNothingInheritedIsAdminOnly() {
    assertTrue( SecureFiles.isAdminOnly( acl( false, ADMIN ), "Administrator" ) );
    assertFalse( "inherits /etc's entries", SecureFiles.isAdminOnly( acl( true, ADMIN ), "Administrator" ) );
    assertFalse( SecureFiles.isAdminOnly( acl( false, ADMIN, new RepositoryFileSid( "Authenticated", RepositoryFileSid.Type.ROLE ) ),
      "Administrator" ) );
    assertFalse( SecureFiles.isAdminOnly( acl( false, new RepositoryFileSid( "suzy" ) ), "Administrator" ) );
    assertTrue( "Pentaho's stored form: no entries, nothing inherited (CWBA-206)", SecureFiles.isAdminOnly( acl( false ), "Administrator" ) );
  }

  @Test
  public void pentahosStoredFormCountsOnlyWhenAnAdministratorOwnsIt() {
    // CWBA-206: Pentaho stores an administrators-only ACL with no entries; administrators get in implicitly
    RepositoryFileAcl stored = new RepositoryFileAcl.Builder( "f", "admin", RepositoryFileSid.Type.USER ).entriesInheriting( false ).build();
    assertTrue( stored.getAces().isEmpty() );
    assertTrue( SecureFiles.isAdminOnly( stored, "Administrator" ) );
    assertTrue( "the repository's own admin user", SecureFiles.isAdminOnly(
      new RepositoryFileAcl.Builder( stored ).owner( new RepositoryFileSid( "pentahoRepoAdmin" ) ).build(), "Administrator" ) );
    assertTrue( "the administrator role", SecureFiles.isAdminOnly(
      new RepositoryFileAcl.Builder( stored ).owner( ADMIN ).build(), "Administrator" ) );

    // the owner keeps full rights with no entries, so a non-administrator owner can't be trusted
    RepositoryFileAcl suzys = new RepositoryFileAcl.Builder( stored ).owner( new RepositoryFileSid( "suzy" ) ).build();
    assertFalse( SecureFiles.isAdminOnly( suzys, "Administrator" ) );
    assertTrue( "suzy in the administrator role", SecureFiles.isAdminOnly( suzys, "Administrator", o -> "suzy".equals( o.getName() ) ) );
    assertFalse( "inheriting", SecureFiles.isAdminOnly( new RepositoryFileAcl.Builder( stored ).entriesInheriting( true ).build(), "Administrator" ) );
    RepositoryFileAcl shared = new RepositoryFileAcl.Builder( stored ).ace( "suzy", RepositoryFileSid.Type.USER, RepositoryFilePermission.READ ).build();
    assertFalse( "another recipient", SecureFiles.isAdminOnly( shared, "Administrator" ) );

    assertEquals( "owner USER admin, own entries", SecureFiles.describe( stored ) );
    assertEquals( "owner USER admin, own entries, USER suzy", SecureFiles.describe( shared ) );
    assertEquals( "none", SecureFiles.describe( null ) );
  }

  @Test
  public void lockingDownHandsANonAdministratorsFileToTheAdministrator() {
    RepositoryFileAcl suzys = new RepositoryFileAcl.Builder( "f", "suzy", RepositoryFileSid.Type.USER )
      .ace( "suzy", RepositoryFileSid.Type.USER, RepositoryFilePermission.ALL ).build();
    RepositoryFileAcl locked = SecureFiles.adminOnly( suzys, "Administrator" );
    assertEquals( "admin", locked.getOwner().getName() );
    assertTrue( SecureFiles.isAdminOnly( locked, "Administrator" ) );
    RepositoryFileAcl repoAdmins = new RepositoryFileAcl.Builder( suzys ).owner( new RepositoryFileSid( "pentahoRepoAdmin" ) ).build();
    assertEquals( "an administrator owner stays", "pentahoRepoAdmin", SecureFiles.adminOnly( repoAdmins, "Administrator" ).getOwner().getName() );
  }

  @Test
  public void aFileWhosePermissionsWereLoosenedIsNotUsed() throws Exception {
    IUnifiedRepository repo = mock( IUnifiedRepository.class );
    RepositoryFile folder = new RepositoryFile.Builder( "f", "secure" ).folder( true ).build();
    RepositoryFile file = new RepositoryFile.Builder( "a", "assistant.json" ).build();
    when( repo.getFile( SecureFiles.FOLDER ) ).thenReturn( folder );
    when( repo.getFile( SecureFiles.FOLDER + "/assistant.json" ) ).thenReturn( file );
    when( repo.getDataForRead( "a", SimpleRepositoryFileData.class ) ).thenAnswer( i -> new SimpleRepositoryFileData(
      new ByteArrayInputStream( "{}".getBytes( StandardCharsets.UTF_8 ) ), "UTF-8", "application/json" ) );
    when( repo.getAcl( "f" ) ).thenReturn( acl( false, ADMIN ) );
    when( repo.getAcl( "a" ) ).thenReturn( acl( false, ADMIN ) );
    assertEquals( "{}", SecureFiles.read( repo, "assistant.json", null ) );

    when( repo.getAcl( "a" ) ).thenReturn( acl( true, ADMIN ) );
    try {
      SecureFiles.read( repo, "assistant.json", null );
      fail( "read a secrets file anyone may now read" );
    } catch ( IllegalStateException expected ) {
      // refused
    }
  }

  @Test
  public void writingCreatesANewFileWithItsPermissionsAndMovesTheOldFile() {
    IUnifiedRepository repo = mock( IUnifiedRepository.class );
    RepositoryFile folder = new RepositoryFile.Builder( "f", "secure" ).folder( true ).build();
    RepositoryFile file = new RepositoryFile.Builder( "a", "assistant.json" ).build();
    RepositoryFile legacy = new RepositoryFile.Builder( "old", "assistant.json" ).build();
    when( repo.getFile( SecureFiles.FOLDER ) ).thenReturn( folder );
    when( repo.getFile( "/etc/datasets/assistant.json" ) ).thenReturn( legacy );
    org.mockito.ArgumentCaptor<RepositoryFileAcl> created = org.mockito.ArgumentCaptor.forClass( RepositoryFileAcl.class );
    when( repo.createFile( eq( "f" ), any( RepositoryFile.class ), any( SimpleRepositoryFileData.class ), created.capture(), anyString() ) )
      .thenReturn( file );
    when( repo.getAcl( "f" ) ).thenReturn( acl( true ) );
    when( repo.getAcl( "a" ) ).thenAnswer( i -> created.getValue() );

    SecureFiles.write( repo, "assistant.json", "{}".getBytes( StandardCharsets.UTF_8 ), "save", "/etc/datasets/assistant.json" );

    // the new file is created administrator-only: it is never there with the permissions it would inherit
    assertTrue( SecureFiles.isAdminOnly( created.getValue(), "Administrator" ) );
    verify( repo, org.mockito.Mockito.never() ).createFile( any(), any( RepositoryFile.class ), any( SimpleRepositoryFileData.class ), anyString() );
    // an existing folder that isn't administrator-only is still locked down, and the file needs nothing more
    org.mockito.ArgumentCaptor<RepositoryFileAcl> updated = org.mockito.ArgumentCaptor.forClass( RepositoryFileAcl.class );
    verify( repo, org.mockito.Mockito.times( 1 ) ).updateAcl( updated.capture() );
    assertTrue( SecureFiles.isAdminOnly( updated.getValue(), "Administrator" ) );
    verify( repo ).deleteFile( eq( "old" ), eq( true ), anyString() );
    assertNotEquals( null, updated.getValue() );
  }

  @Test
  public void anExistingFileThatLostItsPermissionsIsLockedDownWhenItIsWrittenAgain() {
    IUnifiedRepository repo = mock( IUnifiedRepository.class );
    RepositoryFile folder = new RepositoryFile.Builder( "f", "secure" ).folder( true ).build();
    RepositoryFile file = new RepositoryFile.Builder( "a", "assistant.json" ).build();
    when( repo.getFile( SecureFiles.FOLDER ) ).thenReturn( folder );
    when( repo.getFile( SecureFiles.FOLDER + "/assistant.json" ) ).thenReturn( file );
    when( repo.updateFile( any( RepositoryFile.class ), any( SimpleRepositoryFileData.class ), anyString() ) ).thenReturn( file );
    when( repo.getAcl( "f" ) ).thenReturn( acl( false, ADMIN ) );
    when( repo.getAcl( "a" ) ).thenReturn( acl( true ) );

    SecureFiles.write( repo, "assistant.json", "{}".getBytes( StandardCharsets.UTF_8 ), "save", null );

    org.mockito.ArgumentCaptor<RepositoryFileAcl> updated = org.mockito.ArgumentCaptor.forClass( RepositoryFileAcl.class );
    verify( repo ).updateAcl( updated.capture() );
    assertTrue( SecureFiles.isAdminOnly( updated.getValue(), "Administrator" ) );
  }

  private static final String LOCKED_FOR_ADMINISTRATOR = "Administrator";

  /** The platform as repository.spring.xml defines it, with a renamed administrator role; it has no other role bean. */
  private static MockedStatic<PentahoSystem> platformWithAdminRole( String role ) {
    MockedStatic<PentahoSystem> system = mockStatic( PentahoSystem.class );
    system.when( () -> PentahoSystem.get( String.class, "singleTenantAdminAuthorityName", null ) ).thenReturn( role );
    system.when( () -> PentahoSystem.get( String.class, "singleTenantAdminUserName", null ) ).thenReturn( "boss" );
    return system;
  }

  /** A repository with the secure folder and one file, whose permissions are kept as they are updated. */
  private static IUnifiedRepository repository( RepositoryFileAcl folderAcl, RepositoryFileAcl fileAcl, Map<Serializable, RepositoryFileAcl> acls ) {
    IUnifiedRepository repo = mock( IUnifiedRepository.class );
    acls.put( "f", copy( folderAcl, "f" ) );
    acls.put( "a", copy( fileAcl, "a" ) );
    when( repo.getFile( SecureFiles.FOLDER ) ).thenReturn( new RepositoryFile.Builder( "f", "secure" ).folder( true ).build() );
    when( repo.getFile( SecureFiles.FOLDER + "/x.json" ) ).thenReturn( new RepositoryFile.Builder( "a", "x.json" ).build() );
    when( repo.getAcl( any( Serializable.class ) ) ).thenAnswer( i -> acls.get( i.getArgument( 0 ) ) );
    when( repo.updateAcl( any( RepositoryFileAcl.class ) ) ).thenAnswer( i -> {
      RepositoryFileAcl a = i.getArgument( 0 );
      acls.put( a.getId(), a );
      return a;
    } );
    when( repo.getDataForRead( "a", SimpleRepositoryFileData.class ) ).thenAnswer( i -> new SimpleRepositoryFileData(
      new ByteArrayInputStream( "{}".getBytes( StandardCharsets.UTF_8 ) ), "UTF-8", "application/json" ) );
    return repo;
  }

  /** The builder's copy turns inheriting off as it adds the entries, so it is set again. */
  private static RepositoryFileAcl copy( RepositoryFileAcl acl, String id ) {
    return new RepositoryFileAcl.Builder( acl ).id( id ).entriesInheriting( acl.isEntriesInheriting() ).build();
  }

  private static RepositoryFileAcl lockedFor( String role ) {
    return SecureFiles.newAdminOnly( role );
  }

  /** The owner's roles can't be looked up: not trusted, and a warning says why with the exception's type only. */
  @Test
  public void anOwnerWhoseRolesCantBeLookedUpIsNotTrustedAndSaysWhy() {
    RepositoryFileAcl suzys = new RepositoryFileAcl.Builder( "f", "suzy", RepositoryFileSid.Type.USER ).entriesInheriting( false ).build();
    org.pentaho.platform.api.engine.IUserRoleListService users = mock( org.pentaho.platform.api.engine.IUserRoleListService.class );
    when( users.getRolesForUser( any(), eq( "suzy" ) ) ).thenThrow( new IllegalStateException( "ldap://directory.example password=x" ) );
    java.util.List<String> warnings = new java.util.ArrayList<>();
    java.util.function.Consumer<String> before = SecureFiles.warn;
    SecureFiles.warn = warnings::add;
    try ( MockedStatic<PentahoSystem> system = mockStatic( PentahoSystem.class ) ) {
      system.when( () -> PentahoSystem.get( org.pentaho.platform.api.engine.IUserRoleListService.class ) ).thenReturn( users );
      assertFalse( SecureFiles.isAdminOnly( suzys, "Administrator" ) );
    } finally {
      SecureFiles.warn = before;
    }
    assertEquals( 1, warnings.size() );
    String w = warnings.get( 0 );
    assertTrue( w, w.contains( "suzy" ) && w.contains( "java.lang.IllegalStateException" ) && w.contains( "not trusted" ) );
    assertFalse( "not the exception's message", w.contains( "ldap://" ) || w.contains( "password" ) );
  }

  @Test
  public void theAdministratorRoleAndUserAreThePlatforms() {
    assertEquals( "without a platform, its defaults", "Administrator", SecureFiles.adminRole() );
    try ( MockedStatic<PentahoSystem> system = platformWithAdminRole( "Helix Admins" ) ) {
      assertEquals( "Helix Admins", SecureFiles.adminRole() );
      assertEquals( "boss", SecureFiles.adminUser() );
    }
  }

  @Test
  public void aFileLockedForTheFormerFixedNameStaysReadableAndGetsTheServersOwnRole() throws Exception {
    try ( MockedStatic<PentahoSystem> system = platformWithAdminRole( "Helix Admins" ) ) {
      Map<Serializable, RepositoryFileAcl> acls = new HashMap<>();
      IUnifiedRepository repo = repository( lockedFor( LOCKED_FOR_ADMINISTRATOR ), lockedFor( LOCKED_FOR_ADMINISTRATOR ), acls );

      assertEquals( "{}", SecureFiles.read( repo, "x.json", null ) );

      for ( String id : new String[] { "f", "a" } ) {
        assertEquals( "owner USER boss, own entries, ROLE Helix Admins", SecureFiles.describe( acls.get( id ) ) );
      }
      SecureFiles.read( repo, "x.json", null );
      verify( repo, org.mockito.Mockito.times( 2 ) ).updateAcl( any( RepositoryFileAcl.class ) ); // once each, not on every read
    }
  }

  @Test
  public void pentahosStoredFormWithoutEntriesNeedsNoChange() throws Exception {
    try ( MockedStatic<PentahoSystem> system = platformWithAdminRole( "Helix Admins" ) ) {
      RepositoryFileAcl none = new RepositoryFileAcl.Builder( "boss" ).entriesInheriting( false ).build();
      IUnifiedRepository repo = repository( none, none, new HashMap<>() );
      assertEquals( "{}", SecureFiles.read( repo, "x.json", null ) );
      verify( repo, org.mockito.Mockito.never() ).updateAcl( any( RepositoryFileAcl.class ) );
    }
  }

  @Test
  public void aRenamedRoleDoesNotMakeLooserPermissionsAcceptable() {
    try ( MockedStatic<PentahoSystem> system = platformWithAdminRole( "Helix Admins" ) ) {
      RepositoryFileAcl locked = lockedFor( LOCKED_FOR_ADMINISTRATOR );
      RepositoryFileAcl shared = new RepositoryFileAcl.Builder( locked ).ace( "suzy", RepositoryFileSid.Type.USER, RepositoryFilePermission.READ ).build();
      RepositoryFileAcl inheriting = new RepositoryFileAcl.Builder( locked ).entriesInheriting( true ).build();
      RepositoryFileAcl suzys = new RepositoryFileAcl.Builder( locked ).owner( new RepositoryFileSid( "suzy" ) ).build();
      for ( RepositoryFileAcl loose : new RepositoryFileAcl[] { shared, inheriting, suzys } ) {
        Map<Serializable, RepositoryFileAcl> acls = new HashMap<>();
        IUnifiedRepository repo = repository( lockedFor( "Helix Admins" ), loose, acls );
        assertThrows( SecureFiles.describe( loose ), IllegalStateException.class, () -> SecureFiles.read( repo, "x.json", null ) );
        verify( repo, org.mockito.Mockito.never() ).updateAcl( any( RepositoryFileAcl.class ) );
      }
    }
  }

  @Test
  public void withTheDefaultRoleAReadNeverChangesPermissions() throws Exception {
    IUnifiedRepository repo = repository( acl( false, ADMIN ), acl( false, ADMIN ), new HashMap<>() );
    assertEquals( "{}", SecureFiles.read( repo, "x.json", null ) );
    verify( repo, org.mockito.Mockito.never() ).updateAcl( any( RepositoryFileAcl.class ) );
  }

  @Test
  public void deleteRemovesOnlyThatFileAndSaysWhenThereWasNone() {
    IUnifiedRepository repo = mock( IUnifiedRepository.class );
    RepositoryFile f = new RepositoryFile.Builder( "vfs-connections.json" ).id( "f1" ).build();
    when( repo.getFile( SecureFiles.FOLDER + "/vfs-connections.json" ) ).thenReturn( f );
    assertTrue( SecureFiles.delete( repo, "vfs-connections.json", "Delete it" ) );
    verify( repo ).deleteFile( "f1", true, "Delete it" );
    assertFalse( SecureFiles.delete( repo, "absent.json", "Delete it" ) );
    verify( repo, never() ).deleteFile( eq( SecureFiles.FOLDER ), anyBoolean(), anyString() );
  }
}
