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

package org.pentaho.platform.dataaccess.datasource.api.resources;

import static junit.framework.Assert.fail;
import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.*;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.api.repository.RepositoryException;
import org.pentaho.platform.api.repository2.unified.UnifiedRepositoryAccessDeniedException;
import org.pentaho.platform.dataaccess.datasource.api.AnalysisService;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.pentaho.platform.plugin.services.importer.PlatformImportException;
import org.pentaho.platform.web.http.api.resources.JaxbList;

import org.glassfish.jersey.media.multipart.FormDataContentDisposition;

public class AnalysisResourceTest {

  private static AnalysisResource analysisResource;

  private class AnalysisResourceMock extends AnalysisResource {
    @Override protected AnalysisService createAnalysisService() {
      return mock( AnalysisService.class );
    }
  }

  @Before
  public void setUp() {
    analysisResource = spy( new AnalysisResourceMock() );
  }

  @After
  public void cleanup() {
    analysisResource = null;
  }

  @Test
  public void testDoGetAnalysisFilesAsDownload() throws Exception {
    Response mockResponse = mock( Response.class );
    Map<String, InputStream> mockFileData = mock( Map.class );

    doReturn( mockFileData ).when( analysisResource.service ).doGetAnalysisFilesAsDownload( "analysisId" );
    doReturn( mockResponse ).when( analysisResource ).createAttachment( mockFileData, "analysisId" );

    Response response = analysisResource.downloadSchema( "analysisId" );

    verify( analysisResource, times( 1 ) ).downloadSchema(  "analysisId" );
    assertEquals( mockResponse, response );
  }

  @Test
  public void testDoGetAnalysisFilesAsDownloadError() throws Exception {
    //Test 1
    PentahoAccessControlException mockException = mock( PentahoAccessControlException.class );
    RepositoryException repositoryException = mock( RepositoryException.class );
    doThrow( mockException ).doThrow( repositoryException ).when( analysisResource.service ).doGetAnalysisFilesAsDownload( "analysisId" );

    try {
      Response response = analysisResource.downloadSchema( "analysisId" );
      fail( "Should have gotten a WebApplicationException" );
    } catch ( WebApplicationException e ) {
      // Good
    }

    try {
      Response response = analysisResource.downloadSchema( "analysisId" );
      fail( "Should have gotten a WebApplicationException" );
    } catch ( WebApplicationException e ) {
      // Good
    }

    verify( analysisResource, times( 2 ) ).downloadSchema( "analysisId" );
  }

  @Test
  public void testdeleteSchema() throws Exception {
    Response mockResponse = mock( Response.class );

    doNothing().when( analysisResource.service ).removeAnalysis( "analysisId" );
    doReturn( mockResponse ).when( analysisResource ).buildOkResponse();

    Response response = analysisResource.deleteSchema( "analysisId" );

    verify( analysisResource, times( 1 ) ).deleteSchema( "analysisId" );
    assertEquals( mockResponse, response );
  }

  @Test
  public void testdeleteSchemaError() throws Exception {
    Response mockResponse = mock( Response.class );

    //Test 1
    PentahoAccessControlException mockException = mock( PentahoAccessControlException.class );
    doThrow( mockException ).when( analysisResource.service ).removeAnalysis( "analysisId" );

    try {
      Response response = analysisResource.deleteSchema( "analysisId" );
      fail( "should have gotten a WebApplicationException" );
    } catch ( WebApplicationException e ) {
      // Good
    }

    verify( analysisResource, times( 1 ) ).deleteSchema( "analysisId" );
  }

  @Test
  public void testGetAnalysisDatasourceIds() throws Exception {
    List<String> mockDSWDatasourceIds = mock( List.class );
    JaxbList<String> mockJaxbList = mock( JaxbList.class );
    doReturn( mockDSWDatasourceIds ).when( analysisResource.service ).getAnalysisDatasourceIds();
    doReturn( mockJaxbList ).when( analysisResource ).createNewJaxbList( mockDSWDatasourceIds );

    JaxbList<String> response = analysisResource.getSchemaIds();

    verify( analysisResource, times( 1 ) ).getSchemaIds();
    assertEquals( mockJaxbList, response );
  }

