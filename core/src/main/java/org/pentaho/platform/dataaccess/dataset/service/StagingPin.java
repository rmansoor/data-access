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
package org.pentaho.platform.dataaccess.dataset.service;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingDefault;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.datasource.wizard.service.agile.AgileHelper;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * At start-up, keeps an upgraded server loading uploaded files where its datasets are (CWBA-413). When settings.xml's
 * default moved to the Datasets database but the datasets loaded before are elsewhere and no administrator chose a
 * staging connection, that connection is saved as the administrator's choice, so new uploads and reloads go on
 * landing beside them until an administrator moves them. Then the server warns when uploaded data is in one of its own
 * databases.
 */
public class StagingPin {
  private static final Log LOG = LogFactory.getLog( StagingPin.class );
  static final long WAIT = 10_000;

  private Thread thread;

  /**
   * The connection to save, or null: none when an administrator chose one, or when every staged dataset is on the
   * default. Otherwise the one most staged datasets are on.
   */
  static String decide( StagingSettings saved, String defaultConnection, Collection<String> staged ) {
    if ( saved != null && saved.getConnection() != null ) {
      return null;
    }
    Map<String, Long> elsewhere = staged.stream().filter( Objects::nonNull )
      .filter( c -> defaultConnection == null || !c.trim().equalsIgnoreCase( defaultConnection.trim() ) )
      .collect( Collectors.groupingBy( String::trim, LinkedHashMap::new, Collectors.counting() ) );
    return elsewhere.entrySet().stream().max( Map.Entry.comparingByValue() ).map( Map.Entry::getKey ).orElse( null );
  }

  /** The staging connections of the datasets loaded from a file (one per dataset with a staged table). */
  static List<String> stagedConnections( Collection<StoredDataset> datasets ) {
    return datasets.stream().map( StoredDataset::getDefinition ).filter( Objects::nonNull )
      .map( DatasetDefinition::getSource ).filter( s -> s != null && s.getFile() != null && s.getFile().getStagingTable() != null )
      .map( s -> s.getConnection() == null ? StagingDefault.LEGACY : s.getConnection() ).collect( Collectors.toList() );
  }

  /** Pins when it must, then warns when uploaded data is in one of the server's own databases. */
  static void run( DatasetStore store, StagingConfig config ) {
    String pin = decide( config.saved(), config.defaults().getConnection(), stagedConnections( store.list() ) );
    if ( pin != null ) {
      config.save( new StagingSettings( pin, config.saved() == null ? null : config.saved().getSchema() ) );
      LOG.warn( "Uploaded files keep loading into " + pin + ", where the datasets loaded before are, until an administrator"
        + " moves them to the " + config.defaults().getConnection() + " database (Administration > Settings > Uploaded files)" );
    }
    String now = config.connection();
    if ( StagingDefault.platformDatabase( now ) ) {
      LOG.warn( "Uploaded files are loaded into " + now + ", one of the server's own databases. Keep them apart in a"
        + " database of their own: see docs/datasets-database.md (CWBA-413)" );
    }
  }

  /** Spring's init-method: waits in a thread of its own for the repository, then runs once. */
  public void start() {
    thread = new Thread( () -> {
      SampleDatasetsStarter.PlatformEnvironment platform = new SampleDatasetsStarter.PlatformEnvironment();
      try {
        while ( !platform.repositoryReady() ) {
          Thread.sleep( WAIT );
        }
        StagingConfig config = new StagingConfig( new RepositoryStagingSettingsStore(), AgileHelper::getJndiName,
          AgileHelper::getSchemaName );
        SecurityHelper.getInstance().runAsSystem( () -> {
          run( new RepositoryDatasetStore(), config );
          return null;
        } );
      } catch ( InterruptedException e ) {
        Thread.currentThread().interrupt();
      } catch ( Exception e ) {
        LOG.warn( "Where uploaded files are loaded couldn't be checked at start-up: " + e.getMessage(), e );
      }
    }, "Helix staging check" );
    thread.setDaemon( true );
    thread.start();
  }

  /** Spring's destroy-method. */
  public void stop() {
    if ( thread != null ) {
      thread.interrupt();
      thread = null;
    }
  }
}
