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

import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAce;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

/**
 * What the server knows of a transformation file a dataset runs (review of #31), read as the system: which version it
 * is, and whether anyone but administrators could change it.
 */
public interface TransformationFiles {

  /** Its version (version id and when it last changed); null when there's no such file. */
  String stamp( String path );

  /**
   * Who other than administrators could change the file, through its own permissions or a folder's it inherits; null
   * when no one.
   */
  String writableByOthers( String path );

  /** In the platform's repository. */
  final class InRepository implements TransformationFiles {

    @Override
    public String stamp( String path ) {
      return system( () -> {
        RepositoryFile f = PentahoSystem.get( IUnifiedRepository.class ).getFile( path );
        if ( f == null || f.isFolder() ) {
          return null;
        }
        long changed = f.getLastModifiedDate() != null ? f.getLastModifiedDate().getTime() : f.getCreatedDate() != null
          ? f.getCreatedDate().getTime() : 0;
        return ( f.getVersionId() == null ? "-" : f.getVersionId().toString() ) + "@" + changed;
      } );
    }

    @Override
    public String writableByOthers( String path ) {
      return system( () -> writableByOthers( PentahoSystem.get( IUnifiedRepository.class ), path, SecureFiles.adminRole() ) );
    }

    static String writableByOthers( IUnifiedRepository repo, String path, String adminRole ) {
      String at = path;
      while ( at != null ) {
        RepositoryFile f = repo.getFile( at );
        if ( f == null ) {
          return "no file or folder " + at;
        }
        RepositoryFileAcl acl = repo.getAcl( f.getId() );
        for ( RepositoryFileAce ace : acl.getAces() ) {
          RepositoryFileSid sid = ace.getSid();
          boolean admin = sid.getType() == RepositoryFileSid.Type.ROLE && adminRole.equals( sid.getName() );
          if ( !admin && ( ace.getPermissions().contains( RepositoryFilePermission.WRITE )
            || ace.getPermissions().contains( RepositoryFilePermission.ALL ) ) ) {
            return ( sid.getType() == RepositoryFileSid.Type.ROLE ? "the role " : "" ) + sid.getName() + " may write " + at;
          }
        }
        if ( !acl.isEntriesInheriting() || "/".equals( at ) ) {
          return null;
        }
        int slash = at.lastIndexOf( '/' );
        at = slash <= 0 ? "/" : at.substring( 0, slash );
      }
      return null;
    }

    private static <T> T system( java.util.concurrent.Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( e.getMessage(), e );
      }
    }
  }
}
