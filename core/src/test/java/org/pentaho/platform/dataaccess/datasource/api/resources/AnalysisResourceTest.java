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
import jakarta.ws.rs.core.MediaType;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException;
import static org.junit.Assert.assertThrows;
import org.junit.Test;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.api.repository.RepositoryException;
import org.pentaho.platform.api.repository2.unified.UnifiedRepositoryAccessDeniedException;
import org.pentaho.platform.dataaccess.datasource.api.AnalysisService;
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
  public void downloadOfAModelTheUserMayNotReadIsRefused() throws Exception {
    doThrow( new UnifiedRepositoryAccessDeniedException( "only with permission to read it" ) )
      .when( analysisResource.service ).doGetAnalysisFilesAsDownload( "analysisId" );
    Response response = analysisResource.downloadSchema( "analysisId" );
    assertEquals( 403, response.getStatus() );
    assertEquals( "{\"error\":\"only with permission to read it\"}", response.getEntity() );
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

  @Test
  public void aRefusedReplacementAnswers403WithItsMessage() throws Exception {
    String message = "You may replace the analysis model sales only with permission to change and delete it.";
    InputStream upload = mock( InputStream.class );
    doThrow( new PlatformImportException( message, PlatformImportException.PUBLISH_USERNAME_PASSWORD_FAIL ) )
      .when( analysisResource.service ).putMondrianSchema( any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), any(), any() );
    WebApplicationException e = assertThrows( WebApplicationException.class,
      () -> analysisResource.putSchema( "sales", upload, null, null, null, true, false, null, null ) );
    assertEquals( 403, e.getResponse().getStatus() );
    assertEquals( message, e.getResponse().getEntity() );

    doThrow( new MondrianCatalogServiceException( message, MondrianCatalogServiceException.Reason.ACCESS_DENIED ) )
      .when( analysisResource.service ).putMondrianSchema( any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), any(), any() );
    e = assertThrows( WebApplicationException.class,
      () -> analysisResource.putSchema( "sales", upload, null, null, null, true, false, null, null ) );
    assertEquals( 403, e.getResponse().getStatus() );
    assertEquals( message, e.getResponse().getEntity() );

    assertEquals( "5", analysisResource.importMondrianSchema( upload, null, "sales", null, null, "true", "false", null,
      null ).getEntity() );
  }

  @Test
  public void removingAnswersInJson() throws Exception {
    doThrow( new MondrianCatalogServiceException( "You may delete the analysis "
      + "model sales only with permission to delete it.", MondrianCatalogServiceException.Reason.ACCESS_DENIED ) )
      .when( analysisResource.service ).removeAnalysis( "sales" );
    Response response = analysisResource.doRemoveAnalysis( "sales" );
    assertEquals( 403, response.getStatus() );
    assertEquals( MediaType.APPLICATION_JSON_TYPE, response.getMediaType() );
    assertEquals( "{\"error\":\"You may delete the analysis model sales only with "
      + "permission to delete it.\"}", response.getEntity() );

    doThrow( new MondrianCatalogServiceException( "MondrianCatalogHelper.ERROR_0015 - Catalog other not found" ) )
      .when( analysisResource.service ).removeAnalysis( "other" );
    assertEquals( 404, analysisResource.doRemoveAnalysis( "other" ).getStatus() );

    doThrow( new MondrianCatalogServiceException( "broken" ) ).when( analysisResource.service ).removeAnalysis( "x" );
    assertEquals( 500, analysisResource.doRemoveAnalysis( "x" ).getStatus() );
  }

}
