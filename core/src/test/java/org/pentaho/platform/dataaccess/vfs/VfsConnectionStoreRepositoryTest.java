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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.api.engine.ISecurityHelper;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnections;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * CWBA-392 review of #41: the connections file is created with its administrator-only permissions in one call, so it is
 * never there for a moment without them; and a file that is there but isn't administrator-only is neither used nor
 * replaced. Against a repository that keeps state, so that a file can be present but untrusted, which the in-memory
 * document can't show.
 */
public class VfsConnectionStoreRepositoryTest {

  /** One file or folder of the fake repository. */
  private static final class Node {
    Serializable id;
    String path;
    boolean folder;
    byte[] data = new byte[0];
    RepositoryFileAcl acl;
  }

  /** A repository with /etc and /etc/datasets, that keeps what is written to it and watches for untrusted moments. */
  private static final class Repo {
    final Map<String, Node> byPath = new HashMap<>();
    final Map<Serializable, Node> byId = new HashMap<>();
    final List<String> calls = new ArrayList<>();
    /** Whether a file or folder of the secure folder was ever there without administrator-only permissions. */
    boolean everUntrusted;
    int fileWrites;
    int next;
    final IUnifiedRepository repo = mock( IUnifiedRepository.class );

    Repo() throws Exception {
      add( "/etc", true, null );
      add( "/etc/datasets", true, null );
      when( repo.getFile( anyString() ) ).thenAnswer( i -> file( byPath.get( (String) i.getArgument( 0 ) ) ) );
      when( repo.getAcl( any( Serializable.class ) ) ).thenAnswer( i -> byId.get( i.getArgument( 0 ) ).acl );
      when( repo.createFolder( any(), any( RepositoryFile.class ), anyString() ) ).thenAnswer( i -> {
        calls.add( "createFolder" );
        return file( create( i.getArgument( 0 ), i.getArgument( 1 ), true, null, null ) );
      } );
      when( repo.createFolder( any(), any( RepositoryFile.class ), any( RepositoryFileAcl.class ), anyString() ) ).thenAnswer( i -> {
        calls.add( "createFolder+acl" );
        return file( create( i.getArgument( 0 ), i.getArgument( 1 ), true, null, i.getArgument( 2 ) ) );
      } );
      when( repo.createFile( any(), any( RepositoryFile.class ), any( SimpleRepositoryFileData.class ), anyString() ) ).thenAnswer( i -> {
        calls.add( "createFile" );
        return file( create( i.getArgument( 0 ), i.getArgument( 1 ), false, i.getArgument( 2 ), null ) );
      } );
      when( repo.createFile( any(), any( RepositoryFile.class ), any( SimpleRepositoryFileData.class ), any( RepositoryFileAcl.class ), anyString() ) )
        .thenAnswer( i -> {
          calls.add( "createFile+acl" );
          return file( create( i.getArgument( 0 ), i.getArgument( 1 ), false, i.getArgument( 2 ), i.getArgument( 3 ) ) );
        } );
      when( repo.updateFile( any( RepositoryFile.class ), any( SimpleRepositoryFileData.class ), anyString() ) ).thenAnswer( i -> {
        calls.add( "updateFile" );
        RepositoryFile f = i.getArgument( 0 );
        byId.get( f.getId() ).data = ( (SimpleRepositoryFileData) i.getArgument( 1 ) ).getInputStream().readAllBytes();
        fileWrites++;
        return f;
      } );
      when( repo.updateAcl( any( RepositoryFileAcl.class ) ) ).thenAnswer( i -> {
        calls.add( "updateAcl" );
        RepositoryFileAcl a = i.getArgument( 0 );
        byId.get( a.getId() ).acl = a;
        watch();
        return a;
      } );
      when( repo.getDataForRead( any( Serializable.class ), any() ) ).thenAnswer( i -> new SimpleRepositoryFileData(
        new ByteArrayInputStream( byId.get( i.getArgument( 0 ) ).data ), "UTF-8", "application/json" ) );
    }

