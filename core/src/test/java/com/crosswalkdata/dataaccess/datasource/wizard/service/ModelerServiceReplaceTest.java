/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.datasource.wizard.service;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.pentaho.agilebi.modeler.BaseModelerWorkspaceHelper;
import org.pentaho.agilebi.modeler.geo.GeoContext;
import org.pentaho.agilebi.modeler.geo.GeoContextFactory;
import org.pentaho.agilebi.modeler.geo.GeoContextPropertiesProvider;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.LogicalTable;
import org.pentaho.metadata.model.SqlDataSource;
import org.pentaho.metadata.model.SqlPhysicalColumn;
import org.pentaho.metadata.model.SqlPhysicalModel;
import org.pentaho.metadata.model.SqlPhysicalTable;
import org.pentaho.metadata.model.concept.types.AggregationType;
import org.pentaho.metadata.model.concept.types.DataType;
import org.pentaho.metadata.model.concept.types.LocalizedString;
import org.pentaho.metadata.model.concept.types.TargetTableType;
import org.pentaho.metadata.repository.IMetadataDomainRepository;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.api.engine.IUserRoleListService;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.dataaccess.dataset.source.ModelSourceGuard;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.DSWDatasourceServiceImpl;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.ModelerService;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.StandaloneSession;
import org.pentaho.platform.plugin.action.mondrian.catalog.IMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalog;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException;
import org.pentaho.platform.repository2.unified.jcr.JcrAclNodeHelper;
import org.pentaho.pms.messages.util.LocaleHelper;
import org.pentaho.test.platform.engine.core.MicroPlatform;

import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Saving a model over an existing catalog: replaced in place, rights checked first, own databases refused. */
public class ModelerServiceReplaceTest {
  private static final String NAME = "sales";

  private MicroPlatform platform;
  private IAuthorizationPolicy policy;
  private IMetadataDomainRepository metadata;
  private IMondrianCatalogService catalogs;
  private IUnifiedRepository files;
  private ModelerService service;
  private Domain domain;
  private final RepositoryFile folder =
    new RepositoryFile.Builder( "folder", NAME ).path( "/etc/mondrian/" + NAME ).build();

  @Before
  public void setUp() throws Exception {
    TestConnections.modelsNameOrdinaryConnections();
    platform = new MicroPlatform();
    metadata = mock( IMetadataDomainRepository.class );
    catalogs = mock( IMondrianCatalogService.class );
    files = mock( IUnifiedRepository.class );
    policy = mock( IAuthorizationPolicy.class );
    when( policy.isAllowed( anyString() ) ).thenReturn( true );
    IPluginResourceLoader loader = mock( IPluginResourceLoader.class );
    platform.defineInstance( IMetadataDomainRepository.class, metadata );
    platform.defineInstance( IMondrianCatalogService.class, catalogs );
    platform.defineInstance( IUnifiedRepository.class, files );
    platform.defineInstance( IAuthorizationPolicy.class, policy );
    platform.defineInstance( IPluginResourceLoader.class, loader );
    platform.defineInstance( IUserRoleListService.class, mock( IUserRoleListService.class ) );
    platform.defineInstance( String.class, "admin" );
    platform.start();
    PentahoSessionHolder.setSession( new StandaloneSession( "admin" ) );

    service = new ModelerService() {
      @Override
      protected void initKettle() {
      }
    };
    DSWDatasourceServiceImpl datasources = mock( DSWDatasourceServiceImpl.class );
    when( datasources.getGeoContext() ).thenReturn( geoContext() );
    service.setDatasourceService( datasources );
    domain = domain( "Sales DB", "MODEL" );
  }

  @After
  public void tearDown() {
    PentahoSessionHolder.removeSession();
    platform.stop();
  }

  @AfterClass
  public static void resetGuard() {
    ModelSourceGuard.use( null );
  }

  private void catalogExists() {
    when( files.getFile( "/etc/mondrian/" + NAME ) ).thenReturn( folder );
    when( catalogs.getCatalog( eq( NAME ), any( IPentahoSession.class ) ) ).thenReturn( mock( MondrianCatalog.class ) );
  }

  /** The rights helper the platform class builds: everything allowed, or only what is listed. */
  private static MockedConstruction<JcrAclNodeHelper> rights( boolean allowed ) {
    return Mockito.mockConstruction( JcrAclNodeHelper.class,
      ( helper, context ) -> when( helper.canAccess( any(), any() ) ).thenReturn( allowed ) );
  }

