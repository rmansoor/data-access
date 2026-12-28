/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

import org.pentaho.platform.dataaccess.datasource.wizard.service.agile.AgileHelper;
import org.pentaho.studio.pdi.TransformationFiles;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** The adapter for each kind of source. */
public final class SourceAdapters {

  /** The most data rows an uploaded file may have to be loaded. */
  public static final long MAX_STAGED_ROWS = 10_000_000L;

  private final Map<SourceType, SourceAdapter> byType = new EnumMap<>( SourceType.class );
  private final CsvStager stager;
  private final DatasetFiles files;
  private StagingConfig staging;
  private final org.pentaho.platform.dataaccess.dataset.service.StagingJobs jobs =
    new org.pentaho.platform.dataaccess.dataset.service.StagingJobs();
  private final java.util.concurrent.atomic.AtomicReference<org.pentaho.platform.dataaccess.dataset.service.StagingMove.Report> move =
    new java.util.concurrent.atomic.AtomicReference<>();
  private final java.util.concurrent.atomic.AtomicReference<org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.Report>
    apiMove = new java.util.concurrent.atomic.AtomicReference<>();

  public SourceAdapters( List<SourceAdapter> adapters ) {
    this( adapters, null );
  }

  public SourceAdapters( List<SourceAdapter> adapters, CsvStager stager ) {
    this( adapters, stager, null );
  }

  public SourceAdapters( List<SourceAdapter> adapters, CsvStager stager, DatasetFiles files ) {
    this.files = files;
    this.stager = stager;
    for ( SourceAdapter a : adapters ) {
      byType.put( a.type(), a );
    }
  }

  /** Database tables, SQL and CSV, on the platform's connections and upload folders. */
  public static SourceAdapters platform() {
    ConnectionProvider connections = new PlatformConnectionProvider();
    DatasetFiles files = new DatasetFiles( SourceAdapters::uploadsFolder, SourceAdapters::oldUploadsFolder, maxUploadBytes() );
    UploadedFileLocator legacy = new UploadedFileLocator();
    // Files uploaded to a dataset first; then the wizard's upload folders, for files uploaded the old way.
    FileLocator locator = name -> files.locate( name ).or( () -> legacy.locate( name ) );
    CsvSourceAdapter csv = new CsvSourceAdapter( locator, SourceLimits.standard() );
    // What an administrator saved, else the connection and schema the data source wizard staged into.
    StagingConfig staging = new StagingConfig( new org.pentaho.platform.dataaccess.dataset.service.RepositoryStagingSettingsStore(),
      AgileHelper::getJndiName, AgileHelper::getSchemaName );
    CsvStager stager = new CsvStager( csv, connections, staging::connection, staging::schema, MAX_STAGED_ROWS,
      System::currentTimeMillis );
    // the platform's own databases are never an author-chosen source; the stager alone uses the staging connection
    InternalDatabases internal = new InternalDatabases( PlatformConnectionProvider::openServerConnection, connections, staging::connection,
      System::currentTimeMillis );
    ConnectionProvider authored = new GuardedConnections( connections, internal );
    SourceAdapters adapters = new SourceAdapters( List.of( new TablesSourceAdapter( authored, SourceLimits.standard() ),
      new SqlSourceAdapter( authored, SourceLimits.standard() ), csv ), stager, files );
    adapters.internal = internal;
    adapters.staging = staging;
    adapters.connections = connections;
    adapters.publisher = new org.pentaho.platform.dataaccess.dataset.model.PlatformModelPublisher( connections );
    adapters.history = new org.pentaho.platform.dataaccess.dataset.service.RefreshHistory.InRepository();
    adapters.versions = new org.pentaho.platform.dataaccess.dataset.service.DatasetVersions.InRepository();
    adapters.assistant = new org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.InRepository();
    // CWBA-969: the AI provider of all assistants; the first time, imported from Datasets, Pipelines or Dashboards
    org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Store own = adapters.assistant;
    adapters.ai = new org.pentaho.platform.dataaccess.dataset.ai.AiProviders( org.pentaho.platform.dataaccess.dataset.ai.AiProviders.repository(),
      List.of( org.pentaho.platform.dataaccess.dataset.ai.LegacySettings.datasets( own::get ),
        org.pentaho.platform.dataaccess.dataset.ai.LegacySettings.pipelines( () -> org.pentaho.platform.engine.core.system.PentahoSystem.get(
          org.pentaho.platform.api.repository2.unified.IUnifiedRepository.class ),
          () -> org.pentaho.studio.common.secrets.Secrets.forPlugin( "studio-pipelines" ) ),
        org.pentaho.platform.dataaccess.dataset.ai.LegacySettings.dashboards(
          org.pentaho.platform.dataaccess.dataset.ai.LegacySettings::dashboardsFile ) ) );
    adapters.lineage = new org.pentaho.platform.dataaccess.dataset.lineage.Lineage(
      new org.pentaho.platform.dataaccess.dataset.lineage.LineageFiles.InRepository(),
      new org.pentaho.platform.dataaccess.dataset.lineage.LineageIndex.InRepository() );
    adapters.lineage.scanNightly( java.time.LocalTime.of( 2, 0 ) );
    adapters.remote = new RemoteFiles.Vfs();
    adapters.apiConnections = new ApiConnections.InRepository();
    adapters.transformations = new TransformationRunner.Kettle();
    adapters.runLogs = new org.pentaho.platform.dataaccess.dataset.service.RunLogs.InRepository();
    adapters.repositoryFiles = SourceAdapters::readRepositoryFile;
    adapters.transformationSettings = new TransformationSettings.InRepository();
    adapters.transformationFiles = new TransformationFiles.InRepository();
    adapters.fileAccess = new FileConnectionAccess.InRepository();
    adapters.vfsStore = new org.pentaho.platform.dataaccess.vfs.VfsConnectionStore.InRepository();
    adapters.nativeStore = new org.pentaho.platform.dataaccess.connector.NativeConnectionStore.InRepository();
    adapters.nativeConnectors = org.pentaho.platform.dataaccess.connector.NativeConnectors.platform();
    adapters.analysisInstalled = SourceAdapters::platformAnalysisInstalled;
    adapters.mayManageConnections = SourceAdapters::platformMayManageConnections;
    adapters.cloudSecrets = new org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets( SourceAdapters::secretKeyFile,
      SourceAdapters::oldSecretKeyFile );
    adapters.rolesOf = SourceAdapters::platformRolesOf;
    adapters.schedules = new org.pentaho.platform.dataaccess.dataset.service.DatasetSchedules.InScheduler();
    adapters.wizard = new org.pentaho.platform.dataaccess.dataset.migration.PlatformWizardSources();
    return adapters;
  }

