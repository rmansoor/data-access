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
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Collections;

import jakarta.ws.rs.core.Application;

import mondrian.olap.Util;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.test.JerseyTest;
import org.glassfish.jersey.test.grizzly.GrizzlyTestContainerFactory;
import org.glassfish.jersey.test.spi.TestContainerFactory;
import org.junit.Before;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.pentaho.metadata.repository.IMetadataDomainRepository;
import org.pentaho.platform.dataaccess.dataset.source.InternalDatabases;
import org.pentaho.platform.dataaccess.dataset.source.ModelSourceGuard;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.repository2.unified.IPlatformImportBundle;
import org.pentaho.platform.plugin.action.mondrian.catalog.IAclAwareMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.IMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalog;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException.Reason;
import org.pentaho.platform.plugin.services.importer.IPlatformImporter;
import org.pentaho.platform.plugin.services.importer.MondrianImportHandler;
import org.pentaho.test.platform.engine.core.MicroPlatform;
import org.springframework.context.support.GenericApplicationContext;

/**
 * Analysis uploads over HTTP, through the platform's own import handler, to the catalog that would be stored (CWBA-346).
 */
public class AnalysisUploadTest extends JerseyTest {

  private static final String BOUNDARY = "b346";
  private static final String CATALOG = "data-access/api/datasource/analysis/catalog/Sales";
  private static final String IMPORT = "data-access/api/datasource/analysis/import";
  private static final String FILE = part( "uploadAnalysis", "Sales.mondrian.xml", "<Schema name=\"Sales\"></Schema>" );
  private static final String OLD_NAME_FILE = FILE.replace( "uploadAnalysis", "uploadInput" );

  private static IAclAwareMondrianCatalogService catalogs;
  private static IAuthorizationPolicy policy;

  @BeforeClass
  public static void startPlatform() throws Exception {
    catalogs = mock( IAclAwareMondrianCatalogService.class );
    policy = mock( IAuthorizationPolicy.class );
    MondrianImportHandler handler = new MondrianImportHandler( Collections.emptyList(), catalogs );
    IPlatformImporter importer = mock( IPlatformImporter.class );
    doAnswer( call -> {
      handler.importFile( call.<IPlatformImportBundle>getArgument( 0 ) );
      return null;
    } ).when( importer ).importFile( any( IPlatformImportBundle.class ) );

    MicroPlatform platform = new MicroPlatform();
    platform.defineInstance( IMetadataDomainRepository.class, mock( IMetadataDomainRepository.class ) );
    platform.defineInstance( IPlatformImporter.class, importer );
    platform.defineInstance( IAuthorizationPolicy.class, policy );
    platform.defineInstance( IMondrianCatalogService.class, catalogs );
    platform.start();

    TestConnections.modelsNameOrdinaryConnections();
  }

  @AfterClass
  public static void forgetConnections() {
    ModelSourceGuard.use( null );
  }

  @Before
  public void allowPublishing() {
    reset( catalogs, policy );
    when( policy.isAllowed( any() ) ).thenReturn( true );
  }

  @Override
  protected TestContainerFactory getTestContainerFactory() {
    return new GrizzlyTestContainerFactory();
  }

  @Override
  protected Application configure() {
    forceSet( "jersey.config.test.container.port", "0" );
    // Jersey's Spring support is on the classpath and looks for a context
    GenericApplicationContext context = new GenericApplicationContext();
    context.refresh();
    return new ResourceConfig().property( "contextConfig", context ).register( MultiPartFeature.class )
      .register( AnalysisResource.class );
  }

  /** The upload of the bug report. */
  @Test
  public void catalogPutStoresTheSchemaWithXmlaOn() throws Exception {
    assertAnswer( 201, "", CATALOG, FILE + part( "datasourceName", "SampleData" ) + part( "overwrite", "true" )
      + part( "xmlaEnabledFlag", "true" ) + part( "parameters", "Datasource=SampleData;EnableXmla=true;overwrite=true" ) );
    assertStored( true, "true" );
  }

