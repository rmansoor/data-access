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
 * Copyright (c) 2002-2020 Hitachi Vantara.  All rights reserved.
 */

package org.pentaho.platform.dataaccess.datasource.api;

import com.google.common.collect.Sets;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.apache.commons.io.IOUtils;
import org.hamcrest.BaseMatcher;
import org.hamcrest.Description;
import org.junit.After;
import org.junit.AfterClass;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.pentaho.platform.dataaccess.datasource.CatalogReplacement;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.Mockito;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.repository.IMetadataDomainRepository;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.api.repository2.unified.IPlatformImportBundle;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;
import org.pentaho.platform.dataaccess.dataset.source.ModelSourceGuard;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.IDataAccessPermissionHandler;
import org.pentaho.platform.plugin.action.mondrian.catalog.IAclAwareMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.IMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalog;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianSchema;
import org.pentaho.platform.plugin.services.importer.IPlatformImporter;
import org.pentaho.platform.plugin.services.importer.PlatformImportException;
import org.pentaho.platform.plugin.services.importer.RepositoryFileImportBundle;
import org.pentaho.platform.repository2.unified.fs.FileSystemBackedUnifiedRepository;
import org.pentaho.platform.repository2.unified.webservices.RepositoryFileAclAdapter;
import org.pentaho.platform.security.policy.rolebased.actions.AdministerSecurityAction;
import org.pentaho.platform.security.policy.rolebased.actions.RepositoryCreateAction;
import org.pentaho.platform.security.policy.rolebased.actions.RepositoryReadAction;
import org.pentaho.test.platform.engine.core.MicroPlatform;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.hamcrest.MockitoHamcrest.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

public class AnalysisServiceTest {

  private static IMetadataDomainRepository metadataRepository;
  private static IPlatformImporter importer;
  private static IAuthorizationPolicy policy;
  private static IAclAwareMondrianCatalogService catalogService;
  private static IDataAccessPermissionHandler permissionHandler;
  private static final RepositoryFileAclDto acl = new RepositoryFileAclDto();

  private AnalysisService analysisService;

  @BeforeClass
  public static void initPlatform() throws Exception {
    MicroPlatform platform = new MicroPlatform();
    metadataRepository = mock( IMetadataDomainRepository.class );
    platform.defineInstance( IMetadataDomainRepository.class, metadataRepository );
    importer = mock( IPlatformImporter.class );
    platform.defineInstance( IPlatformImporter.class, importer );
    policy = mock( IAuthorizationPolicy.class );
    platform.defineInstance( IAuthorizationPolicy.class, policy );
    catalogService = mock( IAclAwareMondrianCatalogService.class );
    platform.defineInstance( IMondrianCatalogService.class, catalogService );
    permissionHandler = mock( IDataAccessPermissionHandler.class );
    platform.defineInstance( IDataAccessPermissionHandler.class, permissionHandler );
    final IUnifiedRepository unifiedRepository = new FileSystemBackedUnifiedRepository( "target/test-classes/solution1" );
    platform.defineInstance( IUnifiedRepository.class, unifiedRepository );
    platform.start();
    acl.setOwner( "owner" );
    acl.setOwnerType( RepositoryFileSid.Type.USER.ordinal() );
    // the schemas of these tests name connections that are not real databases: let every name open an ordinary one
    TestConnections.modelsNameOrdinaryConnections();
  }

  @AfterClass
  public static void forgetConnections() {
    ModelSourceGuard.use( null );
  }

  @Before
  public void setUp() {
    analysisService = new AnalysisService();
  }

  @After
  public void tearDown() throws Exception {
    Mockito.reset( metadataRepository, importer, policy, catalogService, permissionHandler );
  }

  private void policyAccess() {
    when( policy.isAllowed( nullable( String.class ) ) ).thenReturn( true );
  }

  private void allAccess() {
    policyAccess();
    when( permissionHandler.hasDataAccessPermission( nullable( IPentahoSession.class ) ) ).thenReturn( true );
  }

  private InputStream getSchemaAsStream() {
    return getClass().getResourceAsStream( "schema.xml" );
  }

