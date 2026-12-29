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

package org.pentaho.platform.dataaccess.datasource;

import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPart;
import org.glassfish.jersey.client.ClientConfig;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.servlet.ServletContainer;
import org.glassfish.jersey.test.DeploymentContext;
import org.glassfish.jersey.test.JerseyTest;
import org.glassfish.jersey.test.ServletDeploymentContext;
import org.glassfish.jersey.test.grizzly.GrizzlyWebTestContainerFactory;
import org.glassfish.jersey.test.spi.TestContainerException;
import org.glassfish.jersey.test.spi.TestContainerFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.io.FileUtils;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.pentaho.metadata.repository.IMetadataDomainRepository;
import org.pentaho.platform.api.engine.IAclVoter;
import org.pentaho.platform.api.engine.ICacheManager;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.api.engine.ISystemConfig;
import org.pentaho.platform.api.mimetype.IPlatformMimeResolver;
import org.pentaho.platform.api.mt.ITenant;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclAceDto;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;
import org.pentaho.platform.config.SystemConfig;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.IDataAccessPermissionHandler;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.IDataAccessViewPermissionHandler;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.SimpleDataAccessPermissionHandler;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.SimpleDataAccessViewPermissionHandler;
import org.pentaho.platform.engine.core.system.PathBasedSystemSettings;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.core.system.TenantUtils;
import org.pentaho.platform.engine.core.system.objfac.StandaloneSpringPentahoObjectFactory;
import org.pentaho.platform.engine.security.acls.voter.PentahoAllowAllAclVoter;
import org.pentaho.platform.plugin.action.mondrian.catalog.IMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogHelper;
import org.pentaho.platform.plugin.services.importer.IPlatformImporter;
import org.pentaho.platform.plugin.services.metadata.PentahoMetadataDomainRepositoryInfo;
import org.pentaho.platform.plugin.services.pluginmgr.PluginResourceLoader;
import org.pentaho.platform.repository2.ClientRepositoryPaths;
import org.pentaho.platform.repository2.unified.DefaultUnifiedRepositoryBase;
import org.pentaho.platform.web.http.api.resources.JaxbList;
import org.pentaho.platform.engine.core.system.BasePentahoRequestContext;
import org.pentaho.platform.engine.core.system.PentahoRequestContextHolder;
import org.pentaho.test.platform.engine.core.MicroPlatform;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBElement;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Marshaller;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import javax.xml.namespace.QName;
import javax.xml.transform.stream.StreamSource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Created by Aliaksei_Haidukou on 12/12/2014.
 */
@RunWith( SpringJUnit4ClassRunner.class )
@ContextConfiguration( locations = { "classpath:/repository.spring.xml",
    "classpath:/jackrabbit-test-repo.xml",
    "classpath:/solutionACL/system/repository-test-override.spring.xml",
    "classpath:/solutionACL/system/importExport.xml", "classpath:/solutionACL/system/pentahoObjects.spring.xml" } )
public class DataSourcePublishIT extends JerseyTest implements ApplicationContextAware {

  private static final String USERNAME_SUZY = "suzy";
  private static final String USERNAME_TIFFANY = "tiffany";
  private static final String PASSWORD = "password";
  private static final String AUTHENTICATED_ROLE_NAME = "Authenticated";

  private static final String DATA_ACCESS_API_DATASOURCE_METADATA = "data-access/api/datasource/metadata/";
  private static final String DATA_ACCESS_API_DATASOURCE_DSW = "data-access/api/datasource/dsw/";


  private ApplicationContext applicationContext;
  private ITenant defaultTenant;
  private DefaultUnifiedRepositoryBase repositoryBase;
  private String singleTenantAdminUserName;
  public static final String DATA_ACCESS_API_DATASOURCE_ANALYSIS = "data-access/api/datasource/analysis/";