  @Test
  public void importStoresTheSchemaWithXmlaOn() throws Exception {
    assertAnswer( 200, "3", IMPORT, FILE + part( "overwrite", "true" ) + part( "xmlaEnabledFlag", "true" )
      + part( "parameters", "Datasource=SampleData;EnableXmla=true;overwrite=true" ) );
    assertStored( true, "true" );
  }

  /** The flag alone decides when the parameters don't mention XMLA. */
  @Test
  public void theXmlaFlagIsStored() throws Exception {
    for ( String flag : new String[] { "true", "false" } ) {
      for ( String path : new String[] { CATALOG, IMPORT } ) {
        reset( catalogs );
        put( path, FILE + part( "overwrite", "true" ) + part( "xmlaEnabledFlag", flag )
          + part( "parameters", "DataSource=SampleData" ) );
        assertStored( true, flag );
      }
    }
  }

  @Test
  public void theFieldNameUsedSoFarStillWorks() throws Exception {
    String rest = part( "overwrite", "true" ) + part( "xmlaEnabledFlag", "true" ) + part( "parameters", "DataSource=SampleData" );
    assertAnswer( 201, "", CATALOG, OLD_NAME_FILE + rest );
    assertStored( true, "true" );
    reset( catalogs );
    assertAnswer( 200, "3", IMPORT, OLD_NAME_FILE + rest );
    assertStored( true, "true" );
  }

  @Test
  public void flagsLeftOutMeanNo() throws Exception {
    assertAnswer( 201, "", CATALOG, FILE + part( "parameters", "DataSource=SampleData" ) );
    assertStored( false, "false" );
  }

  @Test
  public void anUploadWithoutAFileSaysSo() throws Exception {
    HttpResponse<String> answer = put( CATALOG, part( "overwrite", "true" ) );
    assertEquals( 412, answer.statusCode() );
    assertTrue( answer.body(), answer.body().contains( "uploadAnalysis" ) );
    assertAnswer( 200, "2", IMPORT, part( "overwrite", "true" ) );
    assertNothingStored();
  }

  @Test
  public void anExistingCatalogIsAConflict() throws Exception {
    doThrow( new MondrianCatalogServiceException( "exists", Reason.ALREADY_EXISTS ) ).when( catalogs )
      .addCatalog( any(), any(), anyBoolean(), any(), any() );
    String form = FILE + part( "overwrite", "false" ) + part( "parameters", "DataSource=SampleData" );
    assertEquals( 409, put( CATALOG, form ).statusCode() );
    assertAnswer( 200, "8", IMPORT, form );
  }

  @Test
  public void withoutPermissionNothingIsStored() throws Exception {
    when( policy.isAllowed( any() ) ).thenReturn( false );
    assertEquals( 403, put( CATALOG, FILE ).statusCode() );
    assertEquals( "the permission is checked before the form", 403, put( CATALOG, part( "overwrite", "true" ) ).statusCode() );
    assertAnswer( 200, "5", IMPORT, FILE );
    assertNothingStored();
  }

  /** CWBA-410: the datasourceName field is enough. */
  @Test
  public void theConnectionCanComeFromDatasourceName() throws Exception {
    for ( String path : new String[] { CATALOG, IMPORT } ) {
      for ( String parameters : new String[] { "", part( "parameters", "" ), part( "parameters", "overwrite=false; " ) } ) {
        reset( catalogs );
        put( path, FILE + part( "datasourceName", "SampleData" ) + part( "xmlaEnabledFlag", "true" ) + parameters );
        assertStored( false, "true" );
      }
    }
  }

  @Test
  public void aNameWithSpecialCharactersStaysWhole() throws Exception {
    for ( String name : new String[] { "Sales; EnableXmla=true", "O'Brien \"HR\"", "a=b" } ) {
      reset( catalogs );
      assertAnswer( 201, "", CATALOG, FILE + part( "datasourceName", name ) );
      assertStored( false, "false", name );
    }
  }