  @Test
  public void testImportingSchemaReplacesTheCatalogInPlaceByDefault() throws Exception {
    MondrianCatalog otherCatalog = new MondrianCatalog( "other", "", "", null );
    MondrianCatalog salesCatalog = new MondrianCatalog( "sales", "", "", null );
    when( catalogService.getCatalog( eq( "sales" ), nullable( IPentahoSession.class ) ) ).thenReturn( salesCatalog );
    putMondrianSchemaWithSchemaFileName( "stubFileName", "overwrite=true" );
    verify( importer ).importFile( argThat( matchBundle( true, acl ) ) );
    // the catalog keeps its settings: it is replaced where it is, not removed and added again
    verify( catalogService, never() ).removeCatalog( eq( "sales" ), nullable( IPentahoSession.class ) );
  }

  @Test
  public void testTheCatalogIsPreparedBeforeItsSchemaIsReplaced() throws Exception {
    MondrianCatalog salesCatalog = new MondrianCatalog( "sales", "", "", null );
    when( catalogService.getCatalog( eq( "sales" ), nullable( IPentahoSession.class ) ) ).thenReturn( salesCatalog );
    try ( MockedStatic<CatalogReplacement> replacement = mockStatic( CatalogReplacement.class ) ) {
      putMondrianSchemaWithSchemaFileName( "stubFileName", "overwrite=true" );
      replacement.verify( () -> CatalogReplacement.prepare( "sales" ) );
      putMondrianSchemaWithSchemaFileName( "stubFileName", "overwrite=true;retainInlineAnnotations=true" );
      replacement.verify( () -> CatalogReplacement.prepare( "sales" ) ); // still only once
    }
  }

  private void putWithEarlierName( RepositoryFileAclDto sent ) throws Exception {
    policyAccess();
    FormDataContentDisposition info = mock( FormDataContentDisposition.class );
    when( info.getFileName() ).thenReturn( "stubFileName" );
    analysisService.putMondrianSchema( getSchemaAsStream(), info, "sample", "earlier", "sample", true, false,
      "overwrite=false", sent );
  }

  private static RepositoryFileAcl earlierSettings() {
    return new RepositoryFileAcl.Builder( "earlierOwner", RepositoryFileSid.Type.USER ).build();
  }

  @Test
  public void testARenameTakesTheEarlierSettingsWhenNoneAreSent() throws Exception {
    try ( MockedStatic<CatalogReplacement> replacement = mockStatic( CatalogReplacement.class ) ) {
      replacement.when( () -> CatalogReplacement.settingsForNewName( "earlier", "sales" ) ).thenReturn( earlierSettings() );
      putWithEarlierName( null );
    }
    ArgumentCaptor<IPlatformImportBundle> bundle = ArgumentCaptor.forClass( IPlatformImportBundle.class );
    verify( importer ).importFile( bundle.capture() );
    RepositoryFileImportBundle imported = (RepositoryFileImportBundle) bundle.getValue();
    assertEquals( "earlierOwner", imported.getAcl().getOwner().getName() );
    assertTrue( imported.isApplyAclSettings() );
  }

  @Test
  public void testASentAclWinsOverTheEarlierSettings() throws Exception {
    try ( MockedStatic<CatalogReplacement> replacement = mockStatic( CatalogReplacement.class ) ) {
      replacement.when( () -> CatalogReplacement.settingsForNewName( "earlier", "sales" ) ).thenReturn( earlierSettings() );
      putWithEarlierName( acl );
    }
    verify( importer ).importFile( argThat( matchBundle( false, acl ) ) );
  }

  @Test
  public void testARenameWithoutTheRightsStoresNothingAndKeepsTheEarlierCatalog() throws Exception {
    try ( MockedStatic<CatalogReplacement> replacement = mockStatic( CatalogReplacement.class ) ) {
      replacement.when( () -> CatalogReplacement.settingsForNewName( "earlier", "sales" ) ).thenThrow(
        new MondrianCatalogServiceException( "no", MondrianCatalogServiceException.Reason.ACCESS_DENIED ) );
      try {
        putWithEarlierName( null );
        fail();
      } catch ( MondrianCatalogServiceException e ) {
        assertEquals( MondrianCatalogServiceException.Reason.ACCESS_DENIED, e.getReason() );
      }
    }
    verify( importer, never() ).importFile( any() );
    verify( catalogService, never() ).removeCatalog( nullable( String.class ), nullable( IPentahoSession.class ) );
  }

