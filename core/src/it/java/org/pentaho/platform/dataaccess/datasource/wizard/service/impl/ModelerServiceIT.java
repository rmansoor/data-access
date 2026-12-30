/*!
* This program is free software; you can redistribute it and/or modify it under the
* terms of the GNU Lesser General Public License, version 2.1 as published by the Free Software
* Foundation.
*
* You should have received a copy of the GNU Lesser General Public License along with this
* program; if not, you can obtain a copy at http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html
* or from the Free Software Foundation, Inc.,
* 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
*
* This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
* without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
* See the GNU Lesser General Public License for more details.
*
* Copyright (c) 2002-2017 Hitachi Vantara..  All rights reserved.
*/

package org.pentaho.platform.dataaccess.datasource.wizard.service.impl;

import org.junit.AfterClass;
import org.junit.Before;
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

import static junit.framework.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

public class ModelerServiceIT extends DataAccessServiceTestBase {
  private final String TEST_CATALOG_NAME = "TEST_CATALOG_NAME";

  @Before
  public void modelsNameOrdinaryConnections() {
    TestConnections.modelsNameOrdinaryConnections();
  }

  @AfterClass
  public static void resetModelSourceGuard() {
    ModelSourceGuard.use( null );
  }

  // The unified repository the base class registers has no catalog folder of this name, so the rights check and the
  // preparation of the replacement have nothing to do; the ACL-aware metadata repository is not registered.
  @Test
  public void testReplaceCatalogInPlaceDuringSerializeModels() throws Exception {
    when( policy.isAllowed( anyString() ) ).thenReturn( Boolean.TRUE );
    when( pluginResourceLoader.getPluginSetting( (Class) any(), anyString(), anyString() ) )
        .thenReturn( SimpleDataAccessPermissionHandler.class.getName() );
    MondrianCatalog mockCatalog = mock( MondrianCatalog.class );
    when( mondrianCatalogService.getCatalog( anyString(), (IPentahoSession) any() ) ).thenReturn( mockCatalog );

    modelerService.serializeModels( domain, TEST_CATALOG_NAME );

    // the schema replaces the earlier one in the same catalog: the catalog is added once with overwrite, never removed
    verify( mondrianCatalogService, never() ).removeCatalog( anyString(), (IPentahoSession) any() );
    verify( mondrianCatalogService, times( 1 ) ).addCatalog( any( MondrianCatalog.class ), eq( true ),
      (IPentahoSession) any() );
  }

  @Test
  public void testAddCatalogWhenNoneExistsDuringSerializeModels() throws Exception {
    when( policy.isAllowed( anyString() ) ).thenReturn( Boolean.TRUE );
    when( pluginResourceLoader.getPluginSetting( (Class) any(), anyString(), anyString() ) )
        .thenReturn( SimpleDataAccessPermissionHandler.class.getName() );
    when( mondrianCatalogService.getCatalog( anyString(), (IPentahoSession) any() ) ).thenReturn( null );

    modelerService.serializeModels( domain, TEST_CATALOG_NAME );

    verify( mondrianCatalogService, never() ).removeCatalog( anyString(), (IPentahoSession) any() );
    verify( mondrianCatalogService, times( 1 ) ).addCatalog( any( MondrianCatalog.class ), eq( true ),
      (IPentahoSession) any() );
  }

  @Test
  public void domainForCsvDatasource_GeneratedWithCsvDatasourceImportStrategy() throws Exception {
    ModelInfo modelInfo = new ModelInfo();
    ColumnInfo[] columnInfos = new ColumnInfo[] { createColumnInfo( "id", "title" ) };
    modelInfo.setColumns( columnInfos );

    modelerService = spy( modelerService );
    DatabaseMeta dbMeta = mock( DatabaseMeta.class );
    doReturn( dbMeta ).when( modelerService ).getDatabaseMeta();

    TableModelerSource source = mock( TableModelerSource.class );
    doReturn( source ).when( modelerService )
      .createTableModelerSource( any( DatabaseMeta.class ), anyString(), anyString(), anyString() );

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
