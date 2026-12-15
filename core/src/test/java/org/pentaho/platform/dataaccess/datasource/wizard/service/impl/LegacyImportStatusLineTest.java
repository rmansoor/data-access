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

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Response;

import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.test.JerseyTest;
import org.glassfish.jersey.test.grizzly.GrizzlyTestContainerFactory;
import org.glassfish.jersey.test.spi.TestContainerFactory;
import org.junit.Test;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.dataaccess.datasource.api.AnalysisService;
import org.pentaho.platform.dataaccess.datasource.api.MetadataService;
import org.pentaho.platform.dataaccess.datasource.api.resources.MetadataResource;
import org.pentaho.platform.plugin.services.importer.PlatformImportException;
import org.pentaho.platform.web.http.api.resources.FileResource;
import org.springframework.context.support.GenericApplicationContext;

/**
 * The status lines of the legacy imports as they go over the wire, read raw and by a strict client (CWBA-338).
 */
public class LegacyImportStatusLineTest extends JerseyTest {

  private static final String BOUNDARY = "b338";

  private MetadataService metadata;
  private AnalysisService analysis;

  @Override
  protected TestContainerFactory getTestContainerFactory() {
    return new GrizzlyTestContainerFactory();
  }

  @Override
  protected Application configure() {
    forceSet( "jersey.config.test.container.port", "0" );
    metadata = mock( MetadataService.class );
    analysis = mock( AnalysisService.class );
    FileResource files = mock( FileResource.class );
    doReturn( Response.ok( "/ \\" ).build() ).when( files ).doGetReservedCharactersDisplay();
    MetadataDatasourceService metadataEndpoint = new MetadataDatasourceService() {
      @Override
      protected MetadataResource createMetadataResource() {
        return new MetadataResource() {
          @Override
          protected MetadataService createMetadataService() {
            return metadata;
          }

          @Override
          protected FileResource createFileResource() {
            return files;
          }
        };
      }
    };
    AnalysisDatasourceService analysisEndpoint = new AnalysisDatasourceService() {
      @Override
      protected AnalysisService createAnalysisService() {
        return analysis;
      }
    };
    // Jersey's Spring support is on the classpath and looks for a context
    GenericApplicationContext context = new GenericApplicationContext();
    context.refresh();
    return new ResourceConfig().property( "contextConfig", context ).register( MultiPartFeature.class )
      .register( metadataEndpoint ).register( analysisEndpoint );
  }

  @Test
  public void metadataImportSucceeds() throws Exception {
    assertAnswer( 200, "3", "PUT", "data-access/api/metadata/import" );
    assertAnswer( 200, "3", "POST", "data-access/api/metadata/postimport" );
  }

  @Test
  public void metadataImportFails() throws Exception {
    metadataFails( new PlatformImportException( "exists", PlatformImportException.PUBLISH_SCHEMA_EXISTS_ERROR ) );
    assertAnswer( 409, "8", "PUT", "data-access/api/metadata/import" );
    assertAnswer( 200, "8", "POST", "data-access/api/metadata/postimport" );

    metadataFails( new PlatformImportException( "broken", PlatformImportException.PUBLISH_GENERAL_ERROR ) );
    assertAnswer( 500, "2", "PUT", "data-access/api/metadata/import" );
    assertAnswer( 200, "2", "POST", "data-access/api/metadata/postimport" );

    metadataFails( new PlatformImportException( "name", PlatformImportException.PUBLISH_PROHIBITED_SYMBOLS_ERROR ) );
    assertEquals( 400, send( "PUT", "data-access/api/metadata/import" ).statusCode() );
    assertAnswer( 200, "10", "POST", "data-access/api/metadata/postimport" );

    metadataFails( new PentahoAccessControlException( "no" ) );
    assertEquals( 500, send( "PUT", "data-access/api/metadata/import" ).statusCode() );
    assertAnswer( 200, "500", "POST", "data-access/api/metadata/postimport" );
  }

  @Test
  public void analysisImport() throws Exception {
    assertAnswer( 200, "3", "PUT", "data-access/api/mondrian/putSchema" );
    assertAnswer( 200, "3", "POST", "data-access/api/mondrian/postAnalysis" );

    analysisFails( new PlatformImportException( "exists", PlatformImportException.PUBLISH_XMLA_CATALOG_EXISTS ) );
    assertAnswer( 409, "7", "PUT", "data-access/api/mondrian/putSchema" );
    assertAnswer( 200, "7", "POST", "data-access/api/mondrian/postAnalysis" );

    analysisFails( new PentahoAccessControlException( "no" ) );
    assertAnswer( 403, "5", "PUT", "data-access/api/mondrian/putSchema" );
    assertAnswer( 200, "5", "POST", "data-access/api/mondrian/postAnalysis" );
  }

  private void metadataFails( Exception e ) throws Exception {
    doThrow( e ).when( metadata ).importMetadataDatasource( any(), any(), any(), anyBoolean(), any(), any(), any() );
  }

  private void analysisFails( Exception e ) throws Exception {
    doThrow( e ).when( analysis ).putMondrianSchema( any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(),
      any(), any() );
  }

  private void assertAnswer( int status, String body, String method, String path ) throws Exception {
    HttpResponse<String> answer = send( method, path );
    assertEquals( status, answer.statusCode() );
    assertEquals( body, answer.body() );
  }

  /** Checks the raw status line, then sends it again with java.net.http, which refuses a malformed one. */
  private HttpResponse<String> send( String method, String path ) throws Exception {
    URI uri = getBaseUri().resolve( path );
    String statusLine = rawStatusLine( method, uri );
    HttpResponse<String> answer = HttpClient.newHttpClient().send( HttpRequest.newBuilder( uri )
      .version( HttpClient.Version.HTTP_1_1 )
      .header( "Content-Type", "multipart/form-data; boundary=" + BOUNDARY )
      .method( method, HttpRequest.BodyPublishers.ofString( form() ) ).build(), HttpResponse.BodyHandlers.ofString() );
    assertEquals( "HTTP/1.1 " + answer.statusCode() + " ", statusLine.replaceFirst( "^(HTTP/1\\.1 \\d{3} ).+$", "$1" ) );
    return answer;
  }

  private static String rawStatusLine( String method, URI uri ) throws Exception {
    byte[] body = form().getBytes( StandardCharsets.UTF_8 );
    try ( Socket socket = new Socket( uri.getHost(), uri.getPort() ) ) {
      socket.setSoTimeout( 10000 );
      socket.getOutputStream().write( ( method + " " + uri.getPath() + " HTTP/1.1\r\nHost: " + uri.getAuthority()
        + "\r\nContent-Type: multipart/form-data; boundary=" + BOUNDARY + "\r\nContent-Length: " + body.length
        + "\r\nConnection: close\r\n\r\n" ).getBytes( StandardCharsets.US_ASCII ) );
      socket.getOutputStream().write( body );
      socket.getOutputStream().flush();
      InputStream in = socket.getInputStream();
      return new BufferedReader( new InputStreamReader( in, StandardCharsets.US_ASCII ) ).readLine();
    }
  }

  private static String form() {
    return part( "domainId", null, "steel-wheels" ) + part( "overwrite", null, "false" )
      + part( "metadataFile", "metadata.xmi", "<xmi/>" ) + part( "uploadAnalysis", "schema.xml", "<Schema/>" )
      + "--" + BOUNDARY + "--\r\n";
  }

  private static String part( String name, String file, String value ) {
    return "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"" + name + "\""
      + ( file == null ? "" : "; filename=\"" + file + "\"" ) + "\r\n\r\n" + value + "\r\n";
  }
}
