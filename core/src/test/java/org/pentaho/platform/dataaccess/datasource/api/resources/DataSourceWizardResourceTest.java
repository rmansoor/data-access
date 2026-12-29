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
 * Copyright (c) 2002-2018 Hitachi Vantara.  All rights reserved.
 */

package org.pentaho.platform.dataaccess.datasource.api.resources;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.api.repository2.unified.UnifiedRepositoryAccessDeniedException;
import org.pentaho.platform.dataaccess.datasource.api.DataSourceWizardService;
import org.pentaho.platform.plugin.services.importer.PlatformImportException;
import org.pentaho.platform.dataaccess.datasource.beans.LogicalModelSummary;
import org.pentaho.platform.dataaccess.datasource.wizard.service.DatasourceServiceException;
import org.pentaho.platform.dataaccess.datasource.wizard.service.messages.Messages;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;
import org.pentaho.platform.web.http.api.resources.JaxbList;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

import java.io.FileNotFoundException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static junit.framework.Assert.fail;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.times;

public class DataSourceWizardResourceTest {

  private static DataSourceWizardResource dataSourceWizardResource;

  private class DataSourceWizardResourceMock extends DataSourceWizardResource {
    @Override protected DataSourceWizardService createDataSourceWizardService() {
      return mock( DataSourceWizardService.class );
    }
  }

  @Before
  public void setUp() {
    dataSourceWizardResource = spy( new DataSourceWizardResourceMock() );
  }

  @After
  public void cleanup() {
    dataSourceWizardResource = null;
  }

  @Test
  public void testDownload() throws Exception {
    Response mockResponse = mock( Response.class );
    Map<String, InputStream> mockFileData = mock( Map.class );

    doReturn( mockFileData ).when( dataSourceWizardResource.service ).doGetDSWFilesAsDownload( "dswId" );
    doReturn( mockResponse ).when( dataSourceWizardResource ).createAttachment( mockFileData, "dswId" );

    Response response = dataSourceWizardResource.downloadDsw( "dswId" );

    verify( dataSourceWizardResource, times( 1 ) ).downloadDsw( "dswId" );
    assertEquals( mockResponse, response );
  }

  @Test
  public void testDownloadError() throws Exception {
    Response mockResponse = mock( Response.class );

    //Test 1
    PentahoAccessControlException mockPentahoAccessControlException = mock( PentahoAccessControlException.class );
    doThrow( mockPentahoAccessControlException ).when( dataSourceWizardResource.service ).doGetDSWFilesAsDownload(
        "dswId" );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildUnauthorizedResponse();

    Response response = dataSourceWizardResource.downloadDsw( "dswId" );
    assertEquals( mockResponse, response );

    verify( dataSourceWizardResource, times( 1 ) ).downloadDsw( "dswId" );
  }

  @Test
  public void testRemove() throws Exception {
    Response mockResponse = mock( Response.class );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildOkResponse();

    Response response = dataSourceWizardResource.remove( "dswId" );

    verify( dataSourceWizardResource, times( 1 ) ).remove( "dswId" );
    assertEquals( mockResponse, response );
  }

  @Test
  public void testRemoveError() throws Exception {
    Response mockResponse = mock( Response.class );

    //Test 1
    PentahoAccessControlException mockPentahoAccessControlException = mock( PentahoAccessControlException.class );
    doThrow( mockPentahoAccessControlException ).when( dataSourceWizardResource.service ).removeDSW( "dswId" );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildUnauthorizedResponse();

    try {
      Response response = dataSourceWizardResource.remove( "dswId" );
      fail( "should have thrown an exception" );
    } catch ( Exception e ) {
      //good
    }
    verify( dataSourceWizardResource, times( 1 ) ).remove( "dswId" );
  }

  @Test
  public void testGetDSWDatasourceIds() throws Exception {
    List<String> mockDSWDatasources = mock( List.class );
    JaxbList<String> mockJaxbList = mock( JaxbList.class );
    doReturn( mockDSWDatasources ).when( dataSourceWizardResource.service ).getDSWDatasourceIds();
    doReturn( mockJaxbList ).when( dataSourceWizardResource ).createNewJaxbList( mockDSWDatasources );

    JaxbList<String> response = dataSourceWizardResource.getDSWDIds();

    verify( dataSourceWizardResource, times( 1 ) ).getDSWDIds();
    assertEquals( mockJaxbList, response );
  }