  public DataSourcePublishIT() throws TestContainerException {
    repositoryBase = new DefaultUnifiedRepositoryBase() {
      @Override
      protected String getSolutionPath() {
        return "target/test-classes/solutionACL";
      }

      @Override public void login( String username, ITenant tenant, String[] roles ) {
        super.login( username, tenant, roles );
        try {
          PentahoSystem.get( IMetadataDomainRepository.class ).flushDomains();
          PentahoSystem.get( IMondrianCatalogService.class ).reInit( PentahoSessionHolder.getSession() );
        } catch ( Exception e ) {
          // do nothing
        }
      }
    };
  }
  /**
   * Sets the platform's request context for each request, like the platform's request-context filter (whose 10.1
   * build is a javax.servlet filter and can't run in the Jakarta test container).
   */
  public static class RequestContextFilter implements Filter {
    @Override
    public void doFilter( ServletRequest request, ServletResponse response, FilterChain chain )
      throws IOException, ServletException {
      PentahoRequestContextHolder.setRequestContext(
        new BasePentahoRequestContext( ( (HttpServletRequest) request ).getContextPath() ) );
      try {
        chain.doFilter( request, response );
      } finally {
        PentahoRequestContextHolder.removeRequestContext();
      }
    }
  }

  @Override
  protected DeploymentContext configureDeployment() {
    ResourceConfig config = new ResourceConfig()
      .packages( "org.pentaho.platform.dataaccess.datasource.api.resources",
        "org.pentaho.platform.dataaccess.datasource.wizard.service.impl" )
      .register( MultiPartFeature.class );
    return ServletDeploymentContext.forServlet( new ServletContainer( config ) )
      .contextPath( "plugin" )
      .addFilter( RequestContextFilter.class, "pentahoRequestContextFilter" )
      .build();
  }

  @Override
  protected void configureClient( ClientConfig config ) {
    config.register( MultiPartFeature.class );
  }

  @Override
  protected TestContainerFactory getTestContainerFactory() {
    return new GrizzlyWebTestContainerFactory();
  }

  @BeforeClass
  public static void setUpClass() throws Exception {
    // folder cannot be deleted at teardown shutdown hooks have not yet necessarily completed
    // parent folder must match jcrRepository.homeDir bean property in repository-test-override.spring.xml
    FileUtils.deleteDirectory( new File( "/tmp/repository-future/jackrabbit-test-TRUNK" ) );
    PentahoSessionHolder.setStrategyName( PentahoSessionHolder.MODE_GLOBAL );

    // register repository spring context for correct work of <pen:list>
    final StandaloneSpringPentahoObjectFactory pentahoObjectFactory = new StandaloneSpringPentahoObjectFactory();
    GenericApplicationContext appCtx = new GenericApplicationContext();
    XmlBeanDefinitionReader xmlReader = new XmlBeanDefinitionReader( appCtx );
    xmlReader.loadBeanDefinitions( "classpath:/repository.spring.xml" );
    xmlReader.loadBeanDefinitions( "classpath:/solutionACL/system/repository-test-override.spring.xml" );
    xmlReader.loadBeanDefinitions( "classpath:/solutionACL/system/importExport.xml" );
    xmlReader.loadBeanDefinitions( "classpath:/solutionACL/system/pentahoObjects.spring.xml" );
    xmlReader.loadBeanDefinitions( "classpath:/jackrabbit-test-repo.xml" );
    pentahoObjectFactory.init( null, appCtx );
    PentahoSystem.registerObjectFactory( pentahoObjectFactory );

    PentahoSystem.setSystemSettingsService( new PathBasedSystemSettings() );
    FileUtils.deleteDirectory( new File( "/tmp/data-access/jackrabbit-test-TRUNK" ) );
  }

  @AfterClass
  public static void tearDownClass() throws Exception {
    PentahoSessionHolder.setStrategyName( PentahoSessionHolder.MODE_INHERITABLETHREADLOCAL );
  }

