/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/


package org.pentaho.platform.dataaccess.datasource.wizard.service.impl;

import java.util.concurrent.Callable;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPlatformReadyListener;
import org.pentaho.platform.api.engine.IPluginLifecycleListener;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.api.engine.PluginLifecycleException;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.repository2.unified.lifecycle.DelegatingBackingRepositoryLifecycleManager;

public class DataAccessLifecycleListener implements IPluginLifecycleListener, IPlatformReadyListener {

  private static final Log log = LogFactory.getLog( DataAccessLifecycleListener.class );
  private static final String ENABLE_AGILEMART_DATASOURCE = "enable-agile-mart-datasource";

  @Override
  public void init() throws PluginLifecycleException {
  }

  @Override
  public void loaded() throws PluginLifecycleException {
  }

  @Override
  public void ready() throws PluginLifecycleException {
    // the platform is booted, spring initialized, all plugins init and loaded
    try {
      // CWDI-473: one DuckDB version per server, as its native library loads once
      String duckDb = org.pentaho.platform.dataaccess.dataset.DuckDbVersions.problem(
        java.nio.file.Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( "system" ) ) );
      if ( duckDb != null ) {
        log.error( duckDb );
      }
    } catch ( Throwable t ) {
      log.warn( "Could not check the DuckDB driver versions", t );
    }
    try {
      // datasets that this server's source checks now stop (the platform's own databases, tables it didn't load)
      SecurityHelper.getInstance().runAsSystem( () -> {
        new org.pentaho.platform.dataaccess.dataset.service.PlatformDatasetServiceFactory().get().logBlockedSources();
        return null;
      } );
    } catch ( Throwable t ) {
      log.warn( "Could not check the datasets' sources at start-up", t );
    }
    try {
      // CWBA-828: the dataset editor's draft tables don't outlive a restart or a crash; only dsp_ tables, never ds_
      int dropped = SecurityHelper.getInstance().runAsSystem( () ->
        new org.pentaho.platform.dataaccess.dataset.service.PlatformDatasetServiceFactory().get().dropLeftDraftTables() );
      if ( dropped > 0 ) {
        log.info( "Dropped " + dropped + " draft table(s) the dataset editor left before the restart" );
      }
    } catch ( Throwable t ) {
      log.warn( "Could not drop the dataset editor's draft tables left before the restart", t );
    }
    boolean enableAgilemartDatasource = false;
    try {
      IPluginResourceLoader resLoader = PentahoSystem.get( IPluginResourceLoader.class, null );
      enableAgilemartDatasource = Boolean.parseBoolean(
        resLoader.getPluginSetting( DataAccessLifecycleListener.class, ENABLE_AGILEMART_DATASOURCE, "false" ) );
    } catch ( Throwable t ) {
      log.warn( t.getMessage(), t );
    }
    if ( enableAgilemartDatasource ) {
      try {
        SecurityHelper.getInstance().runAsSystem( new Callable<Void>() {
          public Void call() throws Exception {
            AgileMartDatasourceLifecycleManager.getInstance().startup();
            return null;
          }
        } );
      } catch ( Exception e ) {
        log.warn( e.getMessage(), e );
      }

      DelegatingBackingRepositoryLifecycleManager manager =
        PentahoSystem
          .get( DelegatingBackingRepositoryLifecycleManager.class, "backingRepositoryLifecycleManager", null );
      manager.addLifeCycleManager( AgileMartDatasourceLifecycleManager.getInstance() );
    }
  }

  @Override
  public void unLoaded() throws PluginLifecycleException {
    // the datasets' lineage scan stops with the plugin (CWBA-759)
    org.pentaho.platform.dataaccess.dataset.lineage.Lineage.stopScans();
    // CWBA-828: the dataset editor's draft tables go with the plugin
    org.pentaho.platform.dataaccess.dataset.service.DraftTables.shared().clear();
  }

}