  @Test
  public void testTheEarlierCatalogGoesOnlyAfterAGoodImport() throws Exception {
    try ( MockedStatic<CatalogReplacement> replacement = mockStatic( CatalogReplacement.class ) ) {
      putWithEarlierName( null );
      verify( catalogService ).removeCatalog( eq( "earlier" ), nullable( IPentahoSession.class ) );

      Mockito.reset( catalogService );
      doThrow( new PlatformImportException( "bad", PlatformImportException.PUBLISH_GENERAL_ERROR ) ).when( importer )
        .importFile( any() );
      try {
        putWithEarlierName( null );
        fail();
      } catch ( PlatformImportException e ) {
        // expected
      }
      verify( catalogService, never() ).removeCatalog( eq( "earlier" ), nullable( IPentahoSession.class ) );
    }
  }

  @Test
  public void testImportingSkipsRemoveWhenNotPresent() throws Exception {
    MondrianCatalog otherCatalog = new MondrianCatalog( "other", "", "", null );
    when( catalogService.listCatalogs( nullable( IPentahoSession.class ), eq( false ) ) )
        .thenReturn( Collections.singletonList( otherCatalog ) );
    putMondrianSchemaWithSchemaFileName( "stubFileName", "overwrite=true" );
    verify( importer ).importFile( argThat( matchBundle( true, acl ) ) );
    verify( catalogService, never() ).removeCatalog( eq( "sales" ), nullable( IPentahoSession.class ) );
  }

  @Test
  public void testImportingSchemaCanRetainAnnotations() throws Exception {
    putMondrianSchemaWithSchemaFileName( "stubFileName" );
    verify( importer ).importFile( argThat( matchBundle( true, acl ) ) );
    verify( catalogService, Mockito.times( 0 ) ).removeCatalog( eq( "sales" ), nullable( IPentahoSession.class ) );
  }

  @Test
  public void testImportingSchemaWillNotOverwrite() throws Exception {
    putMondrianSchemaWithSchemaFileName( "stubFileName", "overwrite=false;retainInlineAnnotations=true" );
    verify( importer ).importFile( argThat( matchBundle( false, acl ) ) );
    verify( catalogService, never() ).removeCatalog( eq( "sales" ), nullable( IPentahoSession.class ) );
  }

  @Test
  public void testPutMondrianSchemaNoPublishPermissions() throws Exception {
    analysisService = new AnalysisService() {
      @Override
      protected void accessValidation() throws PentahoAccessControlException {
        throw new PentahoAccessControlException();
      }
    };

    try {
      putMondrianSchemaWithSchemaFileName( "stubFileName" );
      fail();
    } catch ( PentahoAccessControlException e ) {
      // expected
    }
    verify( importer, never() ).importFile( any() );
    verify( catalogService, never() ).removeCatalog( nullable( String.class ), nullable( IPentahoSession.class ) );
  }

  private BaseMatcher<IPlatformImportBundle> matchBundle( final boolean overwrite, final RepositoryFileAclDto acl ) {
    return new BaseMatcher<IPlatformImportBundle>() {
      @Override
      public void describeTo( final Description description ) {
      }

      @Override
      public boolean matches( final Object item ) {
        RepositoryFileImportBundle bundle = (RepositoryFileImportBundle) item;
        return bundle.getName().equals( "sales" ) && bundle.isOverwriteInRepository() == overwrite && bundle.getAcl()
            .equals( new RepositoryFileAclAdapter().unmarshal( acl ) );
      }
    };
  }

  @Test
  public void testDoGetAnalysisFilesAsDownload() throws Exception {
    allAccess();
    final Map<String, InputStream> sampleData = analysisService.doGetAnalysisFilesAsDownload( "SampleData" );
    assertEquals( 1, sampleData.size() );
    final FileInputStream inputStream = new FileInputStream( "target/test-classes/solution1/etc/mondrian/SampleData/schema.xml" );
    assertEquals( IOUtils.toString( inputStream ), IOUtils.toString( sampleData.get( "SampleData.mondrian.xml" ) ) );
  }