  /** The name is one value to everything that reads it, or the upload is refused: it never adds settings of its own. */
  @Test
  public void aNameIsAskedForWholeAndNeverAddsSettings() throws Exception {
    java.util.Set<String> asked = java.util.concurrent.ConcurrentHashMap.newKeySet();
    ModelSourceGuard.use( new InternalDatabases( name -> {
      asked.add( name );
      if ( InternalDatabases.NAMES.contains( name ) ) {
        throw new java.util.NoSuchElementException( name );
      }
      return java.sql.DriverManager.getConnection( "jdbc:hsqldb:mem:asked", "SA", "" );
    }, () -> null, System::currentTimeMillis ) );
    try {
      assertAnswer( 201, "", CATALOG, FILE + part( "datasourceName", "Sales; EnableXmla=true" ) );
      asked.removeAll( InternalDatabases.NAMES );
      assertEquals( java.util.Set.of( "Sales; EnableXmla=true" ), asked );
      reset( catalogs );
      for ( String name : new String[] { "a\";DataSource=Other;Role=\"b", "a&quot;;DataSource=Other;Role=&quot;b" } ) {
        HttpResponse<String> answer = put( CATALOG, FILE + part( "datasourceName", name ) );
        assertEquals( answer.body(), 412, answer.statusCode() );
      }
      assertNothingStored();
    } finally {
      TestConnections.modelsNameOrdinaryConnections();
    }
  }

  @Test
  public void theConnectionInTheParametersWins() throws Exception {
    assertAnswer( 201, "", CATALOG, FILE + part( "datasourceName", "Other" ) + part( "parameters", "Datasource=SampleData" ) );
    assertStored( false, "false" );
  }

  @Test
  public void anUploadWithoutAConnectionSaysSo() throws Exception {
    for ( String form : new String[] { FILE, FILE + part( "datasourceName", " " ) + part( "parameters", "" ) } ) {
      HttpResponse<String> answer = put( CATALOG, form );
      assertEquals( 412, answer.statusCode() );
      assertTrue( answer.body(), answer.body().contains( "datasourceName" ) );
      assertAnswer( 200, "2", IMPORT, form );
    }
    assertNothingStored();
  }

  private static void assertStored( boolean overwrite, String xmla ) {
    assertStored( overwrite, xmla, "SampleData" );
  }

  private static void assertStored( boolean overwrite, String xmla, String connection ) {
    ArgumentCaptor<MondrianCatalog> stored = ArgumentCaptor.forClass( MondrianCatalog.class );
    verify( catalogs ).addCatalog( any(), stored.capture(), eq( overwrite ), any(), any() );
    assertEquals( "Sales", stored.getValue().getName() );
    Util.PropertyList info = Util.parseConnectString( stored.getValue().getDataSourceInfo() );
    assertEquals( stored.getValue().getDataSourceInfo(), xmla, info.get( "EnableXmla" ) );
    // the platform's import handler stores quotes XML-escaped
    assertEquals( stored.getValue().getDataSourceInfo(), connection,
      info.get( "DataSource" ).replace( "&apos;", "'" ).replace( "&quot;", "\"" ) );
  }

  private static void assertNothingStored() {
    verify( catalogs, never() ).addCatalog( any(), any(), anyBoolean(), any(), any() );
  }

  private void assertAnswer( int status, String body, String path, String form ) throws Exception {
    HttpResponse<String> answer = put( path, form );
    assertEquals( answer.body(), status, answer.statusCode() );
    assertEquals( body, answer.body() );
  }

  private HttpResponse<String> put( String path, String form ) throws Exception {
    return HttpClient.newHttpClient().send( HttpRequest.newBuilder( getBaseUri().resolve( path ) )
      .version( HttpClient.Version.HTTP_1_1 ).header( "Content-Type", "multipart/form-data; boundary=" + BOUNDARY )
      .PUT( HttpRequest.BodyPublishers.ofString( form + "--" + BOUNDARY + "--\r\n" ) ).build(),
      HttpResponse.BodyHandlers.ofString() );
  }

  private static String part( String name, String value ) {
    return part( name, null, value );
  }

  private static String part( String name, String file, String value ) {
    return "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"" + name + "\""
      + ( file == null ? "" : "; filename=\"" + file + "\"" ) + "\r\n\r\n" + value + "\r\n";
  }
}