    private Node add( String path, boolean folder, RepositoryFileAcl acl ) {
      Node n = new Node();
      n.id = "id" + next++;
      n.path = path;
      n.folder = folder;
      n.acl = acl != null ? new RepositoryFileAcl.Builder( acl ).id( n.id ).build()
        : new RepositoryFileAcl.Builder( n.id, "someone", RepositoryFileSid.Type.USER ).entriesInheriting( true ).build();
      byPath.put( path, n );
      byId.put( n.id, n );
      return n;
    }

    private Node create( Serializable parent, RepositoryFile f, boolean folder, SimpleRepositoryFileData data, RepositoryFileAcl acl )
      throws Exception {
      Node p = byId.get( parent );
      Node n = add( p.path + "/" + f.getName(), folder, acl );
      if ( data != null ) {
        n.data = data.getInputStream().readAllBytes();
        fileWrites++;
      }
      watch();
      return n;
    }

    private RepositoryFile file( Node n ) {
      return n == null ? null : new RepositoryFile.Builder( n.id, n.path.substring( n.path.lastIndexOf( '/' ) + 1 ) ).path( n.path )
        .folder( n.folder ).build();
    }

    /** After every change: is anything in the secure folder there without administrator-only permissions? */
    private void watch() {
      for ( Node n : byPath.values() ) {
        if ( n.path.startsWith( SecureFiles.FOLDER ) && !SecureFiles.isAdminOnly( n.acl, "Administrator" ) ) {
          everUntrusted = true;
        }
      }
    }

    void loosen( String path ) {
      Node n = byPath.get( path );
      n.acl = new RepositoryFileAcl.Builder( n.acl ).entriesInheriting( true ).build();
    }
  }

  private MockedStatic<SecurityHelper> security;
  private Repo fake;
  private VfsConnectionStore.InRepository store;
  private final List<String> formerAsked = new ArrayList<>();

  @Before
  @SuppressWarnings( "unchecked" )
  public void setUp() throws Exception {
    ISecurityHelper helper = mock( ISecurityHelper.class );
    when( helper.runAsSystem( any( Callable.class ) ) ).thenAnswer( call -> ( (Callable<?>) call.getArgument( 0 ) ).call() );
    security = mockStatic( SecurityHelper.class );
    security.when( SecurityHelper::getInstance ).thenReturn( helper );
    fake = new Repo();
    CloudConnections.Store former = new CloudConnections.Store() {
      @Override
      public List<org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection> get() {
        formerAsked.add( "get" );
        return new ArrayList<>();
      }

      @Override
      public void set( List<org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection> connections ) {
        fail( "the former store is never written" );
      }
    };
    store = new VfsConnectionStore.InRepository( new VfsConnectionStore.SecureDocument( () -> fake.repo ), former, () -> "Administrator" );
  }

  @After
  public void tearDown() {
    security.close();
  }

  private static VfsConnectionRecord connection( String name ) {
    VfsConnectionRecord c = new VfsConnectionRecord();
    c.setId( "id-" + name );
    c.setName( name );
    c.setType( "s3" );
    c.setContainer( "bucket" );
    return c;
  }

  private List<VfsConnectionRecord> one( String name ) {
    List<VfsConnectionRecord> l = new ArrayList<>();
    l.add( connection( name ) );
    return l;
  }

  @Test
  public void theFirstSaveCreatesTheFolderAndTheFileWithTheirPermissionsInOneCallEach() {
    store.set( one( "Sales" ) );

    assertEquals( List.of( "createFolder+acl", "createFile+acl" ), fake.calls );
    assertFalse( "the folder or file was there for a moment with the permissions it inherits", fake.everUntrusted );
    assertEquals( "Sales", store.getForChange().get( 0 ).getName() );
    Node file = fake.byPath.get( SecureFiles.FOLDER + "/" + VfsConnectionStore.InRepository.NAME );
    assertTrue( SecureFiles.isAdminOnly( file.acl, "Administrator" ) );
    assertTrue( SecureFiles.isAdminOnly( fake.byPath.get( SecureFiles.FOLDER ).acl, "Administrator" ) );
  }

