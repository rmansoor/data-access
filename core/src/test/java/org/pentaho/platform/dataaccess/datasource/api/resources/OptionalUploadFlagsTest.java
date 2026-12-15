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

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import jakarta.ws.rs.core.Application;

import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.test.JerseyTest;
import org.glassfish.jersey.test.grizzly.GrizzlyTestContainerFactory;
import org.glassfish.jersey.test.spi.TestContainerFactory;
import org.junit.Test;
import org.pentaho.platform.dataaccess.datasource.api.DataSourceWizardService;
import org.pentaho.platform.dataaccess.datasource.api.MetadataService;
import org.springframework.context.support.GenericApplicationContext;

/**
 * Uploads over HTTP that leave out their yes/no fields: left out means no (CWBA-410).
 */
public class OptionalUploadFlagsTest extends JerseyTest {

  private static final String BOUNDARY = "b410";
  private static final String METADATA = "data-access/api/datasource/metadata/domain/Sales";
  private static final String WIZARD = "data-access/api/datasource/dsw/import";

  private MetadataService metadata;
  private DataSourceWizardService wizard;

  @Override
  protected TestContainerFactory getTestContainerFactory() {
    return new GrizzlyTestContainerFactory();
  }

  @Override
  protected Application configure() {
    forceSet( "jersey.config.test.container.port", "0" );
    metadata = mock( MetadataService.class );
    wizard = mock( DataSourceWizardService.class );
    GenericApplicationContext context = new GenericApplicationContext();
    context.refresh();
    return new ResourceConfig().property( "contextConfig", context ).register( MultiPartFeature.class )
      .register( new MetadataResource() {
        @Override
        protected MetadataService createMetadataService() {
          return metadata;
        }
      } ).register( new DataSourceWizardResource() {
        @Override
        protected DataSourceWizardService createDataSourceWizardService() {
          return wizard;
        }
      } );
  }

  @Test
  public void metadataImportDoesNotOverwriteUnlessAsked() throws Exception {
    assertEquals( 201, put( METADATA, "" ) );
    verify( metadata ).importMetadataDatasource( eq( "Sales" ), any(), any(), eq( false ), any(), any(), any() );
    assertEquals( 201, put( METADATA, part( "overwrite", "true" ) ) );
    verify( metadata ).importMetadataDatasource( eq( "Sales" ), any(), any(), eq( true ), any(), any(), any() );
  }

  @Test
  public void wizardImportDoesNotOverwriteUnlessAsked() throws Exception {
    doReturn( "Sales.xmi" ).when( wizard ).publishDsw( any(), any(), eq( false ), eq( false ), any() );
    assertEquals( 200, put( WIZARD, part( "domainId", "Sales.xmi" ) ) );
    verify( wizard ).publishDsw( eq( "Sales.xmi" ), any(), eq( false ), eq( false ), any() );
  }

  private int put( String path, String form ) throws Exception {
    String file = "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"metadataFile\"; filename=\"Sales.xmi\"\r\n\r\n<XMI/>\r\n";
    return HttpClient.newHttpClient().send( HttpRequest.newBuilder( getBaseUri().resolve( path ) )
      .version( HttpClient.Version.HTTP_1_1 ).header( "Content-Type", "multipart/form-data; boundary=" + BOUNDARY )
      .PUT( HttpRequest.BodyPublishers.ofString( file + form + "--" + BOUNDARY + "--\r\n" ) ).build(),
      HttpResponse.BodyHandlers.ofString() ).statusCode();
  }

  private static String part( String name, String value ) {
    return "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
  }
}