  /**
   * Where the key for cloud connections' secrets is kept (CWBA-367): {@code pentaho.datasets.secretKeyFile} if set, else
   * {@code system/helix-data/secrets.key} in the solution folder, which is on the server's disk, not in the repository,
   * and outside the plugin's own folder, which an upgrade may replace (CWBA-755).
   */
  static java.nio.file.Path secretKeyFile() {
    String set = System.getProperty( org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets.KEY_FILE_PROPERTY );
    if ( set != null && !set.isBlank() ) {
      return java.nio.file.Paths.get( set.trim() );
    }
    return java.nio.file.Paths.get( org.pentaho.platform.engine.core.system.PentahoSystem.getApplicationContext()
      .getSolutionPath( "system/helix-data/secrets.key" ) );
  }

  /**
   * {@code system/data-access/secrets.key}: where the key was kept before CWBA-755; read and copied, never written. None
   * when {@code pentaho.datasets.secretKeyFile} is set: that file alone is the key.
   */
  static java.nio.file.Path oldSecretKeyFile() {
    String set = System.getProperty( org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets.KEY_FILE_PROPERTY );
    if ( set != null && !set.isBlank() ) {
      return null;
    }
    return java.nio.file.Paths.get( org.pentaho.platform.engine.core.system.PentahoSystem.getApplicationContext()
      .getSolutionPath( "system/data-access/secrets.key" ) );
  }