  @Test
  public void testImportAnalysisDatasource() throws Exception {
    Response mockResponse = mock( Response.class );

    InputStream uploadAnalysis = mock( InputStream.class );
    FormDataContentDisposition schemaFileInfo = mock( FormDataContentDisposition.class );
    String catalogName = "catalogName";
    String origCatalogName = "origCatalogName";
    String datasourceName = "datasourceName";
    String overwrite = "overwrite";
    String xmlaEnabledFlag = "xmlaEnabledFlag";
    String parameters = "parameters";

    doNothing().when( analysisResource.service ).putMondrianSchema( uploadAnalysis, schemaFileInfo, catalogName,
        origCatalogName, datasourceName,
        true, true, parameters, null );

    Response response = analysisResource.putSchema( catalogName, uploadAnalysis, schemaFileInfo, catalogName,
        origCatalogName,
        Boolean.valueOf( overwrite ), Boolean.valueOf( xmlaEnabledFlag ), parameters, null );

    verify( analysisResource, times( 1 ) ).putSchema( catalogName, uploadAnalysis, schemaFileInfo, catalogName,
        origCatalogName,
        Boolean.valueOf( overwrite ), Boolean.valueOf( xmlaEnabledFlag ), parameters, null );
    assertEquals( 201, response.getStatus() );
  }

  @Test
  public void testImportAnalysisDatasourceError() throws Exception {
    Response mockResponse = mock( Response.class );

    InputStream uploadAnalysis = mock( InputStream.class );
    FormDataContentDisposition schemaFileInfo = mock( FormDataContentDisposition.class );
    String catalogName = "catalogName";
    String origCatalogName = "origCatalogName";
    String datasourceName = "datasourceName";
    String overwrite = "overwrite";
    String xmlaEnabledFlag = "xmlaEnabledFlag";
    String parameters = "parameters";

    //Test 1
    PentahoAccessControlException mockPentahoAccessControlException = mock( PentahoAccessControlException.class );
    doThrow( mockPentahoAccessControlException ).when( analysisResource.service ).putMondrianSchema( uploadAnalysis, schemaFileInfo, catalogName, origCatalogName, datasourceName,
        false, false, parameters, null );
    doReturn( mockResponse ).when( analysisResource ).buildOkResponse( "5" );

    Response response = analysisResource.importMondrianSchema( uploadAnalysis, schemaFileInfo, catalogName, origCatalogName, datasourceName,
        overwrite, xmlaEnabledFlag, parameters, null );
    assertEquals( mockResponse, response );

    //Test 2
    PlatformImportException mockPlatformImportException = mock( PlatformImportException.class );
    doThrow( mockPlatformImportException ).when( analysisResource.service ).putMondrianSchema( uploadAnalysis, schemaFileInfo, catalogName, origCatalogName, datasourceName,
        true, true, parameters, null );
    doReturn( mockResponse ).when( analysisResource ).buildOkResponse( "0" );

    response = analysisResource.importMondrianSchema( uploadAnalysis, schemaFileInfo, catalogName, origCatalogName, datasourceName,
      overwrite, xmlaEnabledFlag, parameters, null );
    assertEquals( mockResponse, response );

    //Test 3
    RuntimeException mockException = mock( RuntimeException.class );
    doThrow( mockException ).when( analysisResource.service ).putMondrianSchema( uploadAnalysis, schemaFileInfo, catalogName, origCatalogName, datasourceName,
        true, true, parameters, null );
    doReturn( mockResponse ).when( analysisResource ).buildOkResponse( "2" );

    response = analysisResource.importMondrianSchema( uploadAnalysis, schemaFileInfo, catalogName, origCatalogName, datasourceName,
      overwrite, xmlaEnabledFlag, parameters, null );
    assertEquals( mockResponse, response );

    verify( analysisResource, times( 3 ) ).importMondrianSchema( uploadAnalysis, schemaFileInfo, catalogName, origCatalogName, datasourceName,
        overwrite, xmlaEnabledFlag, parameters, null );
  }

  private static MondrianCatalogServiceException denied( String message ) {
    return new MondrianCatalogServiceException( message, MondrianCatalogServiceException.Reason.ACCESS_DENIED );
  }

  @Test
  public void testADownloadTheUserMayNotReadAnswers403WithTheMissingPermission() throws Exception {
    doThrow( new UnifiedRepositoryAccessDeniedException( "only with permission to read it" ) ).when( analysisResource.service )
      .doGetAnalysisFilesAsDownload( "sales" );
    for ( Response response : new Response[] { analysisResource.downloadSchema( "sales" ),
      analysisResource.doGetAnalysisFilesAsDownload( "sales" ) } ) {
      assertEquals( 403, response.getStatus() );
      assertEquals( "application/json", response.getMediaType().toString() );
      assertEquals( "{\"error\":\"only with permission to read it\"}", response.getEntity() );
    }
  }

