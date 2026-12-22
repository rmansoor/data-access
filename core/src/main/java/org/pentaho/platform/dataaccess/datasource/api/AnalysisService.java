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



package org.pentaho.platform.dataaccess.datasource.api;

import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.di.core.xml.XMLParserFactoryProducer;
import org.pentaho.metadata.model.Domain;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.api.repository2.unified.IPlatformImportBundle;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;
import org.pentaho.platform.dataaccess.datasource.CatalogReplacement;
import org.pentaho.platform.dataaccess.datasource.wizard.service.ConnectionServiceException;
import org.pentaho.platform.dataaccess.datasource.wizard.service.messages.Messages;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.plugin.action.mondrian.catalog.IAclAwareMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.IMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalog;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalogServiceException;
import org.pentaho.platform.plugin.services.importer.IPlatformImporter;
import org.pentaho.platform.plugin.services.importer.PlatformImportException;
import org.pentaho.platform.plugin.services.importer.RepositoryFileImportBundle;
import org.pentaho.platform.plugin.services.importexport.legacy.MondrianCatalogRepositoryHelper;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.pentaho.platform.api.repository2.unified.RepositoryFile;

public class AnalysisService extends DatasourceService {

  public static final String METADATA_EXT = ".xmi";
  private static final String OVERWRITE_IN_REPOS = "overwrite";
  private static final String DATA_SOURCE = "DataSource";
  private static final String ENABLE_XMLA = "EnableXmla";
  private static final String PARAMETERS = "parameters";
  private static final String DOMAIN_ID = "domain-id";
  private static final String MONDRIAN_MIME_TYPE = "application/vnd.pentaho.mondrian+xml";
  private static final String CATALOG_NAME = "catalogName";
  private static final String UTF_8 = "UTF-8";
  private static final String ZIP_EXTENSION = ".zip";
  private static final String MONDRIAN_FILE_EXTENSION = ".mondrian.xml";
  private static final String ANNOTATIONS_FILE = "annotations.xml";
  private static final Log logger = LogFactory.getLog( AnalysisService.class );
  private static final String ANNOTATION_FOLDER = RepositoryFile.SEPARATOR + "etc"
    + RepositoryFile.SEPARATOR + "mondrian" + RepositoryFile.SEPARATOR;

  /*
   * register the handler in the PentahoSpringObjects.xml for MondrianImportHandler
   */
  protected IPlatformImporter importer;
  protected IAclAwareMondrianCatalogService aclAwareMondrianCatalogService;

  public AnalysisService() {
    importer = PentahoSystem.get( IPlatformImporter.class );
    if ( mondrianCatalogService instanceof IAclAwareMondrianCatalogService ) {
      aclAwareMondrianCatalogService = (IAclAwareMondrianCatalogService) mondrianCatalogService;
    }
  }

  public Map<String, InputStream> doGetAnalysisFilesAsDownload( String analysisId )
    throws PentahoAccessControlException {
    if ( !canManageACL() ) {
      throw new PentahoAccessControlException();
    }

    MondrianCatalogRepositoryHelper helper = createNewMondrianCatalogRepositoryHelper();

    Map<String, InputStream> fileData = helper.getMondrianSchemaFiles( analysisId );
    super.parseMondrianSchemaName( analysisId, fileData );

    return fileData;
  }

  public void removeAnalysis( String analysisId ) throws PentahoAccessControlException {
    try {
      ensureDataAccessPermissionCheck();
    } catch ( ConnectionServiceException e ) {
      throw new PentahoAccessControlException();
    }
    mondrianCatalogService.removeCatalog( fixEncodedSlashParam( analysisId ), getSession() );
  }

  public List<String> getAnalysisDatasourceIds() {
    List<String> analysisIds = new ArrayList<String>();
    List<MondrianCatalog> mockMondrianCatalogList = mondrianCatalogService.listCatalogs( getSession(), false );
    Set<String> ids = metadataDomainRepository.getDomainIds();
    for ( MondrianCatalog mondrianCatalog : mockMondrianCatalogList ) {
      String domainId = mondrianCatalog.getName() + METADATA_EXT;
      if ( ( !ids.contains( domainId ) || !isDSWDatasource( domainId ) ) && shouldListCatalog( mondrianCatalog ) ) {
        analysisIds.add( mondrianCatalog.getName() );
      }

    }
    return analysisIds;

  }

