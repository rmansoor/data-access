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
package org.pentaho.platform.dataaccess.dataset.lineage;

import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileTree;
import org.pentaho.platform.api.repository2.unified.RepositoryRequest;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** The report files lineage reads (CWBA-80). */
public interface LineageFiles {

  /** A report file: its path and when it last changed. */
  final class File {
    public final String path;
    public final long lastModified;
    /** Its title as people see it, when known. */
    public final String title;
    /** Its size in bytes; 0 when not known. */
    public final long size;

    public File( String path, long lastModified, String title ) {
      this( path, lastModified, title, 0 );
    }

    public File( String path, long lastModified, String title, long size ) {
      this.path = path;
      this.lastModified = lastModified;
      this.title = title;
      this.size = size;
    }
  }

  /** Every file of a type {@link ReportScanner#TYPES} reads, the whole repository, as the system. */
  List<File> list();

  byte[] read( String path );

  /** Whether the caller may open the file. */
  boolean visible( String path );

  /** The platform's repository. */
  final class InRepository implements LineageFiles {
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public List<File> list() {
      return system( () -> {
        RepositoryRequest request = new RepositoryRequest( "/", true, -1, "*" );
        request.setTypes( RepositoryRequest.FILES_TYPE_FILTER.FILES_FOLDERS );
        List<File> out = new ArrayList<>();
        walk( repository.get().getTree( request ), out );
        return out;
      } );
    }

    private static void walk( RepositoryFileTree tree, List<File> out ) {
      if ( tree == null ) {
        return;
      }
      RepositoryFile f = tree.getFile();
      if ( f != null && !f.isFolder() && ReportScanner.TYPES.contains( ReportScanner.type( f.getName() ) ) && !f.getPath().startsWith( "/etc/" ) ) {
        long changed = f.getLastModifiedDate() != null ? f.getLastModifiedDate().getTime() : f.getCreatedDate() != null ? f.getCreatedDate().getTime() : 0;
        out.add( new File( f.getPath(), changed, f.getTitle(), f.getFileSize() ) );
      }
      if ( tree.getChildren() != null ) {
        tree.getChildren().forEach( c -> walk( c, out ) );
      }
    }

    @Override
    public byte[] read( String path ) {
      return system( () -> {
        IUnifiedRepository repo = repository.get();
        RepositoryFile f = repo.getFile( path );
        if ( f == null ) {
          return new byte[ 0 ];
        }
        try ( InputStream in = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
          return in.readAllBytes();
        }
      } );
    }

    @Override
    public boolean visible( String path ) {
      try {
        return repository.get().getFile( path ) != null;
      } catch ( RuntimeException e ) {
        return false;
      }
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