  /** A user's roles, from the platform's user and role list (for a dataset's owner, who isn't the caller). */
  private static java.util.List<String> platformRolesOf( String user ) {
    org.pentaho.platform.api.engine.IUserRoleListService roles =
      org.pentaho.platform.engine.core.system.PentahoSystem.get( org.pentaho.platform.api.engine.IUserRoleListService.class );
    if ( roles == null ) {
      return java.util.List.of();
    }
    java.util.List<String> got = roles.getRolesForUser( null, user );
    return got == null ? java.util.List.of() : got;
  }

  /**
   * {@code system/helix-data/uploads} in the solution folder: not served to browsers, and outside the plugin's own folder,
   * which an upgrade may replace (CWBA-754).
   */
  static java.nio.file.Path uploadsFolder() {
    return java.nio.file.Paths.get( org.pentaho.platform.engine.core.system.PentahoSystem.getApplicationContext()
      .getSolutionPath( "system/helix-data/uploads" ) );
  }

  /** {@code system/data-access/uploads}: where uploads were kept before CWBA-754; read, copied once, never written. */
  static java.nio.file.Path oldUploadsFolder() {
    return java.nio.file.Paths.get( org.pentaho.platform.engine.core.system.PentahoSystem.getApplicationContext()
      .getSolutionPath( "system/data-access/uploads" ) );
  }

  /** {@code data-access-dataset-upload-max-mb} in data-access/settings.xml; 500 MB by default. */
  static long maxUploadBytes() {
    String mb = org.pentaho.platform.engine.core.system.PentahoSystem.getSystemSetting( "data-access/settings.xml",
      "data-access-dataset-upload-max-mb", "500" );
    try {
      return Math.max( 1, Long.parseLong( mb.trim() ) ) * 1024 * 1024;
    } catch ( NumberFormatException e ) {
      return 500L * 1024 * 1024;
    }
  }

  public static SourceAdapters standard( ConnectionProvider connections, FileLocator files, SourceLimits limits ) {
    return new SourceAdapters( List.of( new TablesSourceAdapter( connections, limits ), new SqlSourceAdapter( connections, limits ),
      new CsvSourceAdapter( files, limits ) ) );
  }

  /** None: sampling answers "not implemented". */
  public static SourceAdapters none() {
    return new SourceAdapters( List.of() );
  }

  /** Loads uploaded files into staging tables. */
  public CsvStager stager() {
    if ( stager == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server can't load files into staging tables" );
    }
    return stager;
  }

  /** The adapter for database tables, which also lists a connection's tables. */
  public TablesSourceAdapter tables() {
    SourceAdapter a = byType.get( SourceType.TABLES );
    if ( !( a instanceof TablesSourceAdapter ) ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server can't list database tables" );
    }
    return (TablesSourceAdapter) a;
  }

  /** Where files uploaded to datasets are kept. */
  public DatasetFiles files() {
    if ( files == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server can't store uploaded files" );
    }
    return files;
  }

  /** Whether files can be staged, for cleaning up after datasets that were. */
  public boolean canStage() {
    return stager != null;
  }

  private ConnectionProvider connections;
  private InternalDatabases internal;

  /** The platform's own databases, or null (tests without them). */
  public InternalDatabases internal() {
    return internal;
  }

  /** Sets the platform's own databases; for tests. */
  public SourceAdapters withInternal( InternalDatabases internal ) {
    this.internal = internal;
    return this;
  }

  /**
   * Refuses a dataset whose source would read one of the platform's own databases (table, SQL and live sources; a
   * file dataset's own staged table is checked by the dataset service against the stored dataset).
   */
  public void requireDatasetConnection( org.pentaho.platform.dataaccess.dataset.DatasetDefinition d, String connection ) {
    if ( internal == null || connection == null || d == null || d.getSource() == null ) {
      return;
    }
    String why = internal.reason( connection );
    if ( why != null ) {
      LOG_INTERNAL.error( "Dataset " + d.getId() + " (" + d.getName() + ") reads connection \"" + connection
        + "\", one of the server's own databases: refused. Change its source; nothing was deleted." );
      throw InternalDatabases.refused( connection );
    }
  }

  private static final org.apache.commons.logging.Log LOG_INTERNAL = org.apache.commons.logging.LogFactory.getLog( InternalDatabases.class );

  /** The connections datasets read, for queries on a generated model (previews); null when not set. */
  public ConnectionProvider connections() {
    return connections;
  }