  public void putMondrianSchema( InputStream dataInputStream, FormDataContentDisposition schemaFileInfo,
                                 String catalogName, // Optional
                                 String origCatalogName, // Optional
                                 String datasourceName, // Optional
                                 boolean overwrite, boolean xmlaEnabledFlag, String parameters,
                                 RepositoryFileAclDto acl )
    throws PentahoAccessControlException,
    PlatformImportException, Exception {

    accessValidation();
    if ( dataInputStream == null || schemaFileInfo == null ) {
      throw new PlatformImportException( Messages.getString( "AnalysisService.ERROR_003_NO_FILE" ),
        PlatformImportException.PUBLISH_GENERAL_ERROR );
    }
    String fileName = schemaFileInfo.getFileName();
    // sanity check to prevent common mistake - import of .xmi files.
    // See BISERVER-12815
    fileNameValidation( fileName );
    parameters = addConnection( parameters, datasourceName );

    ZipInputStream zis = null;
    ByteArrayOutputStream mondrian = null;
    ByteArrayOutputStream annotations = null;
    if ( fileName.endsWith( ZIP_EXTENSION ) ) {
      zis = new ZipInputStream( dataInputStream );
      ZipEntry ze = null;
      int len = 0;
      while ( ( ze = zis.getNextEntry() ) != null ) {
        if ( ze.getName().endsWith( MONDRIAN_FILE_EXTENSION ) ) {
          IOUtils.copy( zis, mondrian = new ByteArrayOutputStream() );
        } else if ( ze.getName().equals( ANNOTATIONS_FILE ) ) {
          IOUtils.copy( zis, annotations = new ByteArrayOutputStream() );
        }
        zis.closeEntry();
      }
      if ( mondrian != null ) {
        dataInputStream = new ByteArrayInputStream( mondrian.toByteArray() );
      }
    }
    try {
      processMondrianImport(
        dataInputStream, catalogName, origCatalogName, overwrite, xmlaEnabledFlag, parameters, fileName, acl );
      if ( annotations != null ) {
        String catName = ( catalogName != null ) ? catalogName : fileName.substring( 0, fileName.indexOf( '.' ) );
        ByteArrayInputStream annots = new ByteArrayInputStream( annotations.toByteArray() );
        IPlatformImportBundle mondrianBundle = new RepositoryFileImportBundle.Builder()
          .input( annots ).path( ANNOTATION_FOLDER + catName )
          .name( ANNOTATIONS_FILE ).charSet( "UTF-8" ).overwriteFile( true )
          .mime( "text/xml" ).withParam( "domain-id", catName )
          .build();
        // do import
        importer.importFile( mondrianBundle );
        logger.debug( "imported mondrian annotations" );
        annots.close();
      }
    } finally {
      if ( zis != null ) {
        zis.close();
      }
      if ( mondrian != null ) {
        mondrian.close();
      }
      if ( annotations != null ) {
        annotations.close();
      }
    }
  }

  public RepositoryFileAclDto getAnalysisDatasourceAcl( String analysisId )
    throws PentahoAccessControlException, FileNotFoundException {
    checkAnalysisExists( analysisId );

    if ( aclAwareMondrianCatalogService != null ) {
      final RepositoryFileAcl acl = aclAwareMondrianCatalogService.getAclFor( analysisId );
      return acl == null ? null : repositoryFileAclAdapter.marshal( acl );
    }
    return null;
  }

  public void setAnalysisDatasourceAcl( String analysisId, RepositoryFileAclDto aclDto )
    throws PentahoAccessControlException, FileNotFoundException {
    checkAnalysisExists( analysisId );

    final RepositoryFileAcl acl = aclDto == null ? null : repositoryFileAclAdapter.unmarshal( aclDto );
    if ( aclAwareMondrianCatalogService != null ) {
      aclAwareMondrianCatalogService.setAclFor( analysisId, acl );
    }
    flushDataSources();
  }