  @Test
  public void testPublishDsw() throws Exception {
    String domainId = "domainId";
    InputStream metadataFile = mock( InputStream.class );
    boolean overwrite = false;
    boolean checkConnection = false;
    Response mockResponse = mock( Response.class );
    doReturn( "dswId" ).when( dataSourceWizardResource.service ).publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildOkResponse( "dswId" );

    Response response = dataSourceWizardResource.publishDsw( domainId, metadataFile, overwrite, checkConnection, null );

    verify( dataSourceWizardResource, times( 1 ) ).publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    assertEquals( mockResponse, response );
  }

  @Test
  public void publishDswFromTemp() throws Exception {
    String domainId = "domainId";
    MetadataTempFilesListDto dto = new MetadataTempFilesListDto( );
    dto.setXmiFileName( "fileName" );
    String fileList = "{xmiFileName :fileList}";
    InputStream metadataFile = mock( InputStream.class );
    boolean overwrite = false;
    boolean checkConnection = false;
    Response mockResponse = mock( Response.class );
    doReturn( "dswId" ).when( dataSourceWizardResource.service ).publishDswFromTemp( eq(domainId), any(), eq(overwrite), eq(checkConnection), eq(null ) );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildOkResponse( "dswId" );

    Response response = dataSourceWizardResource.publishDswFromTemp( domainId, fileList, overwrite, checkConnection, null );

    verify( dataSourceWizardResource, times( 1 ) ).publishDswFromTemp( domainId, fileList, overwrite, checkConnection, null );
    assertEquals( mockResponse, response );
  }

  @Test
  public void testPublishDswError() throws Exception {
    String domainId = "domainId";
    InputStream metadataFile = mock( InputStream.class );
    boolean overwrite = false;
    boolean checkConnection = false;
    Response mockResponse = mock( Response.class );

    //Test 1
    PentahoAccessControlException mockPentahoAccessControlException = mock( PentahoAccessControlException.class );
    doThrow( mockPentahoAccessControlException ).when( dataSourceWizardResource.service ).publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildUnauthorizedResponse();

    Response response = dataSourceWizardResource.publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    assertEquals( mockResponse, response );

    //Test 2
    IllegalArgumentException mockIllegalArgumentException = mock( IllegalArgumentException.class );
    doThrow( mockIllegalArgumentException ).when( dataSourceWizardResource.service ).publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildBadRequestResponse( nullable( String.class ) );

    response = dataSourceWizardResource.publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    assertEquals( mockResponse, response );

    //Test 3
    DataSourceWizardService.DswPublishValidationException mockDataSourceWizardServiceDswPublishValidationException = mock( DataSourceWizardService.DswPublishValidationException.class );
    doThrow( mockDataSourceWizardServiceDswPublishValidationException ).when( dataSourceWizardResource.service ).publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildConfilictResponse( nullable( String.class ) );

    response = dataSourceWizardResource.publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    assertEquals( mockResponse, response );

    //Test 4
    RuntimeException mockException = mock( RuntimeException.class );
    doThrow( mockException ).when( dataSourceWizardResource.service ).publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    doReturn( mockResponse ).when( dataSourceWizardResource ).buildServerErrorResponse();

    response = dataSourceWizardResource.publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
    assertEquals( mockResponse, response );

    verify( dataSourceWizardResource, times( 4 ) ).publishDsw( domainId, metadataFile, overwrite, checkConnection, null );
  }

  @Test
  public void doGetAnalysisAcl() throws Exception {
    String domainId = "domainId";

    doReturn( new RepositoryFileAclDto() ).when( dataSourceWizardResource.service ).getDSWAcl( domainId );

    dataSourceWizardResource.doGetDSWAcl( domainId ); // no exception thrown

    //
    doThrow( new PentahoAccessControlException() ).when( dataSourceWizardResource.service ).getDSWAcl( domainId );

    try {
      dataSourceWizardResource.doGetDSWAcl( domainId );
      fail();
    } catch ( WebApplicationException e ) {
      assertEquals( Response.Status.UNAUTHORIZED.getStatusCode(), e.getResponse().getStatus() );
    }

    //
    doThrow( new FileNotFoundException() ).when( dataSourceWizardResource.service ).getDSWAcl( domainId );

    try {
      dataSourceWizardResource.doGetDSWAcl( domainId );
      fail();
    } catch ( WebApplicationException e ) {
      assertEquals( Response.Status.CONFLICT.getStatusCode(), e.getResponse().getStatus() );
    }
  }