  /** Sets the connections previews query; for tests. */
  public SourceAdapters withConnections( ConnectionProvider connections ) {
    this.connections = connections;
    return this;
  }

  /** Sets where files are loaded and the connections to check a new choice against; for tests. */
  public SourceAdapters withStaging( StagingConfig staging, ConnectionProvider connections ) {
    this.staging = staging;
    this.connections = connections;
    return this;
  }

  private org.pentaho.platform.dataaccess.dataset.model.ModelPublisher publisher;
  private org.pentaho.platform.dataaccess.dataset.service.RefreshHistory history =
    new org.pentaho.platform.dataaccess.dataset.service.RefreshHistory.InMemory();

  private org.pentaho.platform.dataaccess.dataset.lineage.Lineage lineage = new org.pentaho.platform.dataaccess.dataset.lineage.Lineage(
    new org.pentaho.platform.dataaccess.dataset.lineage.LineageFiles() {
      @Override
      public java.util.List<File> list() {
        return java.util.List.of();
      }

      @Override
      public byte[] read( String path ) {
        return new byte[ 0 ];
      }

      @Override
      public boolean visible( String path ) {
        return true;
      }
    }, new org.pentaho.platform.dataaccess.dataset.lineage.LineageIndex.InMemory() );

  private RemoteFiles remote = new RemoteFiles() {
    @Override
    public java.util.List<Connection> connections() {
      return java.util.List.of();
    }

    @Override
    public java.util.List<Found> list( String connection, String folder, String pattern ) throws java.io.IOException {
      throw new java.io.IOException( "No file connections on this server" );
    }

    @Override
    public java.io.InputStream open( String connection, String folder, String name ) throws java.io.IOException {
      throw new java.io.IOException( "No file connections on this server" );
    }
  };
  private ApiConnections.Store apiConnections = new ApiConnections.InMemory();
  private FileConnectionAccess.Store fileAccess = new FileConnectionAccess.InMemory();

  /** CWBA-392: the VFS connections (the former cloud connections), their secrets encrypted. */
  private org.pentaho.platform.dataaccess.vfs.VfsConnectionStore vfsStore = new org.pentaho.platform.dataaccess.vfs.VfsConnectionStore.InMemory();
  private org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets cloudSecrets =
    new org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets( () -> {
      throw new IllegalStateException( "This server can't keep secrets: no key is configured" );
    } );
  /** CWBA-573: the platform's VFS connections service, from the helix-cloud-storage plugin; null when there is none. */
  private java.util.function.Supplier<org.pentaho.platform.api.vfs.IVfsConnectionService> vfsService = SourceAdapters::platformVfsService;
  private java.util.function.Function<String, java.util.List<String>> rolesOf = user -> java.util.List.of();

  /**
   * CWBA-1036: whether the Analysis engine (the {@code analytics-studio} plugin) is installed. Without it publishing
   * makes no analysis model (Mondrian catalog); the metadata model is core and is still published. Installed unless set.
   */
  private java.util.function.BooleanSupplier analysisInstalled = () -> true;

  public boolean analysisInstalled() {
    return analysisInstalled.getAsBoolean();
  }

  public SourceAdapters analysisInstalled( java.util.function.BooleanSupplier installed ) {
    this.analysisInstalled = installed;
    return this;
  }

  /** As the platform's engine table has it (Engines.ANALYSIS): the analytics-studio plugin is registered; installed if that can't be read. */
  static boolean platformAnalysisInstalled() {
    try {
      org.pentaho.platform.api.engine.IPluginManager plugins =
        org.pentaho.platform.engine.core.system.PentahoSystem.get( org.pentaho.platform.api.engine.IPluginManager.class );
      return plugins == null || plugins.getRegisteredPlugins().contains( "analytics-studio" );
    } catch ( RuntimeException e ) {
      return true;
    }
  }

  /**
   * The VFS connections administrators made (CWBA-367, renamed by CWBA-392), their secrets encrypted: read here to find
   * a dataset's connection whoever may use it; the helix-cloud-storage plugin changes them (CWBA-573).
   */
  public org.pentaho.platform.dataaccess.vfs.VfsConnectionStore vfsConnections() {
    return vfsStore;
  }