  private void checkAnalysisExists( String analysisId ) throws FileNotFoundException, PentahoAccessControlException {
    if ( !canManageACL() ) {
      throw new PentahoAccessControlException();
    }
    if ( mondrianCatalogService.getCatalog( analysisId, PentahoSessionHolder.getSession() ) == null ) {
      throw new FileNotFoundException( analysisId + " doesn't exist" );
    }
  }

  /**
   * This is the main method that handles the actual Import Handler to persist to PUR
   *
   * @param dataInputStream
   * @param catalogName
   * @param overwrite
   * @param xmlaEnabledFlag
   * @param parameters
   * @param fileName
   * @param acl
   *   acl information for the data source. This parameter is optional.
   * @throws PlatformImportException
   */
  protected void processMondrianImport( InputStream dataInputStream, String catalogName, String origCatalogName,
                                        boolean overwrite, boolean xmlaEnabledFlag, String parameters, String fileName,
                                        RepositoryFileAclDto acl )
    throws PlatformImportException {
    // the platform's own databases are never a model's source (as for datasets)
    String refused = org.pentaho.platform.dataaccess.dataset.source.ModelSourceGuard.mondrianReason( parameters );
    if ( refused != null ) {
      throw new PlatformImportException( refused, PlatformImportException.PUBLISH_DATASOURCE_ERROR );
    }
    boolean overWriteInRepository = determineOverwriteFlag( parameters, overwrite );
    IPlatformImportBundle bundle =
      createPlatformBundle(
        parameters, dataInputStream, catalogName, overWriteInRepository, fileName, xmlaEnabledFlag, acl );
    final boolean renamed = isChangeCatalogName( origCatalogName, bundle );
    if ( renamed ) {
      RepositoryFileAcl settings;
      try {
        settings = CatalogReplacement.settingsForNewName( origCatalogName, bundle.getName() );
      } catch ( MondrianCatalogServiceException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new PlatformImportException( e.getMessage(), PlatformImportException.PUBLISH_GENERAL_ERROR, e );
      }
      if ( acl == null && settings != null ) {
        bundle.setAcl( settings );
        bundle.setApplyAclSettings( true );
      }
    }
    if ( isOverwriteAnnotations( parameters, overWriteInRepository ) ) {
      IMondrianCatalogService catalogService =
        PentahoSystem.get( IMondrianCatalogService.class, PentahoSessionHolder.getSession() );
      MondrianCatalog catalog = catalogService.getCatalog( bundle.getName(), PentahoSessionHolder.getSession() );
      if ( catalog != null ) {
        CatalogReplacement.prepare( bundle.getName() );
      }
    }
    importer.importFile( bundle );
    if ( renamed ) { // last, so that it is still there when the import fails
      IMondrianCatalogService catalogService =
        PentahoSystem.get( IMondrianCatalogService.class, PentahoSessionHolder.getSession() );
      catalogService.removeCatalog( origCatalogName, PentahoSessionHolder.getSession() );
    }
  }

  private boolean isChangeCatalogName( final String origCatalogName, final IPlatformImportBundle bundle ) {
    // MONDRIAN-1731
    // we are importing a mondrian catalog with a new schema (during edit), remove the old catalog first
    // processing the bundle without doing this will result in a new catalog, giving the effect of adding
    // a catalog rather than editing
    return !StringUtils.isEmpty( origCatalogName ) && !bundle.getName().equals( origCatalogName );
  }

  private boolean isOverwriteAnnotations( final String parameters, final boolean overWriteInRepository ) {
    return overWriteInRepository && !"true".equalsIgnoreCase( getValue( parameters, "retainInlineAnnotations" ) );
  }