  @Test
  public void testTheMessageOfARefusalIsEscaped() throws Exception {
    doThrow( new UnifiedRepositoryAccessDeniedException( "model \"a\\b\"\n" ) ).when( analysisResource.service )
      .doGetAnalysisFilesAsDownload( "sales" );
    assertEquals( "{\"error\":\"model \\\"a\\\\b\\\"\\n\"}", analysisResource.downloadSchema( "sales" ).getEntity() );
  }

  @Test
  public void testRemovingAModelAnswersInJson() throws Exception {
    doThrow( denied( "You may delete the analysis model sales only with permission to delete it." ) )
      .when( analysisResource.service ).removeAnalysis( "sales" );
    doThrow( new MondrianCatalogServiceException( "MondrianCatalogHelper.ERROR_0015: Catalog gone not found" ) )
      .when( analysisResource.service ).removeAnalysis( "gone" );
    doThrow( new MondrianCatalogServiceException( "disk full" ) ).when( analysisResource.service ).removeAnalysis( "broken" );
    doThrow( new PentahoAccessControlException() ).when( analysisResource.service ).removeAnalysis( "nobody" );

    for ( boolean post : new boolean[] { false, true } ) {
      Response forbidden = post ? analysisResource.doRemoveAnalysis( "sales" ) : analysisResource.deleteSchema( "sales" );
      assertEquals( 403, forbidden.getStatus() );
      assertEquals( "{\"error\":\"You may delete the analysis model sales only with permission to delete it.\"}",
        forbidden.getEntity() );
      Response missing = post ? analysisResource.doRemoveAnalysis( "gone" ) : analysisResource.deleteSchema( "gone" );
      assertEquals( 404, missing.getStatus() );
      Response failed = post ? analysisResource.doRemoveAnalysis( "broken" ) : analysisResource.deleteSchema( "broken" );
      assertEquals( 500, failed.getStatus() );
    }
    assertEquals( 401, analysisResource.doRemoveAnalysis( "nobody" ).getStatus() );
    try {
      analysisResource.deleteSchema( "nobody" );
      fail();
    } catch ( WebApplicationException e ) {
      assertEquals( 401, e.getResponse().getStatus() );
    }
  }

  @Test
  public void testAnUploadTheUserMayNotMakeAnswers403WithTheMessage() throws Exception {
    InputStream stream = mock( InputStream.class );
    FormDataContentDisposition info = mock( FormDataContentDisposition.class );
    doThrow( new PlatformImportException( "not allowed", PlatformImportException.PUBLISH_USERNAME_PASSWORD_FAIL ) )
      .when( analysisResource.service ).putMondrianSchema( any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), any(), any() );
    Response response = analysisResource.putSchema( "sales", stream, info, null, "ds", true, false, null, null );
    assertEquals( 403, response.getStatus() );
    assertEquals( "not allowed", response.getEntity() );

    doThrow( denied( "no rights" ) ).when( analysisResource.service )
      .putMondrianSchema( any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), any(), any() );
    response = analysisResource.putSchema( "sales", stream, info, null, "ds", true, false, null, null );
    assertEquals( 403, response.getStatus() );
    assertEquals( "no rights", response.getEntity() );

    // the older form answers its status number: 5, authorization error
    response = analysisResource.importMondrianSchema( stream, info, "sales", null, "ds", "true", "false", null, null );
    assertEquals( "5", response.getEntity() );
  }

  @Test
  public void testTheFileMayComeUnderEitherFieldName() throws Exception {
    InputStream documented = mock( InputStream.class );
    InputStream old = mock( InputStream.class );
    FormDataContentDisposition documentedInfo = mock( FormDataContentDisposition.class );
    FormDataContentDisposition oldInfo = mock( FormDataContentDisposition.class );

    analysisResource.putSchema( "sales", null, null, old, oldInfo, null, "ds", null, null, null, null );
    verify( analysisResource.service ).putMondrianSchema( old, oldInfo, "sales", null, "ds", false, false, null, null );

    analysisResource.putSchema( "sales", documented, documentedInfo, old, oldInfo, null, "ds", true, true, null, null );
    verify( analysisResource.service ).putMondrianSchema( documented, documentedInfo, "sales", null, "ds", true, true, null, null );
  }
}