  /** What encrypts their secrets; without a key unless set, so no secret can be saved or read. */
  public org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets cloudSecrets() {
    return cloudSecrets;
  }

  /**
   * The platform's VFS connections service (CWBA-573: the helix-cloud-storage plugin publishes it), as PentahoSystem has
   * it now: null when that plugin isn't installed or not started, so callers answer "no such connection" then.
   */
  public org.pentaho.platform.api.vfs.IVfsConnectionService vfsService() {
    return vfsService.get();
  }

  static org.pentaho.platform.api.vfs.IVfsConnectionService platformVfsService() {
    try {
      return org.pentaho.platform.engine.core.system.PentahoSystem.get( org.pentaho.platform.api.vfs.IVfsConnectionService.class );
    } catch ( RuntimeException | LinkageError e ) {
      return null; // no platform (tests, tools)
    }
  }

  /** A user's roles, for checking a dataset owner's access; none known unless set. */
  public java.util.function.Function<String, java.util.List<String>> rolesOf() {
    return rolesOf;
  }

  /** The VFS connections, their encryption and the platform's roles (tests set their own). */
  public SourceAdapters withVfs( org.pentaho.platform.dataaccess.vfs.VfsConnectionStore store,
                                 org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets secrets,
                                 java.util.function.Function<String, java.util.List<String>> rolesOf ) {
    this.vfsStore = store;
    this.cloudSecrets = secrets;
    this.rolesOf = rolesOf;
    return this;
  }

  /** The VFS connections service datasets read through (tests give their own; it may answer null: none). */
  public SourceAdapters withVfsService( java.util.function.Supplier<org.pentaho.platform.api.vfs.IVfsConnectionService> service ) {
    this.vfsService = service;
    return this;
  }

  private java.util.function.Consumer<String> vfsAudit = org.pentaho.platform.dataaccess.vfs.VfsAudit.AUDIT_LINES;

  /** Where the audit lines of the uses data-access refuses go, for tests. */
  public SourceAdapters withVfsAudit( java.util.function.Consumer<String> audit ) {
    this.vfsAudit = audit;
    return this;
  }

  /** Writes the audit line of a use of a VFS connection that data-access refused ({@link org.pentaho.platform.dataaccess.vfs.VfsAudit}). */
  public void vfsRefused( String user, String id, String name, String op, String path,
                          org.pentaho.platform.api.vfs.VfsConnectionException.Kind kind ) {
    org.pentaho.platform.dataaccess.vfs.VfsAudit.refused( vfsStore, vfsAudit, user, id, name, op, path, kind );
  }

  // ---- CWBA-717: native connector connections ----

  private org.pentaho.platform.dataaccess.connector.NativeConnectionStore nativeStore =
    new org.pentaho.platform.dataaccess.connector.NativeConnectionStore.InMemory();
  private org.pentaho.platform.dataaccess.connector.NativeConnectors nativeConnectors =
    new org.pentaho.platform.dataaccess.connector.NativeConnectors() {
      @Override
      public java.util.Optional<Found> find( String connectorId ) {
        return java.util.Optional.empty();
      }

      @Override
      public java.util.List<org.pentaho.helix.plugins.connector.ConnectorDescriptor> all() {
        return java.util.List.of();
      }
    };
  private java.util.function.BooleanSupplier mayManageConnections = () -> false;
  private java.util.function.Consumer<String> nativeAudit =
    org.apache.commons.logging.LogFactory.getLog( "org.pentaho.platform.connectors.audit" )::info;

  /** The most rows a dataset stages: the stager's cap, which a connector load keeps to as well (CWBA-627). */
  public long maxStagedRows() {
    return stager == null ? MAX_STAGED_ROWS : stager.maxRows();
  }

  /** Native connector connections, their secrets sealed (none unless set; the server's file on a server). */
  public org.pentaho.platform.dataaccess.connector.NativeConnectionStore nativeConnectionStore() {
    return nativeStore;
  }

  /** The native connectors installed on the server (none unless set). */
  public org.pentaho.platform.dataaccess.connector.NativeConnectors nativeConnectors() {
    return nativeConnectors;
  }