  /**
   * helper method to calculate the overwrite in repos flag from parameters or passed value
   *
   * @param parameters
   * @param overWriteInRepository
   * @return boolean if overwrite is allowed
   */
  private boolean determineOverwriteFlag( String parameters, boolean overWriteInRepository ) {
    String overwriteStr = getValue( parameters, OVERWRITE_IN_REPOS );
    if ( overwriteStr != null ) {
      overWriteInRepository = "True".equalsIgnoreCase( overwriteStr ) ? true : false;
    } // if there is a conflict - parameters win?
    return overWriteInRepository;
  }

  /**
   * helper method to create the platform bundle used by the Jcr repository
   *
   * @param parameters
   * @param dataInputStream
   * @param catalogName
   * @param overWriteInRepository
   * @param fileName
   * @param xmlaEnabled
   * @param acl
   *   acl information for the data source. This parameter is optional.
   * @return IPlatformImportBundle
   */
  private IPlatformImportBundle createPlatformBundle( String parameters, InputStream dataInputStream,
                                                      String catalogName, boolean overWriteInRepository,
                                                      String fileName, boolean xmlaEnabled, RepositoryFileAclDto acl ) {

    byte[] bytes = null;
    try {
      bytes = IOUtils.toByteArray( dataInputStream );
      if ( bytes.length == 0 && catalogName != null ) {
        MondrianCatalogRepositoryHelper helper =
          new MondrianCatalogRepositoryHelper( PentahoSystem.get( IUnifiedRepository.class ) );
        Map<String, InputStream> fileData = helper.getMondrianSchemaFiles( catalogName );
        dataInputStream = fileData.get( "schema.xml" );
        bytes = IOUtils.toByteArray( dataInputStream );
      }
    } catch ( IOException e ) {
      logger.error( e );
    }

    String domainId =
      this.determineDomainCatalogName( parameters, catalogName, fileName, new ByteArrayInputStream( bytes ) );

    RepositoryFileImportBundle.Builder bundleBuilder =
      new RepositoryFileImportBundle.Builder().input( new ByteArrayInputStream( bytes ) ).charSet( UTF_8 ).hidden(
        false ).name( domainId ).overwriteFile( overWriteInRepository ).mime( MONDRIAN_MIME_TYPE ).withParam(
        PARAMETERS, parameters ).withParam( DOMAIN_ID, domainId );
    if ( acl != null ) {
      bundleBuilder.acl( repositoryFileAclAdapter.unmarshal( acl ) ).applyAclSettings( true );
    }
    bundleBuilder.withParam( ENABLE_XMLA, Boolean.toString( xmlaEnabled ) );

    IPlatformImportBundle bundle = bundleBuilder.build();
    return bundle;
  }

  /**
   * The parameters with the connection from the datasourceName field, when they don't name one themselves (CWBA-410).
   *
   * @throws PlatformImportException without parameters and without a name: the catalog would have no connection
   */
  private String addConnection( String parameters, String datasourceName ) throws PlatformImportException {
    boolean noParameters = StringUtils.isBlank( parameters );
    if ( StringUtils.isBlank( datasourceName ) ) {
      if ( noParameters ) {
        throw new PlatformImportException( Messages.getString( "AnalysisService.ERROR_004_NO_CONNECTION" ),
          PlatformImportException.PUBLISH_GENERAL_ERROR );
      }
      return parameters;
    }
    if ( !noParameters && getValue( parameters, DATA_SOURCE ) != null ) {
      return parameters;
    }
    mondrian.olap.Util.PropertyList connection = new mondrian.olap.Util.PropertyList();
    connection.put( DATA_SOURCE, datasourceName ); // toString quotes the name where it needs to
    return noParameters ? connection.toString() : StringUtils.stripEnd( parameters, "; " ) + ";" + connection;
  }

  /**
   * convert string to property to do a lookup "Provider=Mondrian;DataSource=Pentaho"
   *
   * @param parameters
   * @param key
   * @return
   */
  private String getValue( String parameters, String key ) {
    mondrian.olap.Util.PropertyList propertyList = mondrian.olap.Util.parseConnectString( parameters );
    return propertyList.get( key );
  }

  // for unit test
  XMLInputFactory getXMLInputFactory() {
    return XMLParserFactoryProducer.createSecureXMLInputFactory();
  }

