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

import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A repository with /etc and /etc/datasets, that keeps what is written to it and watches for untrusted moments: the
 * stores kept in {@link SecureFiles} (VFS connections, native connector connections) are tested against it.
 */
public final class SecureFolderRepo {

  /** One file or folder of the fake repository. */
  public static final class Node {
    public Serializable id;
    public String path;
    public boolean folder;
    public byte[] data = new byte[0];
    public RepositoryFileAcl acl;
  }

  public final Map<String, Node> byPath = new HashMap<>();
  public final Map<Serializable, Node> byId = new HashMap<>();
  public final List<String> calls = new ArrayList<>();
  /** Whether a file or folder of the secure folder was ever there without administrator-only permissions. */
  public boolean everUntrusted;
  public int fileWrites;
  int next;
  public final IUnifiedRepository repo = mock( IUnifiedRepository.class );

  public SecureFolderRepo() throws Exception {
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

  public void loosen( String path ) {
    Node n = byPath.get( path );
    n.acl = new RepositoryFileAcl.Builder( n.acl ).entriesInheriting( true ).build();
  }
}