  @Test
  public void anExistingCatalogIsPreparedAndAddedWithOverwriteNeverRemoved() throws Exception {
    catalogExists();
    when( files.getFile( "/etc/mondrian/" + NAME + "/annotations.xml" ) )
      .thenReturn( new RepositoryFile.Builder( "a", "annotations.xml" ).build() );
    try ( MockedConstruction<JcrAclNodeHelper> ignored = rights( true ) ) {
      assertNull( service.serializeModels( domain, NAME ) );
    }
    verify( files ).deleteFile( eq( "a" ), eq( true ), any() );
    verify( catalogs, never() ).removeCatalog( anyString(), any( IPentahoSession.class ) );
    verify( catalogs, times( 1 ) ).addCatalog( any( MondrianCatalog.class ), eq( true ), any( IPentahoSession.class ) );
    verify( metadata ).storeDomain( any( Domain.class ), eq( true ) );
  }

  @Test
  public void aNewNameIsNotPrepared() throws Exception {
    try ( MockedConstruction<JcrAclNodeHelper> ignored = rights( true ) ) {
      service.serializeModels( domain, NAME );
    }
    verify( files, never() ).deleteFile( any(), anyBoolean(), any() );
    verify( catalogs, never() ).removeCatalog( anyString(), any( IPentahoSession.class ) );
    verify( catalogs, times( 1 ) ).addCatalog( any( MondrianCatalog.class ), eq( true ), any( IPentahoSession.class ) );
  }

  @Test
  public void aRefusalOfTheCatalogRightsLeavesEverythingAsItWas() throws Exception {
    catalogExists();
    MondrianCatalogServiceException refused;
    try ( MockedConstruction<JcrAclNodeHelper> ignored = rights( false ) ) {
      refused = assertThrows( MondrianCatalogServiceException.class, () -> service.serializeModels( domain, NAME ) );
    }
    assertEquals( MondrianCatalogServiceException.Reason.ACCESS_DENIED, refused.getReason() );
    verifyNoInteractions( metadata, catalogs );
    verify( files, never() ).deleteFile( any(), anyBoolean(), any() );
  }

  @Test
  public void aRefusalOfAConnectionLeavesEverythingAsItWas() throws Exception {
    domain = domain( "Hibernate", "MODEL" );
    catalogExists();
    IllegalArgumentException refused;
    try ( MockedConstruction<JcrAclNodeHelper> ignored = rights( true ) ) {
      refused = assertThrows( IllegalArgumentException.class, () -> service.serializeModels( domain, NAME ) );
    }
    assertEquals( ModelSourceGuard.domainReason( domain ), refused.getMessage() );
    verifyNoInteractions( metadata, catalogs );
    verify( files, never() ).deleteFile( any(), anyBoolean(), any() );
  }

  @Test
  public void aCatalogConnectionNamingAnInternalDatabaseAmongOthersIsRefused() throws Exception {
    // the physical model's id is what the catalog's connect string names as its data source
    domain = domain( "Sales DB", "ordinary\";DataSource=\"Hibernate" );
    IllegalArgumentException refused;
    try ( MockedConstruction<JcrAclNodeHelper> ignored = rights( true ) ) {
      refused = assertThrows( IllegalArgumentException.class, () -> service.serializeModels( domain, NAME ) );
    }
    assertEquals( ModelSourceGuard.mondrianReason( "Provider=mondrian;DataSource=\"" + ModelerService.getMondrianDatasource( domain )
      + "\"" ), refused.getMessage() );
    verifyNoInteractions( metadata, catalogs );
  }

  @Test
  public void aRefusedCatalogConnectionIsNotCheckedWithoutOlap() throws Exception {
    domain = domain( "Sales DB", "ordinary\";DataSource=\"Hibernate" );
    try ( MockedConstruction<JcrAclNodeHelper> ignored = rights( true ) ) {
      service.serializeModels( domain, NAME, false );
    }
    verify( metadata ).storeDomain( any( Domain.class ), eq( true ) );
    verifyNoInteractions( catalogs );
  }

  @Test
  public void withoutOlapTheCatalogRightsAreNotAsked() throws Exception {
    catalogExists();
    try ( MockedConstruction<JcrAclNodeHelper> helpers = rights( false ) ) {
      service.serializeModels( domain, NAME, false );
      assertEquals( 0, helpers.constructed().size() );
    }
    verify( metadata ).storeDomain( any( Domain.class ), eq( true ) );
    verifyNoInteractions( catalogs );
  }

  @Test
  public void withoutTheDataAccessPermissionNothingHappensAndNothingIsChecked() throws Exception {
    catalogExists();
    when( policy.isAllowed( anyString() ) ).thenReturn( false );
    try ( MockedConstruction<JcrAclNodeHelper> helpers = rights( false ) ) {
      assertNull( service.serializeModels( domain, NAME ) );
      assertEquals( 0, helpers.constructed().size() );
    }
    verifyNoInteractions( metadata, catalogs );
  }