  String getSchemaName( String encoding, InputStream inputStream ) throws XMLStreamException, IOException {
    String domainId = null;
    XMLStreamReader reader = null;
    try {
      XMLInputFactory factory = getXMLInputFactory();
      factory.setProperty( XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false );
      factory.setProperty( XMLInputFactory.IS_COALESCING, Boolean.TRUE );
      factory.setProperty( XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE );
      if ( StringUtils.isEmpty( encoding ) ) {
        reader = factory.createXMLStreamReader( inputStream );
      } else {
        reader = factory.createXMLStreamReader( inputStream, encoding );
      }

      while ( reader.next() != XMLStreamReader.END_DOCUMENT ) {
        if ( reader.getEventType() == XMLStreamReader.START_ELEMENT
          && reader.getLocalName().equalsIgnoreCase( "Schema" ) ) {
          domainId = reader.getAttributeValue( "", "name" );
          if ( domainId == null ) {
            domainId = reader.getAttributeValue( null, "name" );
          }
          return domainId;
        }
      }
    } finally {
      if ( reader != null ) {
        reader.close();
      }
      inputStream.reset();
    }

    return domainId;
  }

  /**
   * helper method to calculate the domain id from the parameters, file name, or pass catalog
   *
   * @param parameters
   * @param catalogName
   * @param fileName
   * @return Look up name from parameters or file name or passed in catalog name
   */
  private String determineDomainCatalogName( String parameters, String catalogName, String fileName,
                                             InputStream inputStream ) {
    /*
     * Try to resolve the domainId out of the mondrian schema name. If not present then use the catalog name parameter
     * or finally the file name.
     */
    String domainId = null;
    try {
      domainId = getSchemaName( null, inputStream );
    } catch ( Exception e ) {
      try {
        domainId = getSchemaName( UTF_8, inputStream );
      } catch ( Exception e1 ) {
        logger.error( e1 );
      }
    }
    if ( !StringUtils.isEmpty( domainId ) ) {
      return domainId;
    }

    domainId = ( getValue( parameters, CATALOG_NAME ) == null ) ? catalogName : getValue( parameters, CATALOG_NAME );
    if ( domainId == null || "".equals( domainId ) ) {
      if ( fileName.contains( "." ) ) {
        domainId = fileName.substring( 0, fileName.indexOf( "." ) );
      } else {
        domainId = fileName;
      }
    } else {
      if ( domainId.contains( "." ) ) {
        domainId = domainId.substring( 0, domainId.indexOf( "." ) );
      }
    }
    return domainId;
  }

  protected MondrianCatalogRepositoryHelper createNewMondrianCatalogRepositoryHelper() {
    return new MondrianCatalogRepositoryHelper( PentahoSystem.get( IUnifiedRepository.class ) );
  }

  protected boolean canAdministerCheck() {
    return super.canAdminister();
  }

  protected void ensureDataAccessPermissionCheck() throws ConnectionServiceException {
    super.ensureDataAccessPermission();
  }

  protected void accessValidation() throws PentahoAccessControlException {
    super.validateAccess();
  }

  protected IPentahoSession getSession() {
    return PentahoSessionHolder.getSession();
  }

  private void fileNameValidation( final String fileName ) throws PlatformImportException {
    if ( fileName == null ) {
      throw new PlatformImportException(
        Messages.getString( "AnalysisService.ERROR_001_ANALYSIS_DATASOURCE_ERROR" ),
        PlatformImportException.PUBLISH_GENERAL_ERROR
      );
    }
    if ( fileName.endsWith( METADATA_EXT ) ) {
      throw new PlatformImportException(
        Messages.getString( "AnalysisService.ERROR_002_ANALYSIS_DATASOURCE_ERROR" ),
        PlatformImportException.PUBLISH_GENERAL_ERROR
      );
    }
  }

  private boolean shouldListCatalog( MondrianCatalog catalog ) {
    String toIgnoreProperty = catalog.getConnectProperties().get( "DataAccessNotListedCatalog" );
    return toIgnoreProperty == null || !toIgnoreProperty.equalsIgnoreCase( "true" );
  }
}