  /** Whether the caller may manage connections: Manage Data Sources and Create Content (decided 2026-12-15). */
  public java.util.function.BooleanSupplier mayManageConnections() {
    return mayManageConnections;
  }

  public java.util.function.Consumer<String> nativeAudit() {
    return nativeAudit;
  }

  /** For tests: the native connections, connectors, permission and audit lines. */
  public SourceAdapters withNative( org.pentaho.platform.dataaccess.connector.NativeConnectionStore store,
                                    org.pentaho.platform.dataaccess.connector.NativeConnectors connectors,
                                    java.util.function.BooleanSupplier mayManage,
                                    java.util.function.Consumer<String> audit ) {
    this.nativeStore = store;
    this.nativeConnectors = connectors;
    this.mayManageConnections = mayManage;
    this.nativeAudit = audit;
    return this;
  }

  /**
   * Who may manage native connector connections: Manage Data Sources and Create Content, the rule for data sources and
   * datasets (the user's, 2026-12-15). The console shows the form to the same users (bootstrap hasDataAccess and canCreate).
   */
  static boolean platformMayManageConnections() {
    return new org.pentaho.platform.dataaccess.dataset.service.PlatformDatasetPermissions().canManage();
  }

  /** Which VFS connections datasets may use, and under which folders (chosen by administrators). */
  public FileConnectionAccess.Store fileAccess() {
    return fileAccess;
  }

  public SourceAdapters withFileAccess( FileConnectionAccess.Store fileAccess ) {
    this.fileAccess = fileAccess;
    return this;
  }

  private TransformationRunner transformations = new TransformationRunner.Kettle();
  private org.pentaho.platform.dataaccess.dataset.service.RunLogs runLogs = new org.pentaho.platform.dataaccess.dataset.service.RunLogs.InMemory();
  /** A repository file's bytes as the caller may read it; refused (IOException) otherwise. */
  private RepositoryReader repositoryFiles = path -> {
    throw new java.io.IOException( "No repository" );
  };

  /** Reads a repository file, as the caller. */
  @FunctionalInterface
  public interface RepositoryReader {
    byte[] read( String path ) throws java.io.IOException;
  }

  /** Runs PDI transformations (CWBA-78). */
  public TransformationRunner transformations() {
    return transformations;
  }

  public org.pentaho.platform.dataaccess.dataset.service.RunLogs runLogs() {
    return runLogs;
  }

  public RepositoryReader repositoryFiles() {
    return repositoryFiles;
  }

  public SourceAdapters withTransformations( TransformationRunner transformations, RepositoryReader files ) {
    this.transformations = transformations;
    this.repositoryFiles = files;
    return this;
  }

  private TransformationSettings.Store transformationSettings = new TransformationSettings.InMemory();
  /** Without a repository nothing is trusted: a run is refused. */
  private TransformationFiles transformationFiles = new TransformationFiles() {
    @Override
    public String stamp( String path ) {
      return null;
    }

    @Override
    public String writableByOthers( String path ) {
      return "no repository to check " + path + " in";
    }
  };

  /** Where datasets' transformations may come from, and whether code steps are allowed (administrators). */
  public TransformationSettings.Store transformationSettings() {
    return transformationSettings;
  }

  /** Transformation files' versions and who may write them, as the system sees them. */
  public TransformationFiles transformationFiles() {
    return transformationFiles;
  }

  public SourceAdapters withTransformationPolicy( TransformationSettings.Store settings, TransformationFiles files ) {
    this.transformationSettings = settings;
    this.transformationFiles = files;
    return this;
  }