  @Test
  public void aLaterSaveChangesTheContentAndNeverTheLockedPermissions() {
    store.set( one( "Sales" ) );
    fake.calls.clear();
    List<VfsConnectionRecord> two = one( "Sales" );
    two.add( connection( "Archive" ) );
    store.set( two );

    assertEquals( List.of( "updateFile" ), fake.calls );
    assertFalse( fake.everUntrusted );
    assertEquals( 2, store.get().size() );
  }

  @Test
  public void aFileThatIsThereButNotAdministratorOnlyIsNotUsedAndNeverMovedOver() {
    store.set( one( "Sales" ) );
    fake.loosen( SecureFiles.FOLDER + "/" + VfsConnectionStore.InRepository.NAME );
    byte[] before = fake.byPath.get( SecureFiles.FOLDER + "/" + VfsConnectionStore.InRepository.NAME ).data.clone();
    int writes = fake.fileWrites;
    formerAsked.clear();

    assertEquals( "nothing is used while it can't be trusted", 0, store.get().size() );
    assertTrue( "and the former store isn't read to start the connections again", formerAsked.isEmpty() );
    try {
      store.getForChange();
      fail( "a save would have started from an empty list" );
    } catch ( VfsConnectionStore.Untrusted expected ) {
      assertTrue( expected.getMessage(), expected.getMessage().contains( "isn't administrator-only" ) );
    }
    assertEquals( writes, fake.fileWrites );
    assertEquals( new String( before, StandardCharsets.UTF_8 ),
      new String( fake.byPath.get( SecureFiles.FOLDER + "/" + VfsConnectionStore.InRepository.NAME ).data, StandardCharsets.UTF_8 ) );

    // restoring the permissions brings every connection back: nothing was lost
    Node file = fake.byPath.get( SecureFiles.FOLDER + "/" + VfsConnectionStore.InRepository.NAME );
    file.acl = new RepositoryFileAcl.Builder( file.acl ).entriesInheriting( false ).build();
    assertNotNull( file.acl );
    assertEquals( "Sales", store.getForChange().get( 0 ).getName() );
  }

  @Test
  public void aFormerFileThatIsNotAdministratorOnlyIsNotUsedAndASaveDoesNotLeaveItBehind() throws Exception {
    CloudConnections.Store former = new CloudConnections.InRepository( () -> fake.repo );
    org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection old = new org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection();
    old.setId( "id-Sales" );
    old.setName( "Sales" );
    old.setType( "s3" );
    old.setBucket( "bucket" );
    former.set( List.of( old ) );
    Node file = fake.byPath.get( SecureFiles.FOLDER + "/cloud-connections.json" );
    fake.loosen( file.path );
    int writes = fake.fileWrites;
    VfsConnectionStore upgrading = new VfsConnectionStore.InRepository( new VfsConnectionStore.SecureDocument( () -> fake.repo ), former,
      () -> "Administrator" );

    assertEquals( 0, upgrading.get().size() );
    try {
      upgrading.getForChange();
      fail( "a save would have ended the upgrade without the former connections" );
    } catch ( VfsConnectionStore.Untrusted expected ) {
      assertTrue( expected.getMessage(), expected.getMessage().contains( "cloud-connections.json" ) );
    }
    assertEquals( writes, fake.fileWrites );

    file.acl = new RepositoryFileAcl.Builder( file.acl ).entriesInheriting( false ).build();
    assertEquals( "with its permissions back it is upgraded", "Sales", upgrading.getForChange().get( 0 ).getName() );
  }
}