  @Test( expected = PentahoAccessControlException.class )
  public void testDoGetAnalysisFilesAsDownloadError() throws Exception {
    when( policy.isAllowed( nullable( String.class ) ) ).thenReturn( true );
    when( permissionHandler.hasDataAccessPermission( nullable( IPentahoSession.class ) ) ).thenReturn( false );
    analysisService.doGetAnalysisFilesAsDownload( "SampleData" );
  }

  @Test
  public void testRemoveAnalysisRequiresMultiplePermissions() throws Exception {
    testRemove( true, true, true );
    testRemove( false, false, false );
    testRemove( true, true, false );
    testRemove( true, false, true );
    testRemove( false, true, true );
    testRemove( false, false, true );
    testRemove( true, false, false );
  }

  private void testRemove( final boolean hasRead, final boolean hasCreate, final boolean hasAdmin )
      throws PentahoAccessControlException {
    when( policy.isAllowed( RepositoryReadAction.NAME ) ).thenReturn( hasRead );
    when( policy.isAllowed( RepositoryCreateAction.NAME ) ).thenReturn( hasCreate );
    when( policy.isAllowed( AdministerSecurityAction.NAME ) ).thenReturn( hasAdmin );
    if ( hasRead && hasCreate && hasAdmin ) {
      when( policy.isAllowed( nullable( String.class ) ) ).thenReturn( true );
    }
    try {
      analysisService.removeAnalysis( "analysisId" );
      if ( hasRead && hasCreate && hasAdmin ) {
        verify( catalogService ).removeCatalog( eq( "analysisId" ), nullable( IPentahoSession.class ) );
      } else {
        fail( "should have got exception" );
      }
    } catch ( PentahoAccessControlException e ) {
      if ( hasRead && hasCreate && hasAdmin ) {
        fail( "should not have got exception" );
      } else {
        verify( catalogService, never() ).removeCatalog( nullable( String.class ), nullable( IPentahoSession.class ) );
      }
    }
    Mockito.reset( policy, catalogService );
  }

  @Test
  public void testGetAnalysisDatasourceIds() throws Exception {
    // Has xmi but it is not a DSW
    final MondrianCatalog foodmartCatalog = new MondrianCatalog( "foodmart", "info", "file:///place",
        new MondrianSchema( "foodmart", Collections.emptyList() ) );
    // Has xmi and it is a DSW
    final MondrianCatalog foodmartCatalog2 = new MondrianCatalog( "foodmart2", "info", "file:///place",
        new MondrianSchema( "foodmart2", Collections.emptyList() ) );
    // Does not have an xmi
    final MondrianCatalog foodmartCatalog3 = new MondrianCatalog( "foodmart3", "info", "file:///place",
      new MondrianSchema( "foodmart3", Collections.emptyList() ) );
    final List<MondrianCatalog> catalogs = Arrays.asList( foodmartCatalog, foodmartCatalog2, foodmartCatalog3 );
    doReturn( catalogs ).when( catalogService ).listCatalogs( nullable( IPentahoSession.class ), eq( false ) );
    final HashSet<String> domainIds = Sets.newHashSet( "foodmart.xmi", "foodmart2.xmi", "sample.xmi" );
    doReturn( domainIds ).when( metadataRepository ).getDomainIds();

    Domain mockDomain = mock( Domain.class );
    when( metadataRepository.getDomain( "foodmart.xmi") ).thenReturn( mockDomain );
    LogicalModel mockLogicalModel = mock( LogicalModel.class );
    when( mockLogicalModel.getProperty( "AGILE_BI_GENERATED_SCHEMA" ) ).thenReturn( null );
    when( mockDomain.getLogicalModels() ).thenReturn( Arrays.asList( mockLogicalModel ) );

    Domain mockDomain2 = mock( Domain.class );
    when( metadataRepository.getDomain( "foodmart2.xmi") ).thenReturn( mockDomain2 );
    LogicalModel mockLogicalModel2 = mock( LogicalModel.class );
    when( mockLogicalModel2.getProperty( "AGILE_BI_GENERATED_SCHEMA" ) ).thenReturn( true );
    when( mockDomain2.getLogicalModels() ).thenReturn( Arrays.asList( mockLogicalModel2 ) );

    final List<String> response = analysisService.getAnalysisDatasourceIds();
    assertEquals( Arrays.asList( "foodmart", "foodmart3" ), response );
  }

