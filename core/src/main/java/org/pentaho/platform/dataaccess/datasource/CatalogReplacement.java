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

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.repository2.unified.IAclNodeHelper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.data.node.NodeRepositoryFileData;
import org.pentaho.platform.dataaccess.datasource.wizard.service.messages.Messages;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException;
import org.pentaho.platform.plugin.action.olap.IOlapService;
import org.pentaho.platform.repository2.unified.jcr.JcrAclNodeHelper;

import java.util.EnumSet;

/**
 * An analysis catalog that is about to get a new schema. The catalog stays where it is, with the settings made for it
 * in Data Sources; the platform's {@code addCatalog} with {@code overwrite} then replaces the schema. What belongs to
 * the earlier schema only, its model annotations and Mondrian's cached copy, is dropped here.
 */
public final class CatalogReplacement {
  private static final Log LOG = LogFactory.getLog( CatalogReplacement.class );
  private static final String FOLDER = "/etc/mondrian/";
  /** The property that marks the node holding a file's settings (JcrAclNodeHelper). */
  private static final String SETTINGS = "IS_ACL_NODE";
  private static final String[] ANNOTATIONS = { "annotations.xml", "schema.annotated.xml" };

  private CatalogReplacement() {
  }

  /**
   * Call this for a catalog that exists, before storing its new schema.
   *
   * @throws MondrianCatalogServiceException when the current user may not change the catalog
   */
  public static void prepare( String name ) {
    IUnifiedRepository files = PentahoSystem.get( IUnifiedRepository.class );
    prepare( name, files, new JcrAclNodeHelper( files ) );
  }

  static void prepare( String name, IUnifiedRepository files, IAclNodeHelper settings ) {
    RepositoryFile folder = files.getFile( FOLDER + name );
    if ( folder == null ) {
      return;
    }
    require( name, folder, settings );
    flushSchema( name );
    for ( String annotations : ANNOTATIONS ) {
      RepositoryFile file = files.getFile( FOLDER + name + "/" + annotations );
      if ( file != null ) {
        files.deleteFile( file.getId(), true, "" );
      }
    }
  }

  /**
   * For a save that runs as the system on the caller's behalf, called as the caller: an existing catalog may only be
   * replaced with the rights {@link #prepare(String)} asks for. The caller need not be able to see it.
   *
   * @throws MondrianCatalogServiceException when the current user may not change the catalog
   */
  public static void checkMayReplace( String name ) throws Exception {
    IUnifiedRepository files = PentahoSystem.get( IUnifiedRepository.class );
    RepositoryFile folder = SecurityHelper.getInstance().runAsSystem( () -> files.getFile( FOLDER + name ) );
    if ( folder != null ) {
      require( name, folder, new JcrAclNodeHelper( files ) );
    }
  }

  /**
   * The settings for a catalog that takes over from another one under a new name: those of the earlier catalog, or
   * null when it has none or when there already is a catalog with the new name, which keeps its own.
   *
   * @throws MondrianCatalogServiceException when the current user may not change the earlier catalog
   */
  public static RepositoryFileAcl settingsForNewName( String earlier, String name ) throws Exception {
    IUnifiedRepository files = PentahoSystem.get( IUnifiedRepository.class );
    return settingsForNewName( earlier, name, files, new JcrAclNodeHelper( files ),
      read -> SecurityHelper.getInstance().runAsSystem( read::get ) );
  }

  /** Reads as the system what the caller may not read: whether the new name is taken, and the earlier settings. */
  interface AsSystem {
    RepositoryFileAcl run( java.util.function.Supplier<RepositoryFileAcl> read ) throws Exception;
  }

  /**
   * As {@link #settingsForNewName(String, String)}. When the new name is taken, nothing is carried over: the import
   * then replaces that catalog, which needs the right to change it (the platform's addCatalog checks that) and an
   * explicit overwrite.
   */
  static RepositoryFileAcl settingsForNewName( String earlier, String name, IUnifiedRepository files,
                                               IAclNodeHelper settings, AsSystem asSystem ) throws Exception {
    RepositoryFile folder = files.getFile( FOLDER + earlier );
    if ( folder == null ) {
      return null;
    }
    require( earlier, folder, settings ); // it is removed afterwards
    return asSystem.run( () -> files.getFile( FOLDER + name ) != null ? null : settingsOf( folder, files ) );
  }

  /** A file's settings as stored, or null when it has none. The platform's own lookup answers null on an error too. */
  static RepositoryFileAcl settingsOf( RepositoryFile file, IUnifiedRepository files ) {
    for ( RepositoryFile referrer : files.getReferrers( file.getId() ) ) {
      NodeRepositoryFileData data = files.getDataForRead( referrer.getId(), NodeRepositoryFileData.class );
      if ( data != null && data.getNode().hasProperty( SETTINGS ) ) {
        RepositoryFileAcl acl = files.getAcl( referrer.getId() );
        if ( acl == null ) {
          throw new IllegalStateException( "The settings of " + file.getName() + " can't be read" );
        }
        return acl;
      }
    }
    return null;
  }

  /**
   * A new schema takes the earlier one away, as does a new name: both need the rights to change and to delete the
   * catalog, as the platform's addCatalog asks for when it replaces one.
   */
  private static void require( String name, RepositoryFile folder, IAclNodeHelper settings ) {
    for ( RepositoryFilePermission right : new RepositoryFilePermission[] { RepositoryFilePermission.WRITE,
      RepositoryFilePermission.DELETE } ) {
      if ( !settings.canAccess( folder, EnumSet.of( right ) ) ) {
        throw new MondrianCatalogServiceException(
          Messages.getString( "CatalogReplacement.ERROR_0001_REPLACE_NOT_ALLOWED", name ),
          MondrianCatalogServiceException.Reason.ACCESS_DENIED );
      }
    }
  }

  /**
   * Drops Mondrian's cached copy of the catalog's schema, before the catalog is replaced: replacing it
   * doesn't, so Analyzer would keep answering from the old model until the server restarts. Flushing
   * afterwards would find the new schema (its content is part of the cache key) and miss the old one.
   */
  public static void flushSchema( String name ) {
    IOlapService olap = PentahoSystem.get( IOlapService.class, PentahoSessionHolder.getSession() );
    if ( olap == null ) {
      return;
    }
    try {
      olap.flush( PentahoSessionHolder.getSession(), name );
    } catch ( RuntimeException e ) {
      LOG.warn( "Mondrian's cache of \"" + name + "\" could not be flushed before its new schema", e );
    }
  }
}