  @Test
  public void checkingWithNoDomainAndNoCatalogChangesNothingAndDoesNotThrow() throws Exception {
    try ( MockedConstruction<JcrAclNodeHelper> helpers = rights( false ) ) {
      ModelerService.checkMayReplace( NAME );
      ModelerService.checkMayReplace( NAME + ".xmi" );
      assertEquals( 0, helpers.constructed().size() );
    }
    verify( files, never() ).deleteFile( any(), anyBoolean(), any() );
    verifyNoInteractions( metadata, catalogs );
  }

  @Test
  public void checkingAnExistingCatalogAsksTheCallersRightsWithoutChangingIt() throws Exception {
    catalogExists();
    try ( MockedConstruction<JcrAclNodeHelper> ignored = rights( true ) ) {
      ModelerService.checkMayReplace( NAME + BaseModelerWorkspaceHelper.OLAP_SUFFIX ); // the OLAP suffix is not part of the catalog's name
    }
    try ( MockedConstruction<JcrAclNodeHelper> ignored = rights( false ) ) {
      MondrianCatalogServiceException refused =
        assertThrows( MondrianCatalogServiceException.class, () -> ModelerService.checkMayReplace( NAME ) );
      assertEquals( MondrianCatalogServiceException.Reason.ACCESS_DENIED, refused.getReason() );
    }
    verify( files, never() ).deleteFile( any(), anyBoolean(), any() );
    verifyNoInteractions( metadata, catalogs );
  }

  private static GeoContext geoContext() throws Exception {
    Properties p = new Properties();
    p.setProperty( "geo.roles", "continent, country, state, city, postal_code" );
    p.setProperty( "geo.dimension.name", "Geography" );
    p.setProperty( "geo.continent.aliases", "continent" );
    p.setProperty( "geo.country.aliases", "country, ctry" );
    p.setProperty( "geo.state.aliases", "state, province, st, stateprovince" );
    p.setProperty( "geo.state.required-parents", "country" );
    p.setProperty( "geo.city.aliases", "city, town" );
    p.setProperty( "geo.city.required-parents", "country, state" );
    p.setProperty( "geo.postal_code.aliases", "zip, postal code, zip code" );
    p.setProperty( "geo.postal_code.required-parents", "country" );
    p.setProperty( "geo.latitude.aliases", "lat, latitude" );
    p.setProperty( "geo.longitude.aliases", "long, lng, longitude" );
    return GeoContextFactory.create( new GeoContextPropertiesProvider( p ) );
  }

  /** A one-table model whose JNDI connection is {@code connection}; {@code physicalId} is what a catalog names. */
  private static Domain domain( String connection, String physicalId ) {
    String locale = LocaleHelper.getLocale().toString();
    SqlPhysicalModel model = new SqlPhysicalModel();
    SqlDataSource dataSource = new SqlDataSource();
    dataSource.setType( SqlDataSource.DataSourceType.JNDI );
    dataSource.setDatabaseName( connection );
    model.setDatasource( dataSource );
    SqlPhysicalTable table = new SqlPhysicalTable( model );
    model.getPhysicalTables().add( table );
    table.setTargetTableType( TargetTableType.INLINE_SQL );
    table.setTargetTable( "select * from customers" );
    table.setId( "customers" );
    SqlPhysicalColumn column = new SqlPhysicalColumn( table );
    column.setTargetColumn( "customername" );
    column.setName( new LocalizedString( locale, "Customer Name" ) );
    column.setDescription( new LocalizedString( locale, "Customer Name Desc" ) );
    column.setDataType( DataType.STRING );
    column.setId( "cutomer_customername" );
    table.getPhysicalColumns().add( column );

    LogicalModel logicalModel = new LogicalModel();
    model.setId( physicalId );
    model.setName( new LocalizedString( locale, "My Model" ) );
    LogicalTable logicalTable = new LogicalTable();
    logicalTable.setId( "BT_CUSTOMERS" );
    logicalTable.setPhysicalTable( table );
    logicalModel.getLogicalTables().add( logicalTable );
    logicalModel.setName( new LocalizedString( locale, NAME ) ); // the catalog is named after it
    for ( String id : new String[] { "LC_CUSTOMERNAME", "LC_CUSTOMERNUMBER" } ) {
      LogicalColumn c = new LogicalColumn();
      c.setId( id );
      c.setPhysicalColumn( column );
      c.setAggregationType( AggregationType.COUNT );
      c.setLogicalTable( logicalTable );
      c.setDataType( id.endsWith( "NAME" ) ? DataType.STRING : DataType.NUMERIC );
      logicalTable.addLogicalColumn( c );
    }
    Domain d = new Domain();
    d.addPhysicalModel( model );
    d.addLogicalModel( logicalModel );
    return d;
  }
}