  @Test
  public void testGetAnalysisDatasourceAcl() throws Exception {
    allAccess();
    final String catalogName = "SampleData";
    final RepositoryFileAcl expectedAcl = new RepositoryFileAcl.Builder( "owner" ).build();
    when( catalogService.getAclFor( catalogName ) ).thenReturn( expectedAcl );
    final MondrianCatalog mondrianCatalog = mock( MondrianCatalog.class );
    when( catalogService.getCatalog( eq( catalogName ), nullable( IPentahoSession.class ) ) ).thenReturn( mondrianCatalog );
    final RepositoryFileAclDto actualAcl = analysisService.getAnalysisDatasourceAcl( catalogName );
    assertEquals( expectedAcl, new RepositoryFileAclAdapter().unmarshal( actualAcl ) );
  }

  @Test
  public void testGetAnalysisDatasourceAclNoAcl() throws Exception {
    allAccess();
    final String catalogName = "catalogName";
    final MondrianCatalog mondrianCatalog = mock( MondrianCatalog.class );
    when( catalogService.getCatalog( eq( catalogName ), nullable( IPentahoSession.class ) ) ).thenReturn( mondrianCatalog );
    when( catalogService.getAclFor( catalogName ) ).thenReturn( null );
    final RepositoryFileAclDto aclDto = analysisService.getAnalysisDatasourceAcl( catalogName );
    assertNull( aclDto );
  }

  @Test
  public void testSetAnalysisDatasourceAcl() throws Exception {
    allAccess();
    final String catalogName = "catalogName";
    final RepositoryFileAclDto aclDto = new RepositoryFileAclDto();
    aclDto.setOwner( "owner" );
    aclDto.setOwnerType( RepositoryFileSid.Type.USER.ordinal() );
    final MondrianCatalog mondrianCatalog = mock( MondrianCatalog.class );
    when( catalogService.getCatalog( eq( catalogName ), nullable( IPentahoSession.class ) ) ).thenReturn( mondrianCatalog );
    analysisService.setAnalysisDatasourceAcl( catalogName, aclDto );
    verify( catalogService ).setAclFor( eq( catalogName ), eq( new RepositoryFileAclAdapter().unmarshal( aclDto ) ) );
  }

  @Test
  public void testSetAnalysisDatasourceAclNoAcl() throws Exception {
    allAccess();
    String catalogName = "catalogName";
    final MondrianCatalog mondrianCatalog = mock( MondrianCatalog.class );
    when( catalogService.getCatalog( eq( catalogName ), nullable( IPentahoSession.class ) ) ).thenReturn( mondrianCatalog );
    analysisService.setAnalysisDatasourceAcl( catalogName, null );
    verify( catalogService ).setAclFor( eq( catalogName ), (RepositoryFileAcl) isNull() );
  }

  @Test( expected = PlatformImportException.class )
  public void testPutNullMondrianSchema() throws Exception {
    putMondrianSchemaWithSchemaFileName( null );
  }

  @Test( expected = PlatformImportException.class )
  public void testPutXmiMondrianSchema() throws Exception {
    putMondrianSchemaWithSchemaFileName( "sample.xmi" );
  }

  @Test
  public void testPutEmptyMondrianSchema() throws Exception {
    putMondrianSchemaWithSchemaFileName( "" );
  }

  @Test
  public void testGetSchemaName() throws Exception {
    AnalysisService analysis = Mockito.spy( new AnalysisService() );
    String xml = "<Schema name=\"Test4\"></Schema>";
    InputStream schema = new ByteArrayInputStream( xml.getBytes() );
    doReturn( new com.sun.xml.stream.ZephyrParserFactory() ).when( analysis ).getXMLInputFactory();
    String domainId = analysis.getSchemaName( null, schema );
    assertEquals( "Test4", domainId);
  }
  @Test
  public void testGetValueOfNullAndBlankParameters() throws Exception {
    java.lang.reflect.Method getValue = AnalysisService.class.getDeclaredMethod( "getValue", String.class, String.class );
    getValue.setAccessible( true );
    assertNull( getValue.invoke( analysisService, null, "DataSource" ) );
    assertNull( getValue.invoke( analysisService, "  ", "DataSource" ) );
    assertEquals( "x", getValue.invoke( analysisService, "datasource=x", "DataSource" ) );
  }

