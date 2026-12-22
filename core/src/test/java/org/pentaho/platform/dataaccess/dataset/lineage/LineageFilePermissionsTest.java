/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset.lineage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.pentaho.platform.api.engine.ISecurityHelper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The lineage index names files of all users: only administrators may open the stored file. */
public class LineageFilePermissionsTest {
  private final IUnifiedRepository repo = mock( IUnifiedRepository.class );
  private final RepositoryFile file = new RepositoryFile.Builder( "f", "lineage.json" ).path( "/etc/datasets/lineage.json" ).build();
  private final LineageIndex.InRepository store = new LineageIndex.InRepository( () -> repo );

  @Before
  public void setUp() throws Exception {
    ISecurityHelper security = mock( ISecurityHelper.class );
    when( security.runAsSystem( any() ) ).thenAnswer( call -> ( (Callable<?>) call.getArgument( 0 ) ).call() );
    SecurityHelper.setMockInstance( security );
    // as stored by an earlier version: inherited from /etc, so every signed-in user may read it
    when( repo.getAcl( "f" ) ).thenReturn( new RepositoryFileAcl.Builder( "f", "suzy", RepositoryFileSid.Type.USER ).build() );
    when( repo.getDataForRead( "f", SimpleRepositoryFileData.class ) ).thenAnswer( call -> new SimpleRepositoryFileData(
      new ByteArrayInputStream( "{}".getBytes( StandardCharsets.UTF_8 ) ), "UTF-8", "application/json" ) );
  }

  @After
  public void tearDown() {
    SecurityHelper.setMockInstance( null );
  }

  private RepositoryFileAcl stored() {
    ArgumentCaptor<RepositoryFileAcl> acl = ArgumentCaptor.forClass( RepositoryFileAcl.class );
    verify( repo ).updateAcl( acl.capture() );
    return acl.getValue();
  }

  private static void onlyAdministrators( RepositoryFileAcl acl ) {
    assertFalse( acl.isEntriesInheriting() );
    assertEquals( 1, acl.getAces().size() );
    assertEquals( "Administrator", acl.getAces().get( 0 ).getSid().getName() );
    assertEquals( RepositoryFileSid.Type.ROLE, acl.getAces().get( 0 ).getSid().getType() );
    assertEquals( "admin", acl.getOwner().getName() );
  }

  @Test
  public void aFileFromAnEarlierVersionIsClosedOnceWhenRead() {
    when( repo.getFile( "/etc/datasets/lineage.json" ) ).thenReturn( file );
    store.get();
    store.get();
    onlyAdministrators( stored() );
  }

  @Test
  public void aNewFileIsClosed() {
    RepositoryFile root = new RepositoryFile.Builder( "r", "datasets" ).folder( true ).build();
    when( repo.getFile( "/etc/datasets" ) ).thenReturn( root );
    when( repo.createFile( eq( "r" ), any(), any(), anyString() ) ).thenReturn( file );
    store.set( new LineageIndex() );
    onlyAdministrators( stored() );
  }

  @Test
  public void anUpdatedFileStaysClosed() {
    when( repo.getFile( "/etc/datasets/lineage.json" ) ).thenReturn( file );
    store.set( new LineageIndex() );
    verify( repo, times( 1 ) ).updateFile( eq( file ), any(), anyString() );
    onlyAdministrators( stored() );
  }
}