  @Test
  public void doSetMetadataAcl() throws Exception {
    String domainId = "domainId";

    Response response = dataSourceWizardResource.doSetDSWAcl( domainId, null );
    assertEquals( Response.Status.OK.getStatusCode(), response.getStatus() );

    //
    doThrow( new PentahoAccessControlException() ).when( dataSourceWizardResource.service ).setDSWAcl( domainId, null );

    response = dataSourceWizardResource.doSetDSWAcl( domainId, null );
    assertEquals( Response.Status.UNAUTHORIZED.getStatusCode(), response.getStatus() );

    //
    doThrow( new FileNotFoundException() ).when( dataSourceWizardResource.service ).setDSWAcl( domainId, null );

    response = dataSourceWizardResource.doSetDSWAcl( domainId, null );
    assertEquals( Response.Status.CONFLICT.getStatusCode(), response.getStatus() );
  }

  @Test
  public void testLogicalModelsAreListedWithThreeMembers() throws Exception {
    doReturn( java.util.Arrays.asList( new LogicalModelSummary( "sales.xmi", "BV_ORDERS", "Orders \"2026\"" ) ) )
      .when( dataSourceWizardResource.service ).getLogicalModels( "analyzer" );
    Response response = dataSourceWizardResource.getLogicalModels( "analyzer" );
    assertEquals( 200, response.getStatus() );
    assertEquals( "[{\"domainId\":\"sales.xmi\",\"modelId\":\"BV_ORDERS\",\"modelName\":\"Orders \\\"2026\\\"\"}]",
      response.getEntity() );
  }

  @Test
  public void testLogicalModelsWithoutAContextCountAsEmpty() throws Exception {
    doReturn( java.util.Collections.emptyList() ).when( dataSourceWizardResource.service ).getLogicalModels( "" );
    assertEquals( "[]", dataSourceWizardResource.getLogicalModels( null ).getEntity() );
  }

  @Test
  public void testLogicalModelsWithoutPermissionAre403AndOtherFailuresAre500() throws Exception {
    doThrow( new DatasourceServiceException(
      Messages.getErrorString( "DatasourceServiceImpl.ERROR_0001_PERMISSION_DENIED" ) ) )
      .when( dataSourceWizardResource.service ).getLogicalModels( "analyzer" );
    Response response = dataSourceWizardResource.getLogicalModels( "analyzer" );
    assertEquals( 403, response.getStatus() );
    assertEquals( Refusals.MESSAGE, response.getEntity() );

    doThrow( new DatasourceServiceException( "the repository is down" ) )
      .when( dataSourceWizardResource.service ).getLogicalModels( "reporting" );
    assertEquals( 500, dataSourceWizardResource.getLogicalModels( "reporting" ).getStatus() );
  }

  @Test
  public void testDeleteLogicalModel() throws Exception {
    doReturn( true ).when( dataSourceWizardResource.service ).deleteLogicalModel( "sales.xmi", "Orders" );
    Response response = dataSourceWizardResource.deleteLogicalModel( "sales.xmi", "Orders" );
    assertEquals( 204, response.getStatus() );
    assertNull( response.getEntity() );
  }

  @Test
  public void testDeleteLogicalModelRefused() throws Exception {
    doReturn( false ).when( dataSourceWizardResource.service ).deleteLogicalModel( "sales.xmi", "Orders" );
    Response response = dataSourceWizardResource.deleteLogicalModel( "sales.xmi", "Orders" );
    assertEquals( 403, response.getStatus() );
    assertEquals( Refusals.MESSAGE, response.getEntity() );
  }

