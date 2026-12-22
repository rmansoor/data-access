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
package org.pentaho.platform.dataaccess.dataset.source;

import org.junit.Test;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.studio.pdi.TransformationFiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Review of #31: who could change a transformation file, through its own permissions or a folder's it inherits. */
public class TransformationFilesTest {

  private static final RepositoryFileSid ADMIN = new RepositoryFileSid( "Administrator", RepositoryFileSid.Type.ROLE );
  private static final RepositoryFileSid USERS = new RepositoryFileSid( "Authenticated", RepositoryFileSid.Type.ROLE );
  private final IUnifiedRepository repo = mock( IUnifiedRepository.class );

  private void node( String path, boolean inheriting, RepositoryFileSid sid, RepositoryFilePermission... perms ) {
    when( repo.getFile( path ) ).thenReturn( new RepositoryFile.Builder( path, path.substring( path.lastIndexOf( '/' ) + 1 ) ).build() );
    RepositoryFileAcl.Builder b = new RepositoryFileAcl.Builder( "admin" ).ace( ADMIN, RepositoryFilePermission.ALL );
    if ( sid != null ) {
      b.ace( sid, java.util.EnumSet.copyOf( java.util.Arrays.asList( perms ) ) );
    }
    when( repo.getAcl( path ) ).thenReturn( b.entriesInheriting( inheriting ).build() );
  }

  @Test
  public void walksUpWhileEntriesAreInherited() {
    String ktr = "/public/datasets/transformations/orders.ktr";
    node( ktr, true, USERS, RepositoryFilePermission.READ );
    node( "/public/datasets/transformations", false, USERS, RepositoryFilePermission.READ );
    assertNull( TransformationFiles.InRepository.writableByOthers( repo, ktr, "Administrator" ) );

    // The folder inherits from /public/datasets, where everyone may write.
    node( "/public/datasets/transformations", true, null );
    node( "/public/datasets", true, USERS, RepositoryFilePermission.READ, RepositoryFilePermission.WRITE );
    assertEquals( "the role Authenticated may write /public/datasets",
      TransformationFiles.InRepository.writableByOthers( repo, ktr, "Administrator" ) );

    // A user given the file itself.
    node( ktr, false, new RepositoryFileSid( "suzy" ), RepositoryFilePermission.ALL );
    assertEquals( "suzy may write " + ktr, TransformationFiles.InRepository.writableByOthers( repo, ktr, "Administrator" ) );
  }
}