  private static byte[] readRepositoryFile( String path ) throws java.io.IOException {
    org.pentaho.platform.api.repository2.unified.IUnifiedRepository repo =
      org.pentaho.platform.engine.core.system.PentahoSystem.get( org.pentaho.platform.api.repository2.unified.IUnifiedRepository.class );
    org.pentaho.platform.api.repository2.unified.RepositoryFile f = repo.getFile( path );
    if ( f == null || f.isFolder() ) {
      throw new java.io.IOException( "No transformation you can open is at " + path );
    }
    // A transformation is kept as repository nodes, not bytes: PDI's converter for its extension gives its XML back.
    String name = f.getName();
    String ext = name.contains( "." ) ? name.substring( name.lastIndexOf( '.' ) + 1 ).toLowerCase( java.util.Locale.ROOT ) : "";
    org.pentaho.platform.api.repository2.unified.IRepositoryContentConverterHandler handler =
      org.pentaho.platform.engine.core.system.PentahoSystem.get( org.pentaho.platform.api.repository2.unified.IRepositoryContentConverterHandler.class );
    org.pentaho.platform.api.repository2.unified.Converter converter = handler == null ? null : handler.getConverter( ext );
    if ( converter != null ) {
      try ( java.io.InputStream in = converter.convert( f.getId() ) ) {
        if ( in != null ) {
          return in.readAllBytes();
        }
      } catch ( RuntimeException e ) {
        throw new java.io.IOException( "The transformation at " + path + " couldn't be read: " + e.getMessage(), e );
      }
    }
    try ( java.io.InputStream in = repo.getDataForRead( f.getId(),
      org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData.class ).getInputStream() ) {
      return in.readAllBytes();
    }
  }

  /** Cloud storage through PDI's VFS connections (CWBA-77); none unless set (the platform's are PDI's). */
  public RemoteFiles remote() {
    return remote;
  }

  public SourceAdapters withRemote( RemoteFiles remote ) {
    this.remote = remote;
    return this;
  }

  /** The administrators' named API connections, for REST sources (CWBA-77). */
  public ApiConnections.Store apiConnections() {
    return apiConnections;
  }

  public SourceAdapters withApiConnections( ApiConnections.Store apiConnections ) {
    this.apiConnections = apiConnections;
    return this;
  }

  /** Which reports use what datasets publish (CWBA-80); none known unless set (the platform scans its repository). */
  public org.pentaho.platform.dataaccess.dataset.lineage.Lineage lineage() {
    return lineage;
  }

  public SourceAdapters withLineage( org.pentaho.platform.dataaccess.dataset.lineage.Lineage lineage ) {
    this.lineage = lineage;
    return this;
  }

  private org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Store assistant =
    new org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.InMemory();
  private java.util.function.Function<org.pentaho.studio.common.ai.AiSettings,
    org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel> models;
  private org.pentaho.platform.dataaccess.dataset.ai.AiProviders ai = org.pentaho.platform.dataaccess.dataset.ai.AiProviders.inMemory();

  /**
   * The modeling assistant's own settings (CWBA-79): since CWBA-968 only whether it is on; in memory unless set (the
   * platform keeps them in the repository). The provider, model and key are the shared ones, {@link #ai()}.
   */
  public org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Store assistant() {
    return assistant;
  }

  public SourceAdapters withAssistant( org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Store assistant ) {
    this.assistant = assistant;
    return this;
  }

  /** The AI provider shared by all assistants (CWBA-969); in memory unless set. */
  public org.pentaho.platform.dataaccess.dataset.ai.AiProviders ai() {
    return ai;
  }

  public SourceAdapters withAi( org.pentaho.platform.dataaccess.dataset.ai.AiProviders ai ) {
    this.ai = ai;
    return this;
  }

  /** The language model for the shared AI provider, or null while it isn't set up. */
  public org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel model( org.pentaho.studio.common.ai.AiSettings settings ) {
    if ( models != null ) {
      return models.apply( settings );
    }
    return settings == null || !settings.ready() ? null : new org.pentaho.platform.dataaccess.dataset.assistant.SharedModel( ai.open( settings ) );
  }

  /** Sets how a model is made from the shared setting; for tests. */
  public SourceAdapters withModels( java.util.function.Function<org.pentaho.studio.common.ai.AiSettings,
    org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel> models ) {
    this.models = models;
    return this;
  }

  private static boolean blank( String v ) {
    return v == null || v.isBlank();
  }

  private org.pentaho.platform.dataaccess.dataset.service.DatasetVersions versions =
    new org.pentaho.platform.dataaccess.dataset.service.DatasetVersions.InMemory();

  /** Each dataset's published versions (CWBA-76); in memory unless set (the platform keeps them in the repository). */
  public org.pentaho.platform.dataaccess.dataset.service.DatasetVersions versions() {
    return versions;
  }