  @Before
  public void setUp() throws Exception {
    repositoryBase.setUp();

    repositoryBase.loginAsRepositoryAdmin();

    defaultTenant = repositoryBase.createTenant( repositoryBase.getSystemTenant(), TenantUtils.getDefaultTenant() );

    singleTenantAdminUserName = (String) applicationContext.getBean( "singleTenantAdminUserName" );
    repositoryBase.createUser( defaultTenant, singleTenantAdminUserName, PASSWORD, new String[] { repositoryBase.getTenantAdminRoleName() } );
    final String singleTenantAuthenticatedAuthorityName =
        (String) applicationContext.getBean( "singleTenantAuthenticatedAuthorityName" );
    repositoryBase.createUser( defaultTenant, USERNAME_SUZY, PASSWORD, new String[] { singleTenantAuthenticatedAuthorityName } );
    repositoryBase.createUser( defaultTenant, USERNAME_TIFFANY, PASSWORD, new String[] { singleTenantAuthenticatedAuthorityName } );

    repositoryBase.login( singleTenantAdminUserName, defaultTenant, new String[] { repositoryBase.getTenantAdminRoleName() } );

    final IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );

    String etcID = String.valueOf( repo.getFile( ClientRepositoryPaths.getEtcFolderPath() ).getId() );
    repo.createFolder( etcID, new RepositoryFile.Builder( MondrianCatalogHelper.MONDRIAN_DATASOURCE_FOLDER ).folder( true ).build(), "initialization" );
    repo.createFolder( etcID, new RepositoryFile.Builder( PentahoMetadataDomainRepositoryInfo.getMetadataFolderName() ).folder( true ).build(), "initialization" );

    final MicroPlatform mp = repositoryBase.getMp();
    mp.define( IMondrianCatalogService.class, MondrianCatalogHelper.class );
    mp.define( ISystemConfig.class, SystemConfig.class );
    mp.defineInstance( IPlatformMimeResolver.class, applicationContext.getBean( "IPlatformImportMimeResolver" ) );
    mp.defineInstance( IPlatformImporter.class, applicationContext.getBean( "IPlatformImporter" ) );

    mp.defineInstance( ICacheManager.class, applicationContext.getBean( "ICacheManager" ) );
    mp.defineInstance( IMetadataDomainRepository.class, applicationContext.getBean( "IMetadataDomainRepository" ) );

    final PluginResourceLoader pluginResourceLoader = (PluginResourceLoader) applicationContext.getBean( "IPluginResourceLoader" );
    pluginResourceLoader.setRootDir( new File( "target/test-classes/solutionACL/system/data-access" ) );
    mp.defineInstance( IPluginResourceLoader.class, pluginResourceLoader );
    mp.define( IDataAccessPermissionHandler.class, SimpleDataAccessPermissionHandler.class );
    mp.define( IDataAccessViewPermissionHandler.class, SimpleDataAccessViewPermissionHandler.class );
    mp.defineInstance( IAclVoter.class, new PentahoAllowAllAclVoter() );