  @Test
  public void testDeleteLogicalModelRefusedByTheRepositoryNamesThePermission() throws Exception {
    doThrow( new DatasourceServiceException( "wrapped",
      new UnifiedRepositoryAccessDeniedException( "only with permission to delete it" ) ) )
      .when( dataSourceWizardResource.service ).deleteLogicalModel( "sales.xmi", "Orders" );
    Response response = dataSourceWizardResource.deleteLogicalModel( "sales.xmi", "Orders" );
    assertEquals( 403, response.getStatus() );
    assertEquals( "{\"error\":\"only with permission to delete it\"}", response.getEntity() );
  }

  @Test
  public void testDeleteLogicalModelNeedsBothParameters() throws Exception {
    assertEquals( 400, dataSourceWizardResource.deleteLogicalModel( "sales.xmi", null ).getStatus() );
    assertEquals( 400, dataSourceWizardResource.deleteLogicalModel( null, "Orders" ).getStatus() );
    assertEquals( 400, dataSourceWizardResource.deleteLogicalModel( "", "" ).getStatus() );
    verify( dataSourceWizardResource.service, never() ).deleteLogicalModel( nullable( String.class ), nullable( String.class ) );
  }

  /** The script of the old module calls these two URLs; the routes must be the ones it builds. */
  @Test
  public void testTheReplacementScriptCallsTheseRoutes() throws Exception {
    String script = new String( java.nio.file.Files.readAllBytes( java.nio.file.Paths.get(
      "../assemblies/data-access-plugin/src/main/resources/resources/gwt/DatasourceEditor.nocache.js" ) ),
      java.nio.charset.StandardCharsets.UTF_8 );
    assertTrue( script.contains( "datasource/dsw/" ) );
    assertTrue( script.contains( "'logicalModels?context='" ) );
    assertTrue( script.contains( "'logicalModels?domainId='" ) );
    assertEquals( "/data-access/api/datasource/dsw",
      DataSourceWizardResource.class.getAnnotation( jakarta.ws.rs.Path.class ).value() );
    assertEquals( "/logicalModels", DataSourceWizardResource.class
      .getMethod( "getLogicalModels", String.class ).getAnnotation( jakarta.ws.rs.Path.class ).value() );
    assertEquals( "/logicalModels", DataSourceWizardResource.class
      .getMethod( "deleteLogicalModel", String.class, String.class ).getAnnotation( jakarta.ws.rs.Path.class ).value() );
  }

  @Test
  public void testADownloadOrRemovalTheRepositoryRefusesAnswers403WithTheMissingPermission() throws Exception {
    doThrow( new UnifiedRepositoryAccessDeniedException( "only with permission to read it" ) )
      .when( dataSourceWizardResource.service ).doGetDSWFilesAsDownload( "dswId" );
    Response download = dataSourceWizardResource.downloadDsw( "dswId" );
    assertEquals( 403, download.getStatus() );
    assertEquals( "{\"error\":\"only with permission to read it\"}", download.getEntity() );

    doThrow( new UnifiedRepositoryAccessDeniedException( "only with permission to delete it" ) )
      .when( dataSourceWizardResource.service ).removeDSW( "dswId" );
    for ( Response removal : new Response[] { dataSourceWizardResource.remove( "dswId" ),
      dataSourceWizardResource.doRemoveMetadata( "dswId" ) } ) {
      assertEquals( 403, removal.getStatus() );
      assertEquals( "{\"error\":\"only with permission to delete it\"}", removal.getEntity() );
    }
  }

  @Test
  public void testAPublishTheUserMayNotMakeAnswers403WithTheMessage() throws Exception {
    InputStream xmi = mock( InputStream.class );
    doThrow( new PlatformImportException( "no rights", PlatformImportException.PUBLISH_USERNAME_PASSWORD_FAIL ) )
      .when( dataSourceWizardResource.service ).publishDsw( "d", xmi, true, false, null );
    Response response = dataSourceWizardResource.publishDsw( "d", xmi, true, false, null );
    assertEquals( 403, response.getStatus() );
    assertEquals( "no rights", response.getEntity() );

    doThrow( new PlatformImportException( "other", PlatformImportException.PUBLISH_GENERAL_ERROR ) )
      .when( dataSourceWizardResource.service ).publishDsw( "d", xmi, false, false, null );
    assertEquals( 500, dataSourceWizardResource.publishDsw( "d", xmi, false, false, null ).getStatus() );
  }
}
