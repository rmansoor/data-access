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

import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** CWBA-413: an upgraded server keeps loading uploaded files beside the datasets loaded before. */
public class StagingPinTest {

  @Test
  public void anUpgradedServerKeepsLoadingWhereItsDatasetsAre() {
    assertEquals( "Hibernate", StagingPin.decide( new StagingSettings(), "Datasets", List.of( "Hibernate", "Hibernate" ) ) );
    assertEquals( "the one most are on", "Hibernate",
      StagingPin.decide( new StagingSettings(), "Datasets", List.of( "Warehouse", "Hibernate", "Hibernate", "Datasets" ) ) );
  }

  @Test
  public void nothingIsPinnedOnANewServerOrWhenAnAdministratorChose() {
    assertNull( "nothing loaded yet", StagingPin.decide( new StagingSettings(), "Datasets", List.of() ) );
    assertNull( "all on the default", StagingPin.decide( new StagingSettings(), "Datasets", List.of( "Datasets", "datasets" ) ) );
    assertNull( "an administrator's choice stands",
      StagingPin.decide( new StagingSettings( "Warehouse", null ), "Datasets", List.of( "Hibernate" ) ) );
  }

  @Test
  public void runSavesThePinOnceAndOnlyStagedFileDatasetsCount() {
    InMemoryDatasetStore store = new InMemoryDatasetStore();
    store.create( file( "a", "Hibernate", "DS_A" ) );
    store.create( file( "b", null, "DS_B" ) ); // staged before the connection was written: the old default
    store.create( file( "c", "Hibernate", null ) ); // never loaded: doesn't count
    DatasetDefinition sql = new DatasetDefinition();
    sql.setId( "d" );
    sql.setName( "d" );
    DatasetDefinition.Source s = new DatasetDefinition.Source();
    s.setType( DatasetDefinition.SourceType.SQL );
    s.setConnection( "Warehouse" );
    sql.setSource( s );
    store.create( sql );
    assertEquals( List.of( "Hibernate", "Hibernate" ), StagingPin.stagedConnections( store.list() ) );

    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Datasets", () -> null );
    StagingPin.run( store, config );
    assertEquals( "Hibernate", config.connection() );
    assertEquals( "Hibernate", config.saved().getConnection() );
    StagingPin.run( store, config );
    assertEquals( "Hibernate", config.connection() );
  }

  @Test
  public void aNewServerLoadsIntoDatasets() {
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Datasets", () -> null );
    StagingPin.run( new InMemoryDatasetStore(), config );
    assertEquals( "Datasets", config.connection() );
    assertNull( config.saved().getConnection() );
  }

  private static DatasetDefinition file( String id, String connection, String table ) {
    DatasetDefinition d = new DatasetDefinition();
    d.setId( id );
    d.setName( id );
    DatasetDefinition.Source s = new DatasetDefinition.Source();
    s.setType( DatasetDefinition.SourceType.FILE );
    s.setConnection( connection );
    DatasetDefinition.FileSource f = new DatasetDefinition.FileSource();
    f.setPath( id + ".csv" );
    f.setStagingTable( table );
    s.setFile( f );
    d.setSource( s );
    return d;
  }
}