    SecurityContextHolder.setStrategyName( SecurityContextHolder.MODE_GLOBAL );
    super.setUp();
  }

  @After
  public void tearDown() throws Exception {
    repositoryBase.loginAsRepositoryAdmin();
    PentahoSystem.get( IMetadataDomainRepository.class ).flushDomains();

    repositoryBase.cleanupUserAndRoles( defaultTenant );
    applicationContext = null;
    defaultTenant = null;

    repositoryBase.tearDown();

    super.tearDown();
  }

  @Test
  public void testPublishAnalysis() throws Exception {
    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );

    final String catalogID = "FoodMart";
    final InputStream uploadAnalysis = new FileInputStream( "target/test-classes/schema.xml" );
    final boolean overwrite = true;
    final boolean xmlaEnabledFlag = false;
    final String parameters = "DataSource=" + catalogID + ";EnableXmla=" + xmlaEnabledFlag + ";overwrite=" + overwrite;

    final RepositoryFileAclDto acl = generateACL( USERNAME_SUZY, RepositoryFileSid.Type.USER );

    MultiPart part = new FormDataMultiPart()
        .field( "catalogName", catalogID )
        .field( "datasourceName", catalogID )
        .field( "overwrite", String.valueOf( overwrite ) )
        .field( "xmlaEnabledFlag", String.valueOf( xmlaEnabledFlag ) )
        .field( "acl", marshalACL( acl ) )
        .field( "parameters", parameters )
        .bodyPart(
            new FormDataBodyPart(
                FormDataContentDisposition.name( "uploadAnalysis" )
                    .fileName( "schema.xml" )
                    .size( uploadAnalysis.available() )
                    .build(),
                    uploadAnalysis, MediaType.TEXT_XML_TYPE ) );

    WebTarget webResource = target();

    Response postAnalysis = webResource.path( "data-access/api/mondrian/postAnalysis" )
        .request()
        .post( Entity.entity( part, MediaType.MULTIPART_FORM_DATA_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), postAnalysis.getStatus() );

    final RepositoryFileAclDto savedACL = unmarshalACL( webResource
        .path( "data-access/api/datasource/analysis/" + catalogID + "/acl" )
        .request( MediaType.APPLICATION_XML ).get( String.class ) );
    assertNotNull( savedACL );

    // the same upload with the access list as JSON text
    publishWithJsonAcl( webResource, "data-access/api/mondrian/postAnalysis", true,
        "data-access/api/datasource/analysis/" + catalogID + "/acl", Response.Status.OK.getStatusCode(),
        "uploadAnalysis", "schema.xml", acl, "catalogName", catalogID, "datasourceName", catalogID,
        "overwrite", String.valueOf( overwrite ), "xmlaEnabledFlag", String.valueOf( xmlaEnabledFlag ),
        "parameters", parameters );

    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkAnalysis( webResource, catalogID, true );

    repositoryBase.login( USERNAME_TIFFANY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkAnalysis( webResource, catalogID, false );

    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );
    final Response changeACL = webResource
        .path( "data-access/api/datasource/analysis/" + catalogID + "/acl" )
        .request().put( Entity.entity( marshalACL( generateACL( AUTHENTICATED_ROLE_NAME, RepositoryFileSid.Type.ROLE ) ), MediaType.APPLICATION_XML_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), changeACL.getStatus() );

    repositoryBase.login( USERNAME_TIFFANY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkAnalysis( webResource, catalogID, true );
  }

  @Test
  public void testAnalysis_ACL() throws Exception {
    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );

    final String catalogID = "FoodMart";
    final InputStream uploadAnalysis = new FileInputStream( "target/test-classes/schema.xml" );
    final boolean overwrite = true;
    final boolean xmlaEnabledFlag = false;
    final String parameters = "DataSource=" + catalogID + ";EnableXmla=" + xmlaEnabledFlag + ";overwrite=" + overwrite;

    MultiPart part = new FormDataMultiPart()
        .field( "catalogName", catalogID )
        .field( "datasourceName", catalogID )
        .field( "overwrite", String.valueOf( overwrite ) )
        .field( "xmlaEnabledFlag", String.valueOf( xmlaEnabledFlag ) )
        .field( "parameters", parameters )
        .bodyPart(
            new FormDataBodyPart(
                FormDataContentDisposition.name( "uploadAnalysis" )
                    .fileName( "schema.xml" )
                    .size( uploadAnalysis.available() )
                    .build(),
                    uploadAnalysis, MediaType.TEXT_XML_TYPE )
        );

    WebTarget webResource = target();

    final Response noAnalysis = webResource
        .path( DATA_ACCESS_API_DATASOURCE_ANALYSIS + catalogID + "/acl" )
        .request().get();
    assertEquals( Response.Status.CONFLICT.getStatusCode(), noAnalysis.getStatus() );

    Response postAnalysis = webResource.path( "data-access/api/mondrian/postAnalysis" )
        .request()
        .post( Entity.entity( part, MediaType.MULTIPART_FORM_DATA_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), postAnalysis.getStatus() );

    final Response noACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_ANALYSIS + catalogID + "/acl" )
        .request().get();
    assertEquals( Response.Status.NOT_FOUND.getStatusCode(), noACL.getStatus() );

    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkAnalysis( webResource, catalogID, true );

    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );
    final Response changeACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_ANALYSIS + catalogID + "/acl" )
        .request().put( Entity.entity( marshalACL( generateACL( USERNAME_SUZY, RepositoryFileSid.Type.USER ) ), MediaType.APPLICATION_XML_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), changeACL.getStatus() );

    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkAnalysis( webResource, catalogID, true );

    final Response noAccessACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_ANALYSIS + catalogID + "/acl" )
        .request().get();
    assertEquals( Response.Status.UNAUTHORIZED.getStatusCode(), noAccessACL.getStatus() );

    final Response noAccessACLNoDS = webResource
        .path( DATA_ACCESS_API_DATASOURCE_ANALYSIS + catalogID + "_not_exist/acl" )
        .request().get();
    assertEquals( Response.Status.UNAUTHORIZED.getStatusCode(), noAccessACLNoDS.getStatus() );
  }

  private void checkAnalysis( WebTarget webResource, String catalogID, boolean hasAccess ) {
    final JaxbList analysisDatasourceIds = webResource
          .path( DATA_ACCESS_API_DATASOURCE_ANALYSIS + "ids" )
          .request( MediaType.APPLICATION_XML ).get( JaxbList.class );

    final List list = analysisDatasourceIds.getList();
    if ( hasAccess ) {
      assertTrue( list != null && list.contains( catalogID ) );
    } else if ( list != null ) {
      assertFalse( list.contains( catalogID ) );
    }
  }

  @Test
  public void testPublishMetadata() throws Exception {
    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );

    final String domainID = "domainID.xmi";
    final FileInputStream metadataFile = new FileInputStream( "target/test-classes/Sample_SQL_Query.xmi" );
    final String overwrite = "true";
    final RepositoryFileAclDto acl = generateACL( USERNAME_SUZY, RepositoryFileSid.Type.USER );

    MultiPart part = new FormDataMultiPart()
        .field( "domainId", domainID )
        .field( "overwrite", String.valueOf( overwrite ) )
        .field( "acl", marshalACL( acl ) )
        .bodyPart(
            new FormDataBodyPart(
                FormDataContentDisposition.name( "metadataFile" )
                    .fileName( "Sample_SQL_Query.xmi" )
                    .size( metadataFile.available() )
                    .build(),
                    metadataFile, MediaType.TEXT_XML_TYPE )
        );

    WebTarget webResource = target();

    Response postAnalysis = webResource.path( "data-access/api/metadata/import" )
        .request()
        .put( Entity.entity( part, MediaType.MULTIPART_FORM_DATA_TYPE ) );
    assertEquals( 3, postAnalysis.getStatus() );

    final RepositoryFileAclDto savedACL = unmarshalACL( webResource
        .path( DATA_ACCESS_API_DATASOURCE_METADATA + domainID + "/acl" )
        .request( MediaType.APPLICATION_XML ).get( String.class ) );
    assertNotNull( savedACL );

    // the same upload with the access list as JSON text
    publishWithJsonAcl( webResource, "data-access/api/metadata/import", false,
        DATA_ACCESS_API_DATASOURCE_METADATA + domainID + "/acl", 3,
        "metadataFile", "Sample_SQL_Query.xmi", acl, "domainId", domainID, "overwrite", String.valueOf( overwrite ) );

    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkMetadata( webResource, domainID, true );

    repositoryBase.login( USERNAME_TIFFANY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkMetadata( webResource, domainID, false );

    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );
    final Response changeACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_METADATA + domainID + "/acl" )
        .request().put( Entity.entity( marshalACL( generateACL( AUTHENTICATED_ROLE_NAME, RepositoryFileSid.Type.ROLE ) ), MediaType.APPLICATION_XML_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), changeACL.getStatus() );

    repositoryBase.login( USERNAME_TIFFANY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkMetadata( webResource, domainID, true );
  }

  @Test
  public void testMetadata_ACL() throws Exception {
    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );

    final String domainID = "domainID.xmi";
    final FileInputStream metadataFile = new FileInputStream( "target/test-classes/Sample_SQL_Query.xmi" );
    final String overwrite = "true";

    MultiPart part = new FormDataMultiPart()
        .field( "domainId", domainID )
        .field( "overwrite", String.valueOf( overwrite ) )
        .bodyPart(
            new FormDataBodyPart(
                FormDataContentDisposition.name( "metadataFile" )
                    .fileName( "Sample_SQL_Query.xmi" )
                    .size( metadataFile.available() )
                    .build(),
                    metadataFile, MediaType.TEXT_XML_TYPE )
        );

    WebTarget webResource = target();

    final Response noMetadata = webResource
        .path( DATA_ACCESS_API_DATASOURCE_METADATA + domainID + "/acl" )
        .request().get();
    assertEquals( Response.Status.CONFLICT.getStatusCode(), noMetadata.getStatus() );

    Response postAnalysis = webResource.path( "data-access/api/metadata/import" )
        .request()
        .put( Entity.entity( part, MediaType.MULTIPART_FORM_DATA_TYPE ) );
    assertEquals( 3, postAnalysis.getStatus() );

    final Response noACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_METADATA + domainID + "/acl" )
        .request().get();
    assertEquals( Response.Status.NOT_FOUND.getStatusCode(), noACL.getStatus() );

    checkMetadata( webResource, domainID, true );
    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkMetadata( webResource, domainID, true );

    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );
    final Response changeACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_METADATA + domainID + "/acl" )
        .request().put( Entity.entity( marshalACL( generateACL( USERNAME_SUZY, RepositoryFileSid.Type.USER ) ), MediaType.APPLICATION_XML_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), changeACL.getStatus() );

    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkMetadata( webResource, domainID, true );

    final Response noAccessACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_METADATA + domainID + "/acl" )
        .request().get();
    assertEquals( Response.Status.UNAUTHORIZED.getStatusCode(), noAccessACL.getStatus() );

    final Response noAccessACLNoDS = webResource
        .path( DATA_ACCESS_API_DATASOURCE_METADATA + domainID + "_not_exist/acl" )
        .request().get();
    assertEquals( Response.Status.UNAUTHORIZED.getStatusCode(), noAccessACLNoDS.getStatus() );
  }

  private void checkMetadata( WebTarget webResource, String domainID, boolean hasAccess ) {
    final JaxbList metadataDatasourceIds = webResource
        .path( DATA_ACCESS_API_DATASOURCE_METADATA + "ids" )
        .request( MediaType.APPLICATION_XML ).get( JaxbList.class );

    final List list = metadataDatasourceIds.getList();
    if ( hasAccess ) {
      assertTrue( list != null && list.contains( domainID ) );
    } else if ( list != null ) {
      assertFalse( list.contains( domainID ) );
    }
  }

  @Test
  public void testPublishDSW() throws Exception {
    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );

    final String domainID = "test.xmi";
    final FileInputStream metadataFile = new FileInputStream( "target/test-classes/test.xmi" );
    final boolean overwrite = true;
    final RepositoryFileAclDto acl = generateACL( USERNAME_SUZY, RepositoryFileSid.Type.USER );

    MultiPart part = new FormDataMultiPart()
        .field( "domainId", domainID )
        .field( "overwrite", String.valueOf( overwrite ) )
        .field( "acl", marshalACL( acl ) )
        .bodyPart(
            new FormDataBodyPart(
                FormDataContentDisposition.name( "metadataFile" )
                    .fileName( "test.xmi" )
                    .size( metadataFile.available() )
                    .build(),
                    metadataFile, MediaType.TEXT_XML_TYPE )
        );

    WebTarget webResource = target();

    Response postAnalysis = webResource.path( DATA_ACCESS_API_DATASOURCE_DSW + "import" )
        .request()
        .put( Entity.entity( part, MediaType.MULTIPART_FORM_DATA_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), postAnalysis.getStatus() );

    final RepositoryFileAclDto savedACL = unmarshalACL( webResource
        .path( DATA_ACCESS_API_DATASOURCE_DSW + domainID + "/acl" )
        .request( MediaType.APPLICATION_XML ).get( String.class ) );
    assertNotNull( savedACL );

    // the same upload with the access list as JSON text
    publishWithJsonAcl( webResource, DATA_ACCESS_API_DATASOURCE_DSW + "import", false,
        DATA_ACCESS_API_DATASOURCE_DSW + domainID + "/acl", Response.Status.OK.getStatusCode(),
        "metadataFile", "test.xmi", acl, "domainId", domainID, "overwrite", String.valueOf( overwrite ) );

    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkDSW( webResource, domainID, true );

    repositoryBase.login( USERNAME_TIFFANY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkDSW( webResource, domainID, false );

    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );
    final Response changeACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_DSW + domainID + "/acl" )
        .request().put( Entity.entity( marshalACL( generateACL( AUTHENTICATED_ROLE_NAME, RepositoryFileSid.Type.ROLE ) ), MediaType.APPLICATION_XML_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), changeACL.getStatus() );

    repositoryBase.login( USERNAME_TIFFANY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkDSW( webResource, domainID, true );
  }

  @Test
  public void testDSW_ACL() throws Exception {
    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );

    final String domainID = "test.xmi";
    final FileInputStream metadataFile = new FileInputStream( "target/test-classes/test.xmi" );
    final boolean overwrite = true;

    MultiPart part = new FormDataMultiPart()
        .field( "domainId", domainID )
        .field( "overwrite", String.valueOf( overwrite ) )
        .bodyPart(
            new FormDataBodyPart(
                FormDataContentDisposition.name( "metadataFile" )
                    .fileName( "test.xmi" )
                    .size( metadataFile.available() )
                    .build(),
                    metadataFile, MediaType.TEXT_XML_TYPE )
        );

    WebTarget webResource = target();

    final Response noDSW = webResource
        .path( DATA_ACCESS_API_DATASOURCE_DSW + domainID + "/acl" )
        .request().get();
    assertEquals( Response.Status.CONFLICT.getStatusCode(), noDSW.getStatus() );

    Response postAnalysis = webResource.path( DATA_ACCESS_API_DATASOURCE_DSW + "import" )
        .request()
        .put( Entity.entity( part, MediaType.MULTIPART_FORM_DATA_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), postAnalysis.getStatus() );

    final Response noACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_DSW + domainID + "/acl" )
        .request().get();
    assertEquals( Response.Status.NOT_FOUND.getStatusCode(), noACL.getStatus() );

    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkDSW( webResource, domainID, true );

    repositoryBase.login( singleTenantAdminUserName, defaultTenant,
        new String[] { repositoryBase.getTenantAdminRoleName(), AUTHENTICATED_ROLE_NAME } );
    final Response setSuzyACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_DSW + domainID + "/acl" )
        .request().put( Entity.entity( marshalACL( generateACL( USERNAME_SUZY, RepositoryFileSid.Type.USER ) ), MediaType.APPLICATION_XML_TYPE ) );
    assertEquals( Response.Status.OK.getStatusCode(), setSuzyACL.getStatus() );

    repositoryBase.login( USERNAME_SUZY, defaultTenant, new String[] { AUTHENTICATED_ROLE_NAME } );
    checkDSW( webResource, domainID, true );

    final Response noAccessACL = webResource
        .path( DATA_ACCESS_API_DATASOURCE_DSW + domainID + "/acl" )
        .request().get();
    assertEquals( Response.Status.UNAUTHORIZED.getStatusCode(), noAccessACL.getStatus() );

    final Response noAccessACLNoDS = webResource
        .path( DATA_ACCESS_API_DATASOURCE_DSW + domainID + "_not_exist/acl" )
        .request().get();
    assertEquals( Response.Status.UNAUTHORIZED.getStatusCode(), noAccessACLNoDS.getStatus() );
  }

  private void checkDSW( WebTarget webResource, String domainID, boolean hasAccess ) {
    final JaxbList dswIds = webResource
        .path( DATA_ACCESS_API_DATASOURCE_DSW + "ids" )
        .request( MediaType.APPLICATION_XML ).get( JaxbList.class );

    final List list = dswIds.getList();
    if ( hasAccess ) {
      assertTrue( list != null && list.contains( domainID ) );
    } else if ( list != null ) {
      assertFalse( list.contains( domainID ) );
    }
  }

  private RepositoryFileAclDto generateACL( String userOrRole, RepositoryFileSid.Type type ) {
    final RepositoryFileAclDto aclDto = new RepositoryFileAclDto();
    aclDto.setOwnerType( RepositoryFileSid.Type.USER.ordinal() );
    aclDto.setOwner( singleTenantAdminUserName );
    aclDto.setEntriesInheriting( false );

    final ArrayList<RepositoryFileAclAceDto> aces = new ArrayList<RepositoryFileAclAceDto>();
    final RepositoryFileAclAceDto aceDto = new RepositoryFileAclAceDto();
    aceDto.setRecipient( userOrRole );
    aceDto.setRecipientType( type.ordinal() );

    final ArrayList<Integer> permissions = new ArrayList<Integer>();
    permissions.add( RepositoryFilePermission.ALL.ordinal() );
    aceDto.setPermissions( permissions );
    aces.add( aceDto );

    aclDto.setAces( aces );
    return aclDto;
  }

  private void publishWithJsonAcl( WebTarget webResource, String importPath, boolean post, String aclPath,
                                   int expectedStatus, String fileField, String fileName, RepositoryFileAclDto acl,
                                   String... fields ) throws Exception {
    FormDataMultiPart part = new FormDataMultiPart();
    for ( int i = 0; i < fields.length; i += 2 ) {
      part.field( fields[ i ], fields[ i + 1 ] );
    }
    part.field( "acl", jsonACL( acl ) );
    final InputStream file = new FileInputStream( "target/test-classes/" + fileName );
    part.bodyPart( new FormDataBodyPart(
        FormDataContentDisposition.name( fileField ).fileName( fileName ).size( file.available() ).build(),
        file, MediaType.TEXT_XML_TYPE ) );
    Entity<FormDataMultiPart> entity = Entity.entity( part, MediaType.MULTIPART_FORM_DATA_TYPE );
    Response response = post ? webResource.path( importPath ).request().post( entity )
        : webResource.path( importPath ).request().put( entity );
    assertEquals( expectedStatus, response.getStatus() );

    final RepositoryFileAclDto savedACL = unmarshalACL( webResource.path( aclPath )
        .request( MediaType.APPLICATION_XML ).get( String.class ) );
    assertNotNull( savedACL );
    assertEquals( acl.getAces().get( 0 ).getRecipient(), savedACL.getAces().get( 0 ).getRecipient() );
  }

  private static String marshalACL( RepositoryFileAclDto acl ) throws JAXBException {
    JAXBContext context = JAXBContext.newInstance( RepositoryFileAclDto.class );
    Marshaller marshaller = context.createMarshaller();
    StringWriter sw = new StringWriter();
    // the DTO's root-element annotation is javax (platform 10.1), which Jakarta XML Bind doesn't see: name the root
    marshaller.marshal( new JAXBElement<>( new QName( "repositoryFileAclDto" ), RepositoryFileAclDto.class, acl ), sw );

    return sw.toString();
  }

  private static RepositoryFileAclDto unmarshalACL( String xml ) throws JAXBException {
    return JAXBContext.newInstance( RepositoryFileAclDto.class ).createUnmarshaller()
      .unmarshal( new StreamSource( new StringReader( xml ) ), RepositoryFileAclDto.class ).getValue();
  }

  private static String jsonACL( RepositoryFileAclDto acl ) throws Exception {
    return new ObjectMapper().writeValueAsString( acl );
  }

  @Override
  public void setApplicationContext( ApplicationContext applicationContext ) throws BeansException {
    this.applicationContext = applicationContext;
    repositoryBase.setApplicationContext( applicationContext );
  }
}
