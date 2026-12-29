/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A dataset: where its data comes from, its columns, its model, how it relates tables, who may see
 * which rows, and how it is kept fresh. It is the single source of truth for a dataset; the
 * Pentaho Metadata (XMI) domain and Mondrian schema that reports read are generated from it.
 * <p>
 * Stored as JSON (see {@link DatasetJson}) at {@link DatasetPaths#definitionPath(String)}, and
 * described for API clients by {@code dataset-definition.schema.json} next to this class.
 * Validated by {@link DatasetValidator}. Every type here is a plain bean so that Jackson binds it
 * without custom code; properties left at their defaults are not written.
 */
@JsonInclude( JsonInclude.Include.NON_DEFAULT )
@JsonPropertyOrder( { "schemaVersion", "id", "name", "description", "owner", "source", "columns", "excludedColumns",
  "model", "relationships", "security", "refresh", "connectorOutput", "certification", "legacy" } )
public class DatasetDefinition {

  private int schemaVersion = DatasetUpgrades.CURRENT_VERSION;
  private String id;
  private String name;
  private String description;
  private String owner;
  private Source source;
  /** Where the dataset's rows are written, on demand and after each load when asked (CWBA-628); none when null. */
  private ConnectorOutput connectorOutput;
  private List<Column> columns = new ArrayList<>();
  /**
   * The source's columns the author chose to leave out, so that an edit can tell them from columns the source
   * added since; null when not recorded (definitions saved before it was), where the two can't be told apart.
   */
  private List<ColumnRef> excludedColumns;
  private Model model;
  private List<Relationship> relationships = new ArrayList<>();
  private Security security;
  private Refresh refresh;
  private Certification certification;
  private LegacyIds legacy;

  /** Always written: readers use it to upgrade older files (see {@link DatasetUpgrades}). */
  @JsonInclude( JsonInclude.Include.ALWAYS )
  public int getSchemaVersion() {
    return schemaVersion;
  }

  public void setSchemaVersion( int schemaVersion ) {
    this.schemaVersion = schemaVersion;
  }

  public String getId() {
    return id;
  }

  public void setId( String id ) {
    this.id = id;
  }

  public String getName() {
    return name;
  }

  public void setName( String name ) {
    this.name = name;
  }

  public String getDescription() {
    return description;
  }

  public void setDescription( String description ) {
    this.description = description;
  }

  public String getOwner() {
    return owner;
  }

  public void setOwner( String owner ) {
    this.owner = owner;
  }

  public ConnectorOutput getConnectorOutput() {
    return connectorOutput;
  }

  public void setConnectorOutput( ConnectorOutput connectorOutput ) {
    this.connectorOutput = connectorOutput;
  }

  public Source getSource() {
    return source;
  }

  public void setSource( Source source ) {
    this.source = source;
  }

  public List<Column> getColumns() {
    return columns;
  }

  public void setColumns( List<Column> columns ) {
    this.columns = columns == null ? new ArrayList<>() : columns;
  }

  /** Written when recorded, even empty: an empty list means every source column was kept. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public List<ColumnRef> getExcludedColumns() {
    return excludedColumns;
  }

  public void setExcludedColumns( List<ColumnRef> excludedColumns ) {
    this.excludedColumns = excludedColumns;
  }

  public Model getModel() {
    return model;
  }

  public void setModel( Model model ) {
    this.model = model;
  }

  public List<Relationship> getRelationships() {
    return relationships;
  }

  public void setRelationships( List<Relationship> relationships ) {
    this.relationships = relationships == null ? new ArrayList<>() : relationships;
  }

  public Security getSecurity() {
    return security;
  }

  public void setSecurity( Security security ) {
    this.security = security;
  }

  public Refresh getRefresh() {
    return refresh;
  }

  public void setRefresh( Refresh refresh ) {
    this.refresh = refresh;
  }

  /** Who certified the dataset as trusted, when, and why; set by the server (certify), cleared when its content changes. */
  public Certification getCertification() {
    return certification;
  }

  public void setCertification( Certification certification ) {
    this.certification = certification;
  }

  public LegacyIds getLegacy() {
    return legacy;
  }

  public void setLegacy( LegacyIds legacy ) {
    this.legacy = legacy;
  }

  // ------------------------------------------------------------------------------------------------
  // Source

  public enum SourceType { TABLES, SQL, FILE }

  public enum FileFormat { CSV, XLSX, PARQUET, JSON }

  /** Where the rows come from: database tables, a SQL query, or a file staged into a table. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "type", "connection", "tables", "sql", "file" } )
  public static class Source {
    private SourceType type;
    /** Name of the JDBC connection (TABLES and SQL); for FILE, the staging connection, if not the default. */
    private String connection;
    /** Fully qualified table names ("schema.table" or "table") for TABLES; an alias in {@link #aliases} names its table. */
    private List<String> tables = new ArrayList<>();
    /**
     * TABLES: a table used more than once, under other names (CWBA-187): alias -> the table ("schema.table" or "table"),
     * such as ORDER_DATE and SHIP_DATE -> DIM_TIME. Each alias is listed in {@code tables}; columns, relationships and
     * the model name the alias.
     */
    @com.fasterxml.jackson.annotation.JsonInclude( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY )
    private Map<String, String> aliases = new java.util.LinkedHashMap<>();
    private String sql;
    private FileSource file;

    public SourceType getType() {
      return type;
    }

    public void setType( SourceType type ) {
      this.type = type;
    }

    public String getConnection() {
      return connection;
    }

    public void setConnection( String connection ) {
      this.connection = connection;
    }

    public List<String> getTables() {
      return tables;
    }

    public void setTables( List<String> tables ) {
      this.tables = tables == null ? new ArrayList<>() : tables;
    }

    public Map<String, String> getAliases() {
      return aliases;
    }

    public void setAliases( Map<String, String> aliases ) {
      this.aliases = aliases == null ? new java.util.LinkedHashMap<>() : aliases;
    }

    /** The table a name in {@code tables} reads: an alias's table, else the name itself. */
    public String tableOf( String name ) {
      String t = name == null ? null : aliases.get( name );
      return t == null ? name : t;
    }

    public String getSql() {
      return sql;
    }

    public void setSql( String sql ) {
      this.sql = sql;
    }

    public FileSource getFile() {
      return file;
    }

    public void setFile( FileSource file ) {
      this.file = file;
    }
  }

  /** A file the dataset was loaded from, and how to read it. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "format", "remote", "path", "originalName", "encoding", "delimiter", "enclosure", "headerRow", "sheet",
    "startRow", "jsonPath", "appended", "stagingTable", "stagedColumns", "movedFrom", "apiMove" } )
  public static class FileSource {
    private FileFormat format;
    /** Where the file comes from when it isn't uploaded: cloud storage or a REST endpoint (CWBA-77). */
    private RemoteSource remote;
    /**
     * JSON: where the rows are, such as {@code data.items[*]} or {@code orders[*].lines[*]} (a row per line, with its
     * order's fields as {@code orders.<field>}); the whole document (an array, or one object) when not set.
     */
    private String jsonPath;
    /** Repository or staging path of the uploaded file. */
    private String path;
    /** The file's name on the uploader's computer, for display; set by the server on upload. */
    private String originalName;
    private String encoding;
    private String delimiter;
    private String enclosure;
    private boolean headerRow;
    /** XLSX: the sheet to read; the first sheet when not set. */
    private String sheet;
    /** XLSX: the row the table starts at (its header, or its first row of data), counting from 1; 1 when not set. */
    private int startRow;
    /** The table the file is staged into ({@code schema.table} when a staging schema is set); set by the server. */
    private String stagingTable;
    /**
     * A table the Data Source Wizard loaded whose file was gone at upgrade, kept by an administrator who saw its name;
     * set by the server only, never read from a request or a package.
     */
    private String keptTable;
    /**
     * Where the staged table was before an administrator moved it to another database (CWBA-413), kept until the move is
     * finished; set by the server only, never read from a request or a package.
     */
    private MovedFrom movedFrom;
    /**
     * CWBA-1055: the API connection this dataset read before an administrator moved it to the REST connector, kept until
     * the move is finished or undone; set by the server only, never read from a request or a package.
     */
    private ApiMove apiMove;
    /** The staging table's column for each of the file's columns, in file order; set by the server. */
    private List<StagedColumn> stagedColumns = new ArrayList<>();
    /** Files appended after this one (each refresh with mode APPEND adds one), loaded after it in order; set by the server. */
    private List<AppendedFile> appended = new ArrayList<>();

    public FileFormat getFormat() {
      return format;
    }

    public RemoteSource getRemote() {
      return remote;
    }

    public void setRemote( RemoteSource remote ) {
      this.remote = remote;
    }

    public String getJsonPath() {
      return jsonPath;
    }

    public void setJsonPath( String jsonPath ) {
      this.jsonPath = jsonPath;
    }

    public void setFormat( FileFormat format ) {
      this.format = format;
    }

    public String getPath() {
      return path;
    }

    public void setPath( String path ) {
      this.path = path;
    }

    public String getOriginalName() {
      return originalName;
    }

    public void setOriginalName( String originalName ) {
      this.originalName = originalName;
    }

    public String getEncoding() {
      return encoding;
    }

    public void setEncoding( String encoding ) {
      this.encoding = encoding;
    }

    public String getDelimiter() {
      return delimiter;
    }

    public void setDelimiter( String delimiter ) {
      this.delimiter = delimiter;
    }

    public String getEnclosure() {
      return enclosure;
    }

    public void setEnclosure( String enclosure ) {
      this.enclosure = enclosure;
    }

    public boolean isHeaderRow() {
      return headerRow;
    }

    public void setHeaderRow( boolean headerRow ) {
      this.headerRow = headerRow;
    }

    public String getSheet() {
      return sheet;
    }

    public void setSheet( String sheet ) {
      this.sheet = sheet;
    }

    public int getStartRow() {
      return startRow;
    }

    public void setStartRow( int startRow ) {
      this.startRow = startRow;
    }

    public String getStagingTable() {
      return stagingTable;
    }

    public void setStagingTable( String stagingTable ) {
      this.stagingTable = stagingTable;
    }

    @JsonInclude( JsonInclude.Include.NON_NULL )
    public MovedFrom getMovedFrom() {
      return movedFrom;
    }

    public void setMovedFrom( MovedFrom movedFrom ) {
      this.movedFrom = movedFrom;
    }

    public ApiMove getApiMove() {
      return apiMove;
    }

    public void setApiMove( ApiMove apiMove ) {
      this.apiMove = apiMove;
    }

    @JsonInclude( JsonInclude.Include.NON_NULL )
    public String getKeptTable() {
      return keptTable;
    }

    public void setKeptTable( String keptTable ) {
      this.keptTable = keptTable;
    }

    public List<StagedColumn> getStagedColumns() {
      return stagedColumns;
    }

    public void setStagedColumns( List<StagedColumn> stagedColumns ) {
      this.stagedColumns = stagedColumns == null ? new ArrayList<>() : stagedColumns;
    }

    public List<AppendedFile> getAppended() {
      return appended;
    }

    public void setAppended( List<AppendedFile> appended ) {
      this.appended = appended == null ? new ArrayList<>() : appended;
    }
  }

  /**
   * Where a file dataset's file comes from when it isn't uploaded (CWBA-77): the newest file matching {@code pattern} in
   * {@code folder} of a PDI VFS connection (S3, Azure, Google Cloud Storage…), or what {@code url} answers on a named
   * API connection. Credentials stay in those connections, never here. Each load fetches it first.
   */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "connection", "connectionKind", "connectionId", "folder", "pattern", "apiConnection", "url", "transformation", "step",
    "parameters", "transformationVersion", "dataServiceConnection", "nativeConnection", "nativeTable", "onlyNew", "lastFile" } )
  public static class RemoteSource {
    /** Kept in {@link #connectionKind}: the connection is one of Helix's VFS connections (CWBA-392). */
    public static final String KIND_VFS = "vfs";
    /** Kept in {@link #connectionKind}: the connection is one of PDI's named VFS connections, allowed for datasets. */
    public static final String KIND_PDI = "pdi";

    /** The connection's name: a Helix VFS connection's, or a PDI VFS connection's (see {@link #connectionKind}). */
    private String connection;
    /**
     * Which kind of connection {@link #connection} names (CWBA-393): {@value #KIND_VFS} or {@value #KIND_PDI}. Set by the
     * server on save. A dataset saved before has none; it is then decided once, by the name, and kept on the next save.
     */
    private String connectionKind;
    /**
     * For a Helix VFS connection, its id when the dataset was saved; set by the server. A connection renamed since is still
     * found by its id, and a different connection that took the name is not used in its place.
     */
    private String connectionId;
    /** Under the connection: a bucket and prefix, such as {@code sales/daily}. */
    private String folder;
    /** File names to consider, such as {@code orders-*.csv}; any when not set. The newest by modification time is read. */
    private String pattern;
    /** A named API connection (its base URL and headers, kept by administrators). */
    private String apiConnection;
    /** Under the API connection's base URL: the path and query to GET, such as {@code /v1/orders?status=open}. */
    private String url;
    /** A PDI transformation in the repository (CWBA-78): its {@code step}'s rows, each load running it. */
    private String transformation;
    /** The transformation's step whose output rows are the dataset's rows. */
    private String step;
    /** Values for the transformation's parameters, by name. */
    private java.util.Map<String, String> parameters = new java.util.LinkedHashMap<>();
    /**
     * For a transformation (CWBA-197): a PDI Data Services connection to query it through, live. Set, nothing is
     * staged or loaded: reports read the step's current rows through a data service on each query.
     */
    private String dataServiceConnection;
    /**
     * The transformation's version when an administrator last saved the dataset; set by the server. A run is refused
     * when the file has changed since, so editing the file can't change what the server runs.
     */
    private String transformationVersion;
    /**
     * A native connector connection (CWBA-627), by name: each load reads {@link #nativeTable} through it, as the
     * dataset's owner, who must have Read on it, and stages the rows. Its settings and secrets stay in the connection.
     */
    private String nativeConnection;
    /** The table, collection or object {@link #nativeConnection} reads, and which of its columns (all when none). */
    private NativeTable nativeTable;
    /** Scheduled reloads load only when a newer file arrived since the last load (reload on arrival). */
    private boolean onlyNew;
    /** The file the last fetch read; set by the server. */
    private RemoteFile lastFile;

    public String getConnection() {
      return connection;
    }

    public void setConnection( String connection ) {
      this.connection = connection;
    }

    public String getConnectionKind() {
      return connectionKind;
    }

    public void setConnectionKind( String connectionKind ) {
      this.connectionKind = connectionKind;
    }

    public String getConnectionId() {
      return connectionId;
    }

    public void setConnectionId( String connectionId ) {
      this.connectionId = connectionId;
    }

    /** Whether this names a Helix VFS connection. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isVfsConnection() {
      return KIND_VFS.equals( connectionKind );
    }

    public String getFolder() {
      return folder;
    }

    public void setFolder( String folder ) {
      this.folder = folder;
    }

    public String getPattern() {
      return pattern;
    }

    public void setPattern( String pattern ) {
      this.pattern = pattern;
    }

    public String getApiConnection() {
      return apiConnection;
    }

    public void setApiConnection( String apiConnection ) {
      this.apiConnection = apiConnection;
    }

    public String getUrl() {
      return url;
    }

    public void setUrl( String url ) {
      this.url = url;
    }

    public String getTransformation() {
      return transformation;
    }

    public void setTransformation( String transformation ) {
      this.transformation = transformation;
    }

    public String getStep() {
      return step;
    }

    public void setStep( String step ) {
      this.step = step;
    }

    public String getTransformationVersion() {
      return transformationVersion;
    }

    public void setTransformationVersion( String transformationVersion ) {
      this.transformationVersion = transformationVersion;
    }

    public java.util.Map<String, String> getParameters() {
      return parameters;
    }

    public void setParameters( java.util.Map<String, String> parameters ) {
      this.parameters = parameters == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>( parameters );
    }

    public boolean isOnlyNew() {
      return onlyNew;
    }

    public String getDataServiceConnection() {
      return dataServiceConnection;
    }

    public void setDataServiceConnection( String dataServiceConnection ) {
      this.dataServiceConnection = dataServiceConnection;
    }

    /** Whether a transformation is queried live through a data service rather than run into staging. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isLive() {
      return transformation != null && dataServiceConnection != null && !dataServiceConnection.isBlank();
    }

    public void setOnlyNew( boolean onlyNew ) {
      this.onlyNew = onlyNew;
    }

    public String getNativeConnection() {
      return nativeConnection;
    }

    public void setNativeConnection( String nativeConnection ) {
      this.nativeConnection = nativeConnection;
    }

    public NativeTable getNativeTable() {
      return nativeTable;
    }

    public void setNativeTable( NativeTable nativeTable ) {
      this.nativeTable = nativeTable;
    }

    /** Whether each load reads through a native connector connection (CWBA-627). */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean readsConnector() {
      return nativeConnection != null && !nativeConnection.isBlank();
    }

    public RemoteFile getLastFile() {
      return lastFile;
    }

    public void setLastFile( RemoteFile lastFile ) {
      this.lastFile = lastFile;
    }
  }

  /**
   * Where a dataset's rows are written (CWBA-628): a table of a native connector connection, which the dataset's owner
   * must have Write on. APPEND adds the rows; REPLACE swaps the table's rows for them, and is offered only by connectors
   * that replace in one transaction (they declare {@code replace} and {@code transactions}), so a reader never sees a
   * half-written table.
   */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "nativeConnection", "nativeTable", "mode", "afterLoad" } )
  public static class ConnectorOutput {
    public enum Mode { APPEND, REPLACE, UPSERT }

    private String nativeConnection;
    private NativeTable nativeTable;
    private Mode mode;
    /** For UPSERT (CWBA-728): the dataset columns a row is matched on; empty for the other modes. */
    private List<String> keys = new ArrayList<>();
    /** Write after each successful load, scheduled ones included. */
    private boolean afterLoad;

    public String getNativeConnection() {
      return nativeConnection;
    }

    public void setNativeConnection( String nativeConnection ) {
      this.nativeConnection = nativeConnection;
    }

    public NativeTable getNativeTable() {
      return nativeTable;
    }

    public void setNativeTable( NativeTable nativeTable ) {
      this.nativeTable = nativeTable;
    }

    public Mode getMode() {
      return mode;
    }

    public void setMode( Mode mode ) {
      this.mode = mode;
    }

    @JsonInclude( JsonInclude.Include.NON_EMPTY )
    public List<String> getKeys() {
      return keys;
    }

    public void setKeys( List<String> keys ) {
      this.keys = keys == null ? new ArrayList<>() : keys;
    }

    public boolean isAfterLoad() {
      return afterLoad;
    }

    public void setAfterLoad( boolean afterLoad ) {
      this.afterLoad = afterLoad;
    }
  }

  /** What a native connector connection reads (CWBA-627): a table under a namespace, such as a schema or a database. */
  @JsonInclude( JsonInclude.Include.NON_EMPTY )
  @JsonPropertyOrder( { "namespace", "name", "columns" } )
  public static class NativeTable {
    private List<String> namespace = new ArrayList<>();
    private String name;
    /** The columns to read, in this order; every column when empty. */
    private List<String> columns = new ArrayList<>();

    public List<String> getNamespace() {
      return namespace;
    }

    public void setNamespace( List<String> namespace ) {
      this.namespace = namespace == null ? new ArrayList<>() : namespace;
    }

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }

    public List<String> getColumns() {
      return columns;
    }

    public void setColumns( List<String> columns ) {
      this.columns = columns == null ? new ArrayList<>() : columns;
    }
  }

  /** A remote file as last fetched: its name, when it last changed, its size. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "name", "modified", "size", "fetchedAt", "rows", "runLog" } )
  public static class RemoteFile {
    private String name;
    private String modified;
    private Long size;
    private String fetchedAt;
    /** A transformation: the rows its step wrote, and its run's log (GET {id}/runlogs/{runLog}). */
    private Long rows;
    private String runLog;

    public Long getRows() {
      return rows;
    }

    public void setRows( Long rows ) {
      this.rows = rows;
    }

    public String getRunLog() {
      return runLog;
    }

    public void setRunLog( String runLog ) {
      this.runLog = runLog;
    }

    public RemoteFile() {
    }

    public RemoteFile( String name, String modified, Long size, String fetchedAt ) {
      this.name = name;
      this.modified = modified;
      this.size = size;
      this.fetchedAt = fetchedAt;
    }

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }

    public String getModified() {
      return modified;
    }

    public void setModified( String modified ) {
      this.modified = modified;
    }

    public Long getSize() {
      return size;
    }

    public void setSize( Long size ) {
      this.size = size;
    }

    public String getFetchedAt() {
      return fetchedAt;
    }

    public void setFetchedAt( String fetchedAt ) {
      this.fetchedAt = fetchedAt;
    }
  }

  /** A file appended to a dataset's file: where it is stored and what it was called. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "path", "originalName" } )
  public static class AppendedFile {
    private String path;
    private String originalName;

    public AppendedFile() {
    }

    public AppendedFile( String path, String originalName ) {
      this.path = path;
      this.originalName = originalName;
    }

    public String getPath() {
      return path;
    }

    public void setPath( String path ) {
      this.path = path;
    }

    public String getOriginalName() {
      return originalName;
    }

    public void setOriginalName( String originalName ) {
      this.originalName = originalName;
    }
  }

  /**
   * Where a dataset read from before it moved from an API connection to a REST connector connection (CWBA-1055): the API
   * connection, the path and the JSON path, and the connection and resource the move made. No secret: those stay in the
   * connections.
   */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static class ApiMove {
    private String apiConnection;
    private String url;
    private String jsonPath;
    private String connection;
    private String resource;
    private String at;
    private String by;
    /** The file the API connection fetched last, its name and when: kept for undo, deleted at finish (CWBA-1065). */
    private String file;
    private String fileName;
    private RemoteFile lastFile;

    public ApiMove() {
    }

    public String getFile() {
      return file;
    }

    public void setFile( String file ) {
      this.file = file;
    }

    public String getFileName() {
      return fileName;
    }

    public void setFileName( String fileName ) {
      this.fileName = fileName;
    }

    public RemoteFile getLastFile() {
      return lastFile;
    }

    public void setLastFile( RemoteFile lastFile ) {
      this.lastFile = lastFile;
    }

    public ApiMove( String apiConnection, String url, String jsonPath, String connection, String resource, String at,
                    String by ) {
      this.apiConnection = apiConnection;
      this.url = url;
      this.jsonPath = jsonPath;
      this.connection = connection;
      this.resource = resource;
      this.at = at;
      this.by = by;
    }

    public String getApiConnection() {
      return apiConnection;
    }

    public void setApiConnection( String apiConnection ) {
      this.apiConnection = apiConnection;
    }

    public String getUrl() {
      return url;
    }

    public void setUrl( String url ) {
      this.url = url;
    }

    public String getJsonPath() {
      return jsonPath;
    }

    public void setJsonPath( String jsonPath ) {
      this.jsonPath = jsonPath;
    }

    public String getConnection() {
      return connection;
    }

    public void setConnection( String connection ) {
      this.connection = connection;
    }

    public String getResource() {
      return resource;
    }

    public void setResource( String resource ) {
      this.resource = resource;
    }

    public String getAt() {
      return at;
    }

    public void setAt( String at ) {
      this.at = at;
    }

    public String getBy() {
      return by;
    }

    public void setBy( String by ) {
      this.by = by;
    }
  }

  /** A staged table a move left behind (CWBA-413): its connection and table, and the table the move made. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static class MovedFrom {
    private String connection;
    private String table;
    /** The table the move made, on the dataset's connection then; a later load replaces it. */
    private String movedTo;
    private String movedToConnection;
    private String at;
    private String by;

    public MovedFrom() {
    }

    public MovedFrom( String connection, String table, String movedToConnection, String movedTo, String at, String by ) {
      this.connection = connection;
      this.table = table;
      this.movedToConnection = movedToConnection;
      this.movedTo = movedTo;
      this.at = at;
      this.by = by;
    }

    public String getConnection() {
      return connection;
    }

    public void setConnection( String connection ) {
      this.connection = connection;
    }

    public String getTable() {
      return table;
    }

    public void setTable( String table ) {
      this.table = table;
    }

    public String getMovedTo() {
      return movedTo;
    }

    public void setMovedTo( String movedTo ) {
      this.movedTo = movedTo;
    }

    public String getMovedToConnection() {
      return movedToConnection;
    }

    public void setMovedToConnection( String movedToConnection ) {
      this.movedToConnection = movedToConnection;
    }

    public String getAt() {
      return at;
    }

    public void setAt( String at ) {
      this.at = at;
    }

    public String getBy() {
      return by;
    }

    public void setBy( String by ) {
      this.by = by;
    }
  }

  /** A column of the file and the staging table column it is loaded into. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "sourceName", "name" } )
  public static class StagedColumn {
    /** The column's name in the file. */
    private String sourceName;
    /** The staging table's column. */
    private String name;

    public StagedColumn() {
    }

    public StagedColumn( String sourceName, String name ) {
      this.sourceName = sourceName;
      this.name = name;
    }

    public String getSourceName() {
      return sourceName;
    }

    public void setSourceName( String sourceName ) {
      this.sourceName = sourceName;
    }

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Columns

  public enum ColumnType { STRING, INTEGER, DECIMAL, BOOLEAN, DATE, TIMESTAMP }

  /** A column as people see it: its business name, type, format and description. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "name", "table", "sourceName", "expression", "type", "label", "description", "synonyms", "format", "hidden" } )
  public static class Column {
    /** Unique within the dataset; what the model refers to. */
    private String name;
    /** For TABLES sources with several tables: the table this column belongs to. */
    private String table;
    /** The column's name in the source, when it differs from {@link #name}. */
    private String sourceName;
    private ColumnType type;
    private String label;
    private String description;
    /** A display format, for example "#,##0.00" or "yyyy-MM-dd". */
    private String format;
    private boolean hidden;
    /** A calculated column (CWBA-74): worked out on each row from columns of one table; it has no source name. */
    private String expression;
    /** Other names people use for the column. */
    private List<String> synonyms = new ArrayList<>();

    public String getExpression() {
      return expression;
    }

    public void setExpression( String expression ) {
      this.expression = expression;
    }

    /** Whether it is worked out from other columns rather than read from the source. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isCalculated() {
      return expression != null && !expression.trim().isEmpty();
    }

    public List<String> getSynonyms() {
      return synonyms;
    }

    public void setSynonyms( List<String> synonyms ) {
      this.synonyms = synonyms == null ? new ArrayList<>() : synonyms;
    }

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }

    public String getTable() {
      return table;
    }

    public void setTable( String table ) {
      this.table = table;
    }

    public String getSourceName() {
      return sourceName;
    }

    public void setSourceName( String sourceName ) {
      this.sourceName = sourceName;
    }

    public ColumnType getType() {
      return type;
    }

    public void setType( ColumnType type ) {
      this.type = type;
    }

    public String getLabel() {
      return label;
    }

    public void setLabel( String label ) {
      this.label = label;
    }

    public String getDescription() {
      return description;
    }

    public void setDescription( String description ) {
      this.description = description;
    }

    public String getFormat() {
      return format;
    }

    public void setFormat( String format ) {
      this.format = format;
    }

    public boolean isHidden() {
      return hidden;
    }

    public void setHidden( boolean hidden ) {
      this.hidden = hidden;
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Model

  public enum Aggregation { SUM, COUNT, COUNT_DISTINCT, AVERAGE, MINIMUM, MAXIMUM }

  /** A certification: who gave it, when (ISO-8601 instant) and their note. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "by", "at", "note" } )
  public static class Certification {
    private String by;
    private String at;
    private String note;

    public Certification() {
    }

    public Certification( String by, String at, String note ) {
      this.by = by;
      this.at = at;
      this.note = note;
    }

    public String getBy() {
      return by;
    }

    public void setBy( String by ) {
      this.by = by;
    }

    public String getAt() {
      return at;
    }

    public void setAt( String at ) {
      this.at = at;
    }

    public String getNote() {
      return note;
    }

    public void setNote( String note ) {
      this.note = note;
    }
  }

  /** A source column by its table (TABLES sources with several tables) and its name in the source. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "table", "sourceName" } )
  public static class ColumnRef {
    private String table;
    private String sourceName;

    public ColumnRef() {
    }

    public ColumnRef( String table, String sourceName ) {
      this.table = table;
      this.sourceName = sourceName;
    }

    public String getTable() {
      return table;
    }

    public void setTable( String table ) {
      this.table = table;
    }

    public String getSourceName() {
      return sourceName;
    }

    public void setSourceName( String sourceName ) {
      this.sourceName = sourceName;
    }
  }

  /** Dimensions people slice by and measures they aggregate. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "dimensions", "measures" } )
  public static class Model {
    private List<Dimension> dimensions = new ArrayList<>();
    private List<Measure> measures = new ArrayList<>();

    public List<Dimension> getDimensions() {
      return dimensions;
    }

    public void setDimensions( List<Dimension> dimensions ) {
      this.dimensions = dimensions == null ? new ArrayList<>() : dimensions;
    }

    public List<Measure> getMeasures() {
      return measures;
    }

    public void setMeasures( List<Measure> measures ) {
      this.measures = measures == null ? new ArrayList<>() : measures;
    }
  }

  /** A dimension with one hierarchy: its levels are column names, top level first. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "name", "levels", "time" } )
  public static class Dimension {
    private String name;
    private List<String> levels = new ArrayList<>();
    /** A time dimension (Year, Quarter, Month…), so analysis tools offer time functions. */
    private boolean time;

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }

    public List<String> getLevels() {
      return levels;
    }

    public void setLevels( List<String> levels ) {
      this.levels = levels == null ? new ArrayList<>() : levels;
    }

    public boolean isTime() {
      return time;
    }

    public void setTime( boolean time ) {
      this.time = time;
    }
  }

  /** An aggregated column. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "name", "column", "aggregation", "expression", "format", "description", "synonyms" } )
  public static class Measure {
    private String name;
    private String column;
    private Aggregation aggregation;
    private String format;
    /** A calculated measure (CWBA-74): an expression over other measures' totals; it has no column. */
    private String expression;
    private String description;
    /** Other names people use for the measure. */
    private List<String> synonyms = new ArrayList<>();

    public String getExpression() {
      return expression;
    }

    public void setExpression( String expression ) {
      this.expression = expression;
    }

    /** Whether it is worked out from other measures rather than totalled from a column. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isCalculated() {
      return expression != null && !expression.trim().isEmpty();
    }

    public String getDescription() {
      return description;
    }

    public void setDescription( String description ) {
      this.description = description;
    }

    public List<String> getSynonyms() {
      return synonyms;
    }

    public void setSynonyms( List<String> synonyms ) {
      this.synonyms = synonyms == null ? new ArrayList<>() : synonyms;
    }

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }

    public String getColumn() {
      return column;
    }

    public void setColumn( String column ) {
      this.column = column;
    }

    public Aggregation getAggregation() {
      return aggregation;
    }

    public void setAggregation( Aggregation aggregation ) {
      this.aggregation = aggregation;
    }

    public String getFormat() {
      return format;
    }

    public void setFormat( String format ) {
      this.format = format;
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Relationships

  public enum JoinType { INNER, LEFT_OUTER }

  public enum Cardinality { MANY_TO_ONE, ONE_TO_ONE, ONE_TO_MANY }

  /** A join between two tables of a TABLES source. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "fromTable", "fromColumn", "toTable", "toColumn", "joinType", "cardinality" } )
  public static class Relationship {
    private String fromTable;
    private String fromColumn;
    private String toTable;
    private String toColumn;
    private JoinType joinType;
    private Cardinality cardinality;

    public String getFromTable() {
      return fromTable;
    }

    public void setFromTable( String fromTable ) {
      this.fromTable = fromTable;
    }

    public String getFromColumn() {
      return fromColumn;
    }

    public void setFromColumn( String fromColumn ) {
      this.fromColumn = fromColumn;
    }

    public String getToTable() {
      return toTable;
    }

    public void setToTable( String toTable ) {
      this.toTable = toTable;
    }

    public String getToColumn() {
      return toColumn;
    }

    public void setToColumn( String toColumn ) {
      this.toColumn = toColumn;
    }

    public JoinType getJoinType() {
      return joinType;
    }

    public void setJoinType( JoinType joinType ) {
      this.joinType = joinType;
    }

    public Cardinality getCardinality() {
      return cardinality;
    }

    public void setCardinality( Cardinality cardinality ) {
      this.cardinality = cardinality;
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Security and refresh

  /** Row-level security: with any rule present, people see only rows a rule grants them. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "rules" } )
  public static class Security {
    private List<RowRule> rules = new ArrayList<>();

    public List<RowRule> getRules() {
      return rules;
    }

    public void setRules( List<RowRule> rules ) {
      this.rules = rules == null ? new ArrayList<>() : rules;
    }
  }

  /**
   * Who sees which rows (CWBA-75). Members of {@code role} (or the user {@code user}) see rows whose {@code column} is one
   * of {@code values}, or equals their user attribute {@code attribute} (a session attribute, such as "region"); with
   * {@code allRows}, every row. A rule naming an attribute may leave out role and user: it applies to everyone.
   */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "role", "user", "column", "values", "attribute", "allRows" } )
  public static class RowRule {
    private String role;
    private String user;
    private String column;
    private List<String> values = new ArrayList<>();
    private String attribute;
    private boolean allRows;

    public String getAttribute() {
      return attribute;
    }

    public void setAttribute( String attribute ) {
      this.attribute = attribute;
    }

    public boolean isAllRows() {
      return allRows;
    }

    public void setAllRows( boolean allRows ) {
      this.allRows = allRows;
    }

    public String getRole() {
      return role;
    }

    public void setRole( String role ) {
      this.role = role;
    }

    public String getUser() {
      return user;
    }

    public void setUser( String user ) {
      this.user = user;
    }

    public String getColumn() {
      return column;
    }

    public void setColumn( String column ) {
      this.column = column;
    }

    public List<String> getValues() {
      return values;
    }

    public void setValues( List<String> values ) {
      this.values = values == null ? new ArrayList<>() : values;
    }
  }

  public enum RefreshMode { MANUAL, SCHEDULED }

  /** How a staged dataset is kept fresh; schedules run through the scheduler plugin. */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "mode", "cron", "timeZone" } )
  public static class Refresh {
    private RefreshMode mode;
    /** Quartz cron expression, for SCHEDULED. */
    private String cron;
    private String timeZone;

    public RefreshMode getMode() {
      return mode;
    }

    public void setMode( RefreshMode mode ) {
      this.mode = mode;
    }

    public String getCron() {
      return cron;
    }

    public void setCron( String cron ) {
      this.cron = cron;
    }

    public String getTimeZone() {
      return timeZone;
    }

    public void setTimeZone( String timeZone ) {
      this.timeZone = timeZone;
    }
  }

  /**
   * Ids of the generated metadata domain, logical model and Mondrian catalog. Kept stable across
   * republishing and across migration from Data Source Wizard sources, so reports keep working.
   * <p>
   * A dataset upgraded from a Data Source Wizard source (CWBA-64) also records what it was
   * ({@code upgradedFrom}: CSV, SQL or MULTI_TABLE), when ({@code upgradedAt}), when it was first published
   * over the source ({@code publishedAt}; until then the ids still belong to the wizard source), the name
   * of its Mondrian cube ({@code cubeName}, which Analyzer reports name; a new dataset's cube is named after
   * its catalog), and the
   * wizard's ids of the reporting model's fields ({@code columnIds}) and categories ({@code categoryIds}),
   * which saved reports name; publishing keeps them.
   */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "domainId", "modelId", "catalogName", "cubeName", "upgradedFrom", "upgradedAt", "publishedAt", "domainDetached",
    "catalogDetached", "categoryIds", "columnIds" } )
  public static class LegacyIds {
    private String domainId;
    private String modelId;
    private String catalogName;
    private String upgradedFrom;
    private String cubeName;
    private String upgradedAt;
    private String publishedAt;
    private Detached domainDetached;
    private Detached catalogDetached;
    private List<LegacyCategoryId> categoryIds = new ArrayList<>();
    private List<LegacyColumnId> columnIds = new ArrayList<>();

    public String getDomainId() {
      return domainId;
    }

    public void setDomainId( String domainId ) {
      this.domainId = domainId;
    }

    public String getModelId() {
      return modelId;
    }

    public void setModelId( String modelId ) {
      this.modelId = modelId;
    }

    public String getCatalogName() {
      return catalogName;
    }

    public void setCatalogName( String catalogName ) {
      this.catalogName = catalogName;
    }

    /** CSV, SQL or MULTI_TABLE: the kind of Data Source Wizard source this dataset was upgraded from. */
    public String getUpgradedFrom() {
      return upgradedFrom;
    }

    public void setUpgradedFrom( String upgradedFrom ) {
      this.upgradedFrom = upgradedFrom;
    }

    /** When it was upgraded (ISO-8601 instant). */
    public String getUpgradedAt() {
      return upgradedAt;
    }

    public void setUpgradedAt( String upgradedAt ) {
      this.upgradedAt = upgradedAt;
    }

    public String getCubeName() {
      return cubeName;
    }

    public void setCubeName( String cubeName ) {
      this.cubeName = cubeName;
    }

    public String getPublishedAt() {
      return publishedAt;
    }

    public void setPublishedAt( String publishedAt ) {
      this.publishedAt = publishedAt;
    }

    /**
     * Set when the metadata domain was made independent of the dataset (CWBA-348): publishing no longer replaces it,
     * and deleting the dataset leaves it.
     */
    public Detached getDomainDetached() {
      return domainDetached;
    }

    public void setDomainDetached( Detached domainDetached ) {
      this.domainDetached = domainDetached;
    }

    /** As {@link #getDomainDetached()}, for the Mondrian catalog. */
    public Detached getCatalogDetached() {
      return catalogDetached;
    }

    public void setCatalogDetached( Detached catalogDetached ) {
      this.catalogDetached = catalogDetached;
    }

    public List<LegacyCategoryId> getCategoryIds() {
      return categoryIds;
    }

    public void setCategoryIds( List<LegacyCategoryId> categoryIds ) {
      this.categoryIds = categoryIds == null ? new ArrayList<>() : categoryIds;
    }

    public List<LegacyColumnId> getColumnIds() {
      return columnIds;
    }

    public void setColumnIds( List<LegacyColumnId> columnIds ) {
      this.columnIds = columnIds == null ? new ArrayList<>() : columnIds;
    }
  }

  /** When a published artifact was made independent of its dataset, and by whom (CWBA-348). */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "at", "by" } )
  public static class Detached {
    private String at;
    private String by;

    public Detached() {
    }

    public Detached( String at, String by ) {
      this.at = at;
      this.by = by;
    }

    /** ISO-8601 instant. */
    public String getAt() {
      return at;
    }

    public void setAt( String at ) {
      this.at = at;
    }

    public String getBy() {
      return by;
    }

    public void setBy( String by ) {
      this.by = by;
    }
  }

  /** The wizard's id of the reporting category of a table ({@code table} null for a single-table source). */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "table", "id" } )
  public static class LegacyCategoryId {
    private String table;
    private String id;

    public LegacyCategoryId() {
    }

    public LegacyCategoryId( String table, String id ) {
      this.table = table;
      this.id = id;
    }

    public String getTable() {
      return table;
    }

    public void setTable( String table ) {
      this.table = table;
    }

    public String getId() {
      return id;
    }

    public void setId( String id ) {
      this.id = id;
    }
  }

  /**
   * The wizard's id of the reporting field reading a source column: by the column's table and source
   * name, which don't change when the dataset's column is renamed.
   */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "table", "sourceName", "id" } )
  public static class LegacyColumnId {
    private String table;
    private String sourceName;
    private String id;

    public LegacyColumnId() {
    }

    public LegacyColumnId( String table, String sourceName, String id ) {
      this.table = table;
      this.sourceName = sourceName;
      this.id = id;
    }

    public String getTable() {
      return table;
    }

    public void setTable( String table ) {
      this.table = table;
    }

    public String getSourceName() {
      return sourceName;
    }

    public void setSourceName( String sourceName ) {
      this.sourceName = sourceName;
    }

    public String getId() {
      return id;
    }

    public void setId( String id ) {
      this.id = id;
    }
  }
}