  @Test
  public void testBlankParametersAndANameMakeTheConnectString() throws Exception {
    assertEquals( "Provider=mondrian;DataSource=\"Sales\";EnableXmla=true",
      analysisService.connectionParameters( " Sales ", "", true ) );
    assertEquals( "Provider=mondrian;DataSource=\"Sales\";EnableXmla=false",
      analysisService.connectionParameters( "Sales", null, false ) );
  }

  @Test
  public void testTheNameIsAppendedToParametersWithoutAConnection() throws Exception {
    assertEquals( "overwrite=false;DataSource=\"Sales\"", analysisService.connectionParameters( "Sales", "overwrite=false; ", false ) );
    assertEquals( "overwrite=false;DataSource=\"Sales\"", analysisService.connectionParameters( "Sales", "overwrite=false", false ) );
  }

  @Test
  public void testAQuoteInTheNameIsDoubled() throws Exception {
    assertEquals( "Provider=mondrian;DataSource=\"O'Brien \"\"HR\"\"\";EnableXmla=false",
      analysisService.connectionParameters( "O'Brien \"HR\"", "", false ) );
  }

  @Test
  public void testTheConnectionInTheParametersWins() throws Exception {
    assertEquals( "datasource=Sales", analysisService.connectionParameters( "Other", "datasource=Sales", false ) );
  }

  @Test
  public void testNoConnectionAtAllIsRefusedWhenParametersAreBlank() throws Exception {
    for ( String parameters : new String[] { null, "", "  " } ) {
      try {
        analysisService.connectionParameters( " ", parameters, false );
        fail();
      } catch ( PlatformImportException e ) {
        assertEquals( PlatformImportException.PUBLISH_GENERAL_ERROR, e.getErrorStatus() );
        assertTrue( e.getMessage(), e.getMessage().contains( "datasourceName" ) );
      }
    }
    assertEquals( "overwrite=true", analysisService.connectionParameters( null, "overwrite=true", false ) );
  }

  @Test
  public void testAnUploadWithoutAFileIsRefusedAfterThePermissionCheck() throws Exception {
    policyAccess();
    try {
      analysisService.putMondrianSchema( null, null, "sales", null, "sample", true, false, "", acl );
      fail();
    } catch ( PlatformImportException e ) {
      assertEquals( PlatformImportException.PUBLISH_GENERAL_ERROR, e.getErrorStatus() );
      assertTrue( e.getMessage(), e.getMessage().contains( "uploadAnalysis" ) );
    }
    verify( importer, never() ).importFile( any() );
  }

  @Test
  public void testAnInternalConnectionIsRefusedBeforeAnythingIsStored() throws Exception {
    for ( String[] upload : new String[][] { { "Hibernate", "overwrite=true" }, { null, "DataSource=Hibernate" } } ) {
      policyAccess();
      FormDataContentDisposition info = mock( FormDataContentDisposition.class );
      when( info.getFileName() ).thenReturn( "stubFileName" );
      try {
        analysisService.putMondrianSchema( getSchemaAsStream(), info, "sample", null, upload[ 0 ], true, false, upload[ 1 ], acl );
        fail();
      } catch ( PlatformImportException e ) {
        assertEquals( PlatformImportException.PUBLISH_GENERAL_ERROR, e.getErrorStatus() );
      }
    }
    verify( importer, never() ).importFile( any() );
    verify( catalogService, never() ).removeCatalog( nullable( String.class ), nullable( IPentahoSession.class ) );
  }

  private void putMondrianSchemaWithSchemaFileName( String fileName ) throws Exception {
    String params = "overwrite=true;retainInlineAnnotations=true";
    putMondrianSchemaWithSchemaFileName( fileName, params );
  }

  private void putMondrianSchemaWithSchemaFileName( String fileName, String parameters ) throws Exception {
    policyAccess();
    FormDataContentDisposition schemaFileInfoMock = mock( FormDataContentDisposition.class );
    if ( fileName != null ) {
      when( schemaFileInfoMock.getFileName() ).thenReturn( fileName );
    }
    InputStream schema = getSchemaAsStream();
    analysisService.putMondrianSchema( schema, schemaFileInfoMock, "sample", null, "sample", true, false, parameters, acl );
  }
}