  public SourceAdapters withVersions( org.pentaho.platform.dataaccess.dataset.service.DatasetVersions versions ) {
    this.versions = versions;
    return this;
  }

  /** Where each dataset's loads are recorded; in memory unless set (the platform keeps them in the repository). */
  public org.pentaho.platform.dataaccess.dataset.service.RefreshHistory history() {
    return history;
  }

  private org.pentaho.platform.dataaccess.dataset.service.DatasetSchedules schedules =
    new org.pentaho.platform.dataaccess.dataset.service.DatasetSchedules.InMemory();

  /** Where scheduled reloads are kept; in memory unless set (the platform uses its scheduler). */
  public org.pentaho.platform.dataaccess.dataset.service.DatasetSchedules schedules() {
    return schedules;
  }

  /** Sets where scheduled reloads are kept; for tests. */
  public SourceAdapters withSchedules( org.pentaho.platform.dataaccess.dataset.service.DatasetSchedules schedules ) {
    this.schedules = schedules;
    return this;
  }

  /** Sets where loads are recorded; for tests. */
  public SourceAdapters withHistory( org.pentaho.platform.dataaccess.dataset.service.RefreshHistory history ) {
    this.history = history;
    return this;
  }

  private org.pentaho.platform.dataaccess.dataset.migration.WizardSources wizard;

  /** Sets where Data Source Wizard sources are read from (CWBA-64); for tests. */
  public SourceAdapters withWizardSources( org.pentaho.platform.dataaccess.dataset.migration.WizardSources wizard ) {
    this.wizard = wizard;
    return this;
  }

  /** The server's Data Source Wizard sources, for upgrading them to datasets (CWBA-64). */
  public org.pentaho.platform.dataaccess.dataset.migration.WizardSources wizardSources() {
    if ( wizard == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server can't read Data Source Wizard sources" );
    }
    return wizard;
  }

  /** Sets where published datasets go; for tests. */
  public SourceAdapters withPublisher( org.pentaho.platform.dataaccess.dataset.model.ModelPublisher publisher ) {
    this.publisher = publisher;
    return this;
  }

  /** Where published datasets go: the metadata repository and Mondrian catalogs. */
  public org.pentaho.platform.dataaccess.dataset.model.ModelPublisher publisher() {
    if ( publisher == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server can't publish datasets" );
    }
    return publisher;
  }

  /** Whether datasets can be published, for removing what a deleted dataset published. */
  public boolean canPublish() {
    return publisher != null;
  }

  /** Loads running in the background; shared by every request this instance serves. */
  public org.pentaho.platform.dataaccess.dataset.service.StagingJobs jobs() {
    return jobs;
  }

  /** The check or move of API connections running now, or the last one (CWBA-1055); shared by every request. */
  public java.util.concurrent.atomic.AtomicReference<org.pentaho.platform.dataaccess.dataset.service.ApiConnectionMove.Report>
    apiMove() {
    return apiMove;
  }

  /** The move of uploaded data running now, or the last one (CWBA-413); shared by every request. */
  public java.util.concurrent.atomic.AtomicReference<org.pentaho.platform.dataaccess.dataset.service.StagingMove.Report> move() {
    return move;
  }

  /** Where files are loaded: saved settings, else settings.xml. */
  public StagingConfig staging() {
    if ( staging == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server has no staging settings" );
    }
    return staging;
  }

  /** Whether {@code name} is a connection the server can open. */
  public boolean connectionExists( String name ) {
    if ( connections == null || name == null ) {
      return false;
    }
    try ( java.sql.Connection c = connections.open( name ) ) {
      return c != null;
    } catch ( java.util.NoSuchElementException | java.sql.SQLException e ) {
      return false;
    }
  }

  /** Whether uploaded files are kept here, for cleaning up after deleted datasets. */
  public boolean hasFiles() {
    return files != null;
  }

  public SourceAdapter forSource( Source source ) {
    if ( source == null || source.getType() == null ) {
      throw JdbcSourceSupport.invalid( "source.type", "is required" );
    }
    SourceAdapter adapter = byType.get( source.getType() );
    if ( adapter == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server can't read " + source.getType() + " sources" );
    }
    return adapter;
  }
}
