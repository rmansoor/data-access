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
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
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
    assertFalse( SecureFiles.isAdminOnly( acl( false ), "Administrator" ) );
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
  public void writingLocksTheFileAndFolderDownAndMovesTheOldFile() {
    IUnifiedRepository repo = mock( IUnifiedRepository.class );
    RepositoryFile folder = new RepositoryFile.Builder( "f", "secure" ).folder( true ).build();
    RepositoryFile file = new RepositoryFile.Builder( "a", "assistant.json" ).build();
    RepositoryFile legacy = new RepositoryFile.Builder( "old", "assistant.json" ).build();
    when( repo.getFile( SecureFiles.FOLDER ) ).thenReturn( folder );
    when( repo.getFile( "/etc/datasets/assistant.json" ) ).thenReturn( legacy );
    when( repo.createFile( eq( "f" ), any( RepositoryFile.class ), any( SimpleRepositoryFileData.class ), anyString() ) ).thenReturn( file );
    when( repo.getAcl( "f" ) ).thenReturn( acl( true ) );
    when( repo.getAcl( "a" ) ).thenReturn( acl( true ) );

    SecureFiles.write( repo, "assistant.json", "{}".getBytes( StandardCharsets.UTF_8 ), "save", "/etc/datasets/assistant.json" );

    org.mockito.ArgumentCaptor<RepositoryFileAcl> acls = org.mockito.ArgumentCaptor.forClass( RepositoryFileAcl.class );
    verify( repo, org.mockito.Mockito.times( 2 ) ).updateAcl( acls.capture() );
    for ( RepositoryFileAcl a : acls.getAllValues() ) {
      assertTrue( SecureFiles.isAdminOnly( a, "Administrator" ) );
    }
    verify( repo ).deleteFile( eq( "old" ), eq( true ), anyString() );
    assertNotEquals( null, acls.getAllValues().get( 0 ) );
  }
}
