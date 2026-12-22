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

import org.junit.Test;
import org.pentaho.agilebi.modeler.util.TableModelerSource;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.metadata.automodel.importing.strategy.CsvDatasourceImportStrategy;
import org.pentaho.metadata.model.thin.Column;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.dataaccess.dataset.source.ModelSourceGuard;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.platform.dataaccess.datasource.wizard.models.ColumnInfo;
import org.pentaho.platform.dataaccess.datasource.wizard.models.ModelInfo;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalog;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.internal.verification.VerificationModeFactory.times;

public class ModelerServiceIT extends DataAccessServiceTestBase {
  private final String TEST_CATALOG_NAME = "TEST_CATALOG_NAME";

  @Test
  public void testCatalogReplacedDuringSerializeModels() throws Exception {
    when( policy.isAllowed( anyString() ) ).thenReturn( Boolean.TRUE );
    when( pluginResourceLoader.getPluginSetting( any( Class.class ), anyString(), anyString() ) )
        .thenReturn( SimpleDataAccessPermissionHandler.class.getName() );
    MondrianCatalog mockCatalog = mock( MondrianCatalog.class );
    when( mondrianCatalogService.getCatalog( anyString(), any( IPentahoSession.class ) ) ).thenReturn( mockCatalog );

    // there is no database here: the model's connections count as ordinary ones
    TestConnections.modelsNameOrdinaryConnections();
    try {
      modelerService.serializeModels( domain, TEST_CATALOG_NAME );
    } finally {
      ModelSourceGuard.use( null );
    }

    // the new schema replaces the old one in the same catalog
    verify( mondrianCatalogService, never() ).removeCatalog( anyString(), any( IPentahoSession.class ) );
    verify( mondrianCatalogService, times( 1 ) ).addCatalog( any( MondrianCatalog.class ), eq( true ), any( IPentahoSession.class ) );
  }

  @Test
  public void domainForCsvDatasource_GeneratedWithCsvDatasourceImportStrategy() throws Exception {
    ModelInfo modelInfo = new ModelInfo();
    ColumnInfo[] columnInfos = new ColumnInfo[] { createColumnInfo( "id", "title" ) };
    modelInfo.setColumns( columnInfos );
    modelInfo.setStageTableName( "csv_stage" );
    modelInfo.setDatasourceName( "csv_datasource" );

    modelerService = spy( modelerService );
    DatabaseMeta dbMeta = mock( DatabaseMeta.class );
    doReturn( dbMeta ).when( modelerService ).getDatabaseMeta();

    TableModelerSource source = mock( TableModelerSource.class );
    doReturn( source ).when( modelerService )
      .createTableModelerSource( any( DatabaseMeta.class ), anyString(), isNull(), anyString() );

    modelerService.generateCSVDomain( modelInfo );

    verify( modelerService ).toColumns( columnInfos );
    // most important thing here, is that domain is generated with CsvDatasourceImportStrategy
    verify( source ).generateDomain( any( CsvDatasourceImportStrategy.class ) );
  }

  @Test
  public void columnsConvertedCorrectly_FromColumnInfos() throws Exception {
    final String columnId = "id";
    final String columnTitle = "title";

    ColumnInfo[] columnInfos = new ColumnInfo[] { createColumnInfo( columnId, columnTitle ) };
    Column[] columns = modelerService.toColumns( columnInfos );

    assertEquals( 1, columns.length );
    Column column = columns[ 0 ];

    assertEquals( columnId, column.getId() );
    assertEquals( columnTitle, column.getName() );
  }

  private ColumnInfo createColumnInfo( String id, String title ) {
    ColumnInfo columnInfo = new ColumnInfo();

    columnInfo.setId( id );
    columnInfo.setTitle( title );

    return columnInfo;
  }
}
