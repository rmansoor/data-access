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


package org.pentaho.platform.dataaccess.datasource;

import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.repository2.unified.IAclNodeHelper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.data.node.DataNode;
import org.pentaho.platform.api.repository2.unified.data.node.NodeRepositoryFileData;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException;

import java.util.Arrays;
import java.util.EnumSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class CatalogReplacementTest {
  private final IUnifiedRepository files = mock( IUnifiedRepository.class );
  private final IAclNodeHelper helper = mock( IAclNodeHelper.class );
  private final RepositoryFile folder = file( "folder", "sales" );

  private static RepositoryFile file( String id, String name ) {
    return new RepositoryFile.Builder( id, name ).path( "/etc/mondrian/" + name ).build();
  }

  @Before
  public void setUp() {
    when( files.getFile( "/etc/mondrian/sales" ) ).thenReturn( folder );
    when( files.getFile( "/etc/mondrian/sales/annotations.xml" ) ).thenReturn( file( "a", "annotations.xml" ) );
    when( files.getFile( "/etc/mondrian/sales/schema.annotated.xml" ) ).thenReturn( file( "b", "schema.annotated.xml" ) );
  }

  @Test
  public void onlyTheAnnotationsGo() {
    when( helper.canAccess( eq( folder ), any() ) ).thenReturn( true );
    CatalogReplacement.prepare( "sales", files, helper );
    verify( files ).deleteFile( eq( "a" ), eq( true ), any() );
    verify( files ).deleteFile( eq( "b" ), eq( true ), any() );
    verify( files, times( 2 ) ).deleteFile( any(), anyBoolean(), any() );
    verify( helper, never() ).removeAclFor( any() );
    verify( helper, never() ).setAclFor( any(), any() );
  }

  @Test
  public void nothingChangesForSomebodyWhoMayNotChangeIt() {
    MondrianCatalogServiceException e =
      assertThrows( MondrianCatalogServiceException.class, () -> CatalogReplacement.prepare( "sales", files, helper ) );
    assertEquals( MondrianCatalogServiceException.Reason.ACCESS_DENIED, e.getReason() );
    assertEquals( "You may replace the analysis model sales only with permission to change and delete it.",
      e.getMessage() );
    verify( files, never() ).deleteFile( any(), anyBoolean(), any() );
  }

  // the annotations stay when the import would be refused for want of the right to delete
  @Test
  public void nothingChangesForSomebodyWhoMayNotDeleteIt() {
    when( helper.canAccess( eq( folder ), any() ) ).thenAnswer(
      a -> !( (EnumSet<?>) a.getArgument( 1 ) ).contains( RepositoryFilePermission.DELETE ) );
    MondrianCatalogServiceException e =
      assertThrows( MondrianCatalogServiceException.class, () -> CatalogReplacement.prepare( "sales", files, helper ) );
    assertEquals( MondrianCatalogServiceException.Reason.ACCESS_DENIED, e.getReason() );
    verify( files, never() ).deleteFile( any(), anyBoolean(), any() );
  }

  @Test
  public void aCatalogThatIsNotThereNeedsNothing() {
    CatalogReplacement.prepare( "other", files, helper );
    verify( files, never() ).deleteFile( any(), anyBoolean(), any() );
  }

  @Test
  public void settingsAreReadOrTheReadingFails() {
    assertNull( CatalogReplacement.settingsOf( folder, files ) );

    DataNode other = new DataNode( "link" );
    DataNode marked = new DataNode( "acl node" );
    marked.setProperty( "IS_ACL_NODE", true );
    when( files.getReferrers( "folder" ) ).thenReturn( Arrays.asList( file( "x", "x" ), file( "n", "n" ) ) );
    when( files.getDataForRead( "x", NodeRepositoryFileData.class ) ).thenReturn( new NodeRepositoryFileData( other ) );
    when( files.getDataForRead( "n", NodeRepositoryFileData.class ) ).thenReturn( new NodeRepositoryFileData( marked ) );
    assertThrows( IllegalStateException.class, () -> CatalogReplacement.settingsOf( folder, files ) );

    RepositoryFileAcl acl = new RepositoryFileAcl.Builder( "ann" ).build();
    when( files.getAcl( "n" ) ).thenReturn( acl );
    assertEquals( acl, CatalogReplacement.settingsOf( folder, files ) );
  }

  private static final CatalogReplacement.AsSystem DIRECT = read -> read.get();

  private RepositoryFileAcl salesSettings() {
    DataNode marked = new DataNode( "acl node" );
    marked.setProperty( "IS_ACL_NODE", true );
    when( files.getReferrers( "folder" ) ).thenReturn( Arrays.asList( file( "n", "n" ) ) );
    when( files.getDataForRead( "n", NodeRepositoryFileData.class ) ).thenReturn( new NodeRepositoryFileData( marked ) );
    RepositoryFileAcl acl = new RepositoryFileAcl.Builder( "ann" ).build();
    when( files.getAcl( "n" ) ).thenReturn( acl );
    return acl;
  }

  @Test
  public void aNewNameTakesTheEarlierSettings() throws Exception {
    when( helper.canAccess( eq( folder ), any() ) ).thenReturn( true );
    RepositoryFileAcl acl = salesSettings();
    assertEquals( acl, CatalogReplacement.settingsForNewName( "sales", "revenue", files, helper, DIRECT ) );
  }

  @Test
  public void aTakenNameGetsNothingCarriedOver() throws Exception {
    when( helper.canAccess( eq( folder ), any() ) ).thenReturn( true );
    salesSettings();
    when( files.getFile( "/etc/mondrian/revenue" ) ).thenReturn( file( "other", "revenue" ) );
    assertNull( CatalogReplacement.settingsForNewName( "sales", "revenue", files, helper, DIRECT ) );
  }

  @Test
  public void renamingNeedsTheRightToChangeAndToDeleteTheEarlierOne() throws Exception {
    salesSettings();
    for ( RepositoryFilePermission missing : new RepositoryFilePermission[] { RepositoryFilePermission.WRITE, RepositoryFilePermission.DELETE } ) {
      when( helper.canAccess( eq( folder ), any() ) ).thenAnswer( a -> !( (EnumSet<?>) a.getArgument( 1 ) ).contains( missing ) );
      MondrianCatalogServiceException e = assertThrows( MondrianCatalogServiceException.class,
        () -> CatalogReplacement.settingsForNewName( "sales", "revenue", files, helper, DIRECT ) );
      assertEquals( MondrianCatalogServiceException.Reason.ACCESS_DENIED, e.getReason() );
      assertEquals( "You may replace the analysis model sales only with permission to change and delete it.",
        e.getMessage() );
    }
  }
}
