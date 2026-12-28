/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.DatasetUpgrades;
import org.pentaho.platform.dataaccess.dataset.DatasetValidator;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.metadata.model.Domain;
import org.pentaho.platform.dataaccess.dataset.migration.RepublishCheck;
import org.pentaho.platform.dataaccess.dataset.migration.WizardSourceConverter;
import org.pentaho.platform.dataaccess.dataset.migration.WizardSources;
import org.pentaho.platform.dataaccess.dataset.model.DatasetModelGenerator;
import org.pentaho.platform.dataaccess.dataset.model.ModelPublisher;
import org.pentaho.platform.dataaccess.dataset.model.PhysicalSource;
import org.pentaho.platform.dataaccess.dataset.model.PublishedIds;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.DatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.Sample;
import org.pentaho.platform.dataaccess.dataset.source.StagedTable;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.dataset.source.TableList;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.DataServices;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;

import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

/**
 * The rules behind the datasets API, independent of HTTP: permissions, ids, ownership and
 * optimistic locking. Drafts may be incomplete (people save as they go); completeness is checked by
 * {@link #validate(String)} and, later, enforced at publish.
 */
public class DatasetService {

  static final int MAX_GENERATED_ID = 60;
  private static final Log LOG = LogFactory.getLog( DatasetService.class );

  private final DatasetStore store;
  private final DatasetPermissions permissions;
  private final Supplier<String> currentUser;
  private final DatasetSharing sharing;
  private final SourceAdapters sources;
  private final DatasetValidator validator = new DatasetValidator();
  private final DatasetJson json = new DatasetJson();
  private final DatasetModelGenerator generator = new DatasetModelGenerator();
  /** CWBA-828: this node's draft tables; tests set their own. */
  DraftTables drafts = DraftTables.shared();
  /** The HTTP session of the preview or suggestions request being served (CWBA-828), for the draft table check. */
  private static final ThreadLocal<String> DRAFT_SESSION = new ThreadLocal<>();

  /** With sharing kept by this service instance only; for tests and single-user tools. */
  public DatasetService( DatasetStore store, DatasetPermissions permissions, Supplier<String> currentUser ) {
    this( store, permissions, currentUser, new InMemoryDatasetSharing( currentUser, List::of ) );
  }

  public DatasetService( DatasetStore store, DatasetPermissions permissions, Supplier<String> currentUser,
                         DatasetSharing sharing ) {
    this( store, permissions, currentUser, sharing, SourceAdapters.none() );
  }

  public DatasetService( DatasetStore store, DatasetPermissions permissions, Supplier<String> currentUser,
                         DatasetSharing sharing, SourceAdapters sources ) {
    this.store = store;
    this.permissions = permissions;
    this.currentUser = currentUser;
    this.sharing = sharing;
    this.sources = sources;
  }

  /**
   * A dataset's tables on its connection: the one place every model read (preview, publish, suggestions, checks) goes
   * through. Table, SQL and live sources may not reach the platform's own databases. A file dataset reads only the
   * table the server recorded for that stored dataset, on its recorded connection: compared with the stored definition,
   * never the incoming one, and of the stager's shape for its id (or kept by an administrator at upgrade).
   */
  private PhysicalSource physical( DatasetDefinition d, String connection, org.pentaho.platform.dataaccess.dataset.model.ModelPublisher publisher ) {
    Source s = d.getSource();
    if ( s != null && s.getType() == SourceType.FILE && !DataServices.isLive( s ) ) {
      requireOwnStagedTable( d, connection );
    } else {
      sources.requireDatasetConnection( d, connection );
    }
    return PhysicalSource.of( d, connection, publisher.dataSource( connection ) );
  }

  /**
   * Why a file dataset can't be read, with the way out: an older wizard upgrade's table can be kept by an administrator
   * (who alone is told its name), else the file is loaded again.
   */
  private String unloadedMessage( DatasetDefinition stored, String table ) {
    boolean wizard = stored != null && stored.getLegacy() != null && stored.getLegacy().getUpgradedFrom() != null && table != null
      && !org.pentaho.platform.dataaccess.dataset.source.CsvStager.isOwnTable( stored.getId(), table );
    if ( !wizard ) {
      return "Load the file first: this dataset has no table the server loaded its file into";
    }
    String keep = permissions.canAdminister() && !platformTable( stored.getId(), table )
      ? " or keep the table the wizard loaded, \"" + table + "\" (POST .../keep-table?table=)" : " or ask an administrator to keep the"
      + " table the wizard loaded";
    return "This dataset was upgraded from the Data Source Wizard, and the server no longer reads the wizard's table unchecked."
      + " Load the file again," + keep + ".";
  }

  /**
   * Administrators: keeps the table the Data Source Wizard loaded for a dataset upgraded before the table check, after
   * seeing its name. Only the table its stored record already names, never one of the platform's or another dataset's.
   */
  public StoredDataset keepWizardTable( String id, String table ) {
    requireAdministrator( "Only administrators may keep a wizard's loaded table" );
    StoredDataset s = load( id );
    DatasetDefinition d = s.getDefinition();
    Source src = d.getSource();
    FileSource f = src == null || src.getType() != SourceType.FILE ? null : src.getFile();
    if ( d.getLegacy() == null || d.getLegacy().getUpgradedFrom() == null || f == null || f.getStagingTable() == null
      || !f.getStagingTable().equals( table ) ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "table", "Name the table this dataset's wizard upgrade loaded", null, null );
    }
    if ( platformTable( id, table ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "table", "\"" + table + "\" is one of the server's own tables or another"
        + " dataset's: it can't be kept", null, null );
    }
    DatasetDefinition k = json.read( json.write( d ) );
    k.getSource().getFile().setKeptTable( table );
    LOG.warn( "Dataset " + id + ": " + currentUser.get() + " kept the wizard's loaded table \"" + table + "\" on \""
      + src.getConnection() + "\"" );
    return store.update( k, s.getVersion() );
  }

  private void requireOwnStagedTable( DatasetDefinition d, String connection ) {
    FileSource draftFile = d.getSource().getFile();
    String draftTable = draftFile == null ? null : draftFile.getStagingTable();
    if ( org.pentaho.platform.dataaccess.dataset.source.CsvStager.isDraftTable( draftTable ) ) {
      // CWBA-828: only the draft table of this dataset, user and session, on the connection it was made on
      DraftTables.Key key = new DraftTables.Key( d.getId(), currentUser.get(), DRAFT_SESSION.get() );
      boolean mine = drafts.holds( key, draftTable )
        && drafts.use( key ).map( e -> e.connection().equals( connection ) ).orElse( false );
      if ( !mine ) {
        LOG.warn( "Dataset " + d.getId() + ": refused to read a draft table that isn't this user's and session's" );
        throw new DatasetApiException( Code.VALIDATION_FAILED, DRAFT_TABLE, NOT_LOADED, null, null );
      }
      return;
    }
    DatasetDefinition stored = d.getId() == null ? null : store.load( d.getId() ).map( StoredDataset::getDefinition ).orElse( null );
    Source was = stored == null ? null : stored.getSource();
    FileSource wasFile = was != null && was.getType() == SourceType.FILE ? was.getFile() : null;
    String table = wasFile == null ? null : wasFile.getStagingTable();
    FileSource in = d.getSource().getFile();
    boolean recorded = table != null && in != null && table.equals( in.getStagingTable() ) && connection != null
      && connection.equals( was.getConnection() );
    boolean own = table != null && ( org.pentaho.platform.dataaccess.dataset.source.CsvStager.isOwnTable( d.getId(), table )
      || table.equals( wasFile.getKeptTable() ) );
    if ( !recorded || !own ) {
      LOG.warn( "Dataset " + d.getId() + ": refused to read table \"" + ( in == null ? null : in.getStagingTable() ) + "\" on \""
        + connection + "\": it isn't the table the server loaded the dataset's file into" );
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.file", unloadedMessage( stored, table ), null, null );
    }
  }

  private static final java.util.concurrent.atomic.AtomicBoolean INTERNAL_SCANNED = new java.util.concurrent.atomic.AtomicBoolean();

  /**
   * Once a server run: names in the log, at ERROR, every dataset whose table or SQL source reads one of the platform's
   * own databases. They no longer refresh or publish; nothing is deleted.
   */
  private void logInternalSources( List<StoredDataset> all ) {
    if ( !INTERNAL_SCANNED.compareAndSet( false, true ) ) {
      return;
    }
    for ( StoredDataset s : all ) {
      DatasetDefinition d = s.getDefinition();
      Source src = d == null ? null : d.getSource();
      if ( src != null && src.getType() == SourceType.FILE && !DataServices.isLive( src ) ) {
        FileSource f = src.getFile();
        String t = f == null ? null : f.getStagingTable();
        if ( t != null && !org.pentaho.platform.dataaccess.dataset.source.CsvStager.isOwnTable( d.getId(), t ) && !t.equals( f.getKeptTable() ) ) {
          LOG.error( "Dataset " + d.getId() + " (" + d.getName() + ", owner " + d.getOwner() + ") names table \"" + t + "\" on \""
            + src.getConnection() + "\", which the server didn't load its file into" + ( d.getLegacy() != null && d.getLegacy().getUpgradedFrom()
            != null ? " (a Data Source Wizard upgrade)" : "" ) + ". It won't preview or publish until its file is loaded again or an"
            + " administrator keeps the table; nothing was deleted." );
        }
        continue;
      }
      if ( sources.internal() == null || src == null || src.getConnection() == null ) {
        continue;
      }
      try {
        if ( sources.internal().reason( src.getConnection() ) != null ) {
          LOG.error( "Dataset " + d.getId() + " (" + d.getName() + ", owner " + d.getOwner() + ") reads connection \""
            + src.getConnection() + "\", one of the server's own databases. It won't refresh or publish until its source changes;"
            + " nothing was deleted." );
        }
      } catch ( RuntimeException e ) {
        LOG.warn( "Could not check the connection of dataset " + d.getId(), e );
      }
    }
  }

  /** At start-up, as the system: names in the log every dataset that this server's source checks now stop. */
  public void logBlockedSources() {
    logInternalSources( store.list() );
  }

  /** Every dataset the caller may see: certified ones first, then by name. */
  public List<StoredDataset> list() {
    requireView();
    List<StoredDataset> all = store.list();
    logInternalSources( all );
    return all.stream()
      .filter( s -> mayRead( s.getDefinition() ) )
      .sorted( Comparator.comparing( ( StoredDataset s ) -> s.getDefinition().getCertification() == null )
        .thenComparing( s -> String.valueOf( s.getDefinition().getName() ).toLowerCase( Locale.ROOT ) )
        .thenComparing( s -> s.getDefinition().getId() ) )
      .collect( Collectors.toList() );
  }

  /** Whether the caller may certify datasets. */
  public boolean canCertify() {
    return permissions.canCertify();
  }

  // ------------------------------------------------------------------------------------------------
  // Trust: certification and quality

  /** The longest note a certification keeps. */
  public static final int MAX_CERTIFICATION_NOTE = 500;

  /**
   * Certifies the dataset as trusted, as the caller, now, with {@code note}; replaces an earlier certification.
   * Needs the Certify Datasets permission and that the caller can see the dataset, not that they can change it.
   */
  public StoredDataset certify( String id, String note ) {
    requireView();
    requireCertify();
    String text = note == null ? null : note.trim();
    if ( text != null && text.length() > MAX_CERTIFICATION_NOTE ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "note", "A certification note can be at most " + MAX_CERTIFICATION_NOTE
        + " characters", List.of( new DatasetProblem( "note", "must be at most " + MAX_CERTIFICATION_NOTE + " characters" ) ), null );
    }
    StoredDataset s = readable( id );
    DatasetDefinition d = s.getDefinition();
    d.setCertification( new DatasetDefinition.Certification( currentUser.get(), java.time.Instant.now().toString(),
      text == null || text.isEmpty() ? null : text ) );
    return store.update( d, s.getVersion() );
  }

  /** Withdraws the dataset's certification (Certify Datasets permission); nothing to do when it has none. */
  public StoredDataset uncertify( String id ) {
    requireView();
    requireCertify();
    StoredDataset s = readable( id );
    if ( s.getDefinition().getCertification() == null ) {
      return s;
    }
    s.getDefinition().setCertification( null );
    return store.update( s.getDefinition(), s.getVersion() );
  }

  /**
   * A quality warning when the dataset's latest load failed (so its data is older than it should be); it clears
   * with the next load that succeeds. Empty when there is none, or no load has been recorded.
   */
  public java.util.Optional<DatasetRefresh> failedRefresh( String id ) {
    try {
      List<DatasetRefresh> loads = sources.history().list( id );
      return loads.isEmpty() || loads.get( 0 ).getState() != DatasetRefresh.State.FAILED
        ? java.util.Optional.empty() : java.util.Optional.of( loads.get( 0 ) );
    } catch ( RuntimeException e ) {
      LOG.warn( "Could not read the loads of dataset " + id, e );
      return java.util.Optional.empty();
    }
  }

  public StoredDataset get( String id ) {
    requireView();
    return withCurrentNames( readable( id ) );
  }

  /**
   * Whether the caller may change the dataset (CWBA-1039): the same checks as saving it ({@link #update}): Manage
   * Datasets, then owner, administrator or write access under its sharing, decided by the repository. Not found
   * (404) for a caller who can't read it, as for a missing dataset, so ids can't be probed.
   */
  public boolean canEdit( String id ) {
    requireView();
    StoredDataset s = readable( id );
    if ( !permissions.canManage() ) {
      return false;
    }
    DatasetDefinition d = s.getDefinition();
    return isOwnerOrAdmin( d ) || sharing.canWrite( d.getId() );
  }

  /**
   * Creates a draft. Without an id, one is made from the name ("Monthly orders" -> "monthly-orders",
   * then "monthly-orders-2"…). The owner defaults to the caller.
   */
  public StoredDataset create( DatasetDefinition definition ) {
    requireManage();
    requireName( definition );
    if ( definition.getId() == null || definition.getId().trim().isEmpty() ) {
      definition.setId( uniqueId( definition.getName() ) );
    } else {
      requireValidId( definition.getId(), "id" );
    }
    if ( definition.getOwner() == null || definition.getOwner().trim().isEmpty() ) {
      definition.setOwner( currentUser.get() );
    }
    keepServerFields( definition, null );
    guardTransformation( definition, null );
    guardNativeConnection( definition, null );
    guardConnectorOutput( definition, null );
    stampConnection( definition, null );
    definition.setSchemaVersion( DatasetUpgrades.CURRENT_VERSION );
    return store.create( definition );
  }

  /**
   * Replaces a draft. {@code expectedVersion} is the version the caller read (the ETag); without it
   * the update is refused, so nobody overwrites a change they never saw.
   */
  public StoredDataset update( String id, DatasetDefinition definition, String expectedVersion ) {
    requireManage();
    requireValidId( id, "" );
    requireVersion( expectedVersion );
    if ( definition.getId() == null ) {
      definition.setId( id );
    } else if ( !definition.getId().equals( id ) ) {
      throw new DatasetApiException( Code.INVALID_DEFINITION, "id",
        "is \"" + definition.getId() + "\" but the address names \"" + id + "\"; a dataset's id can't change", null, null );
    }
    requireName( definition );
    DatasetDefinition current = writable( id ).getDefinition();
    if ( definition.getOwner() == null || definition.getOwner().trim().isEmpty() ) {
      definition.setOwner( current.getOwner() );
    } else if ( !definition.getOwner().equals( current.getOwner() ) && !isOwnerOrAdmin( current ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "owner", "Only the owner or an administrator can hand a dataset to someone else",
        null, null );
    }
    keepServerFields( definition, current );
    guardTransformation( definition, current );
    guardNativeConnection( definition, current );
    guardConnectorOutput( definition, current );
    stampConnection( definition, current );
    // A certification vouches for what was reviewed: it goes when the data or model changes, not with a renaming.
    definition.setCertification( sameContent( definition, current ) ? current.getCertification() : null );
    definition.setSchemaVersion( DatasetUpgrades.CURRENT_VERSION );
    StoredDataset updated = store.update( definition, expectedVersion );
    String staged = stagedTable( current );
    if ( staged != null && DataServices.isLive( definition.getSource() ) && sources.canStage() ) {
      // Gone live (CWBA-197): the table its last load filled is read no more.
      try {
        sources.stager().drop( id, current.getSource().getConnection(), staged );
      } catch ( RuntimeException e ) {
        LOG.warn( "Dataset " + id + " went live; its staging table " + staged + " couldn't be dropped", e );
      }
    }
    return updated;
  }

  /** What still has to be fixed before the dataset can be published; empty when it is ready. */
  public List<DatasetProblem> validate( String id ) {
    requireView();
    return validator.validate( readable( id ).getDefinition() );
  }

  public void delete( String id, String expectedVersion ) {
    delete( id, expectedVersion, true );
  }

  /**
   * Deletes the dataset. Unless {@code confirmed}, refused (409, IN_USE) when reports use what it published: the
   * repository is scanned for changes first, and the refusal lists the reports in its problems.
   */
  public void delete( String id, String expectedVersion, boolean confirmed ) {
    requireManage();
    requireValidId( id, "" );
    requireVersion( expectedVersion );
    DatasetDefinition d = writable( id ).getDefinition();
    if ( !confirmed && PublishedIds.published( d ) ) {
      // Time-boxed: after a long downtime a big repository could make the delete time out. Unread files mean "not known
      // yet", never "unused", so the delete waits for them (or is confirmed).
      org.pentaho.platform.dataaccess.dataset.lineage.LineageIndex scanned = refreshLineageQuietly( DELETE_SCAN_BUDGET );
      if ( scanned != null && scanned.getPending() > 0 ) {
        throw new DatasetApiException( Code.IN_USE, "", "Which reports use this dataset is still being worked out (" + scanned.getPending()
          + " report files left to read). Try again in a minute, or confirm to delete it anyway.", List.of(), null );
      }
      Downstream used = downstream( d );
      if ( !used.reports.isEmpty() || used.hidden > 0 ) {
        List<DatasetProblem> problems = new ArrayList<>();
        used.reports.forEach( r -> problems.add( new DatasetProblem( r.getPath(), r.getVia() == null ? "uses this dataset"
          : "shows " + r.getVia() + ", which uses this dataset" ) ) );
        if ( used.hidden > 0 ) {
          problems.add( new DatasetProblem( "", used.hidden + ( used.hidden == 1 ? " report you can't open uses" : " reports you can't open use" )
            + " this dataset" ) );
        }
        int n = used.reports.size() + used.hidden;
        throw new DatasetApiException( Code.IN_USE, "", n + ( n == 1 ? " report uses" : " reports use" ) + " this dataset; they stop "
          + "working when it is deleted. Confirm to delete it anyway.", problems, null );
      }
    }
    store.delete( id, expectedVersion );
    drafts.removeDataset( id ); // CWBA-828
    String staged = stagedTable( d );
    if ( staged != null && sources.canStage() ) {
      sources.stager().drop( id, d.getSource().getConnection(), staged );
    }
    DatasetDefinition.MovedFrom moved = d.getSource() == null || d.getSource().getFile() == null ? null
      : d.getSource().getFile().getMovedFrom();
    if ( moved != null && sources.canStage() ) {
      sources.stager().drop( id, moved.getConnection(), moved.getTable() ); // CWBA-413: the table a move left behind
    }
    if ( sources.hasFiles() ) {
      sources.files().deleteAll( id );
    }
    try {
      sources.schedules().remove( id );
    } catch ( RuntimeException e ) {
      LOG.warn( "Dataset " + id + " was deleted but its schedule could not be removed", e );
    }
    try {
      sources.versions().deleteAll( id );
    } catch ( RuntimeException e ) {
      LOG.warn( "Dataset " + id + " was deleted but its versions could not be", e );
    }
    try {
      sources.history().deleteAll( id );
    } catch ( RuntimeException e ) {
      LOG.warn( "Dataset " + id + " was deleted but its refresh history could not be", e );
    }
    try {
      sources.runLogs().deleteAll( id );
    } catch ( RuntimeException e ) {
      LOG.warn( "Dataset " + id + " was deleted but its run logs could not be", e );
    }
    if ( PublishedIds.published( d ) && sources.canPublish() ) {
      try {
        // what was made independent (CWBA-348) is no longer the dataset's: it stays
        sources.publisher().unpublish( PublishedIds.of( d ), !PublishedIds.domainDetached( d ), !PublishedIds.catalogDetached( d ) );
      } catch ( RuntimeException e ) {
        LOG.warn( "Dataset " + id + " was deleted but what it published could not be removed", e );
      }
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Publishing

  /** What publishing stored, and the dataset's version afterwards (new when the ids were fixed now). */
  public static final class Published {
    private final StoredDataset dataset;
    private final PublishedIds ids;
    private final boolean analysis;
    private final List<String> warnings;

    Published( StoredDataset dataset, PublishedIds ids, boolean analysis, List<String> warnings ) {
      this.dataset = dataset;
      this.ids = ids;
      this.analysis = analysis;
      this.warnings = warnings;
    }

    public StoredDataset getDataset() {
      return dataset;
    }

    public PublishedIds getIds() {
      return ids;
    }

    /** Whether a Mondrian catalog was published (the model has measures). */
    public boolean isAnalysis() {
      return analysis;
    }

    public List<String> getWarnings() {
      return warnings;
    }
  }

  /**
   * Publishes the dataset for reporting: its metadata domain and, when its model has measures, its
   * Mondrian catalog. The ids are fixed the first time (from the dataset's id and name, made unique
   * against what the server has) and kept in the definition, so a republish replaces the same domain
   * and catalog. A file must be loaded first.
   */
  public Published publish( String id, String expectedVersion ) {
    return publish( id, expectedVersion, null, null );
  }

  /**
   * As {@link #publish(String, String)}, recording the published definition as the dataset's next version (CWBA-76),
   * with {@code note} saying why; {@code restoredFrom} is the version a restore published again.
   */
  public Published publish( String id, String expectedVersion, String note, Integer restoredFrom ) {
    requireManage();
    requireValidId( id, "" );
    requireVersion( expectedVersion );
    StoredDataset current = writable( id );
    if ( !current.getVersion().equals( expectedVersion ) ) {
      throw new DatasetApiException( Code.STALE_VERSION, "The dataset changed since it was read; read it again before publishing" );
    }
    DatasetDefinition d = json.read( json.write( current.getDefinition() ) );
    // Drafts may be incomplete; what is published must be valid as a whole (model, relationships…).
    List<DatasetProblem> problems = validator.validate( d );
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(),
        "The dataset can't be published: " + problems.get( 0 ), problems, null );
    }
    requireLiveRunnable( d );
    ModelPublisher publisher = sources.publisher();
    String connection = d.getSource().getConnection();
    if ( connection == null || connection.trim().isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.connection",
        d.getSource().getType() == SourceType.FILE ? "Load the file before publishing" : "The source has no connection", null, null );
    }
    PhysicalSource source = physical( d, connection, publisher );
    boolean fixedNow = !PublishedIds.assigned( d );
    PublishedIds ids = fixedNow ? unique( PublishedIds.of( d ), publisher ) : PublishedIds.of( d );
    if ( fixedNow ) {
      // CWBA-1051: a new dataset's first model shows join keys and years as they are ("0"); saved with the ids below,
      // so the author sees the format and can change it. Later publishes, and upgraded wizard sources, add nothing.
      DatasetModelGenerator.showKeysAndYearsAsIs( d );
    }
    DatasetModelGenerator.Generated g = generator.generate( d, source, ids, reportAccess( d ) );
    boolean domain = !PublishedIds.domainDetached( d );
    // CWBA-1036: without the Analysis engine no analysis model is made; the metadata model is published as usual
    boolean analysis = sources.analysisInstalled();
    boolean catalog = !PublishedIds.catalogDetached( d ) && analysis;
    publisher.publish( connection, g, domain, catalog );
    StoredDataset stored = current;
    boolean firstOverWizardSource = !fixedNow && !PublishedIds.published( d );
    if ( fixedNow ) {
      ids.keepIn( d );
    }
    if ( firstOverWizardSource ) {
      d.getLegacy().setPublishedAt( java.time.Instant.now().toString() );
    }
    if ( fixedNow || firstOverWizardSource ) {
      stored = store.update( d, expectedVersion );
    }
    List<String> warnings = new ArrayList<>( g.getWarnings() );
    warnings.addAll( joinWarnings( d ) );
    warnings.addAll( detachedWarnings( d ) );
    if ( !analysis && g.getMondrianSchema() != null && !PublishedIds.catalogDetached( d ) ) {
      warnings.add( NO_ANALYSIS );
    }
    recordVersion( stored.getDefinition(), note, restoredFrom, warnings );
    return new Published( stored, ids, catalog && g.getMondrianSchema() != null, warnings );
  }

  // ------------------------------------------------------------------------------------------------
  // Remote files: cloud storage and REST (CWBA-77)

  /** What a pull did: the dataset as it is now, and whether its file was already the newest. */
  public static final class Pulled {
    public final StoredDataset dataset;
    public final DatasetDefinition.RemoteFile file;
    public final boolean unchanged;

    Pulled( StoredDataset dataset, DatasetDefinition.RemoteFile file, boolean unchanged ) {
      this.dataset = dataset;
      this.file = file;
      this.unchanged = unchanged;
    }

    public DatasetDefinition.RemoteFile getFile() {
      return file;
    }

    public boolean isUnchanged() {
      return unchanged;
    }
  }

  /** A transformation that ran and failed: its run log's id. */
  static final class RunFailed extends DatasetApiException {
    final String runLog;

    RunFailed( String message, String runLog ) {
      super( Code.SOURCE_FAILED, "source.file.remote.transformation", message, null, null );
      this.runLog = runLog;
    }
  }

  /** The end of a run's log, to say why it failed. */
  private static String lastLines( String log ) {
    if ( log == null || log.isBlank() ) {
      return "";
    }
    String[] lines = log.strip().split( "\\R" );
    StringBuilder b = new StringBuilder( "\n" );
    for ( int i = Math.max( 0, lines.length - 5 ); i < lines.length; i++ ) {
      b.append( lines[ i ] ).append( '\n' );
    }
    return b.toString().stripTrailing();
  }

  /** A transformation's steps and parameters (with defaults), to choose the output step; administrators, as they read it. */
  public org.pentaho.platform.dataaccess.dataset.source.TransformationRunner.Described describeTransformation( String path ) {
    requireManage();
    requireAdministrator( "Only administrators choose the transformations datasets run" );
    if ( path == null || !path.trim().startsWith( "/" ) || !path.trim().toLowerCase( Locale.ROOT ).endsWith( ".ktr" ) ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "path", "Give a transformation's repository path, such as /public/etl/orders.ktr",
        null, null );
    }
    try {
      return sources.transformations().describe( sources.repositoryFiles().read( path.trim() ) );
    } catch ( java.io.IOException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "path", e.getMessage(), null, e );
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Who may run which transformation (review of #31): running one is running code on the server.

  // ------------------------------------------------------------------------------------------------
  // CWBA-542: the former cloud connections file, after the upgrade to VFS connections.

  private volatile org.pentaho.platform.dataaccess.vfs.FormerCloudConnections formerCloud;

  private org.pentaho.platform.dataaccess.vfs.FormerCloudConnections formerCloud() {
    if ( formerCloud == null ) {
      formerCloud = new org.pentaho.platform.dataaccess.vfs.FormerCloudConnections(
        new org.pentaho.platform.dataaccess.vfs.FormerCloudConnections.InRepository() );
    }
    return formerCloud;
  }

  /** For tests. */
  void setFormerCloudConnections( org.pentaho.platform.dataaccess.vfs.FormerCloudConnections former ) {
    this.formerCloud = former;
  }

  /** Administrators: whether the former file is there, when it changed and what it holds (no secret). */
  public org.pentaho.platform.dataaccess.vfs.FormerCloudConnections.Status formerCloudConnections() {
    requireAdministrator( "Only administrators see the former cloud connections file" );
    return formerCloud().status();
  }

  /**
   * Administrators: deletes the former file permanently, after the checks of {@link #formerCloudConnections()}; 409
   * with the reason when it may not go yet. One audit line, with the user and how many connections it held.
   */
  public org.pentaho.platform.dataaccess.vfs.FormerCloudConnections.Status removeFormerCloudConnections() {
    requireAdministrator( "Only administrators may remove the former cloud connections file" );
    org.pentaho.platform.dataaccess.vfs.FormerCloudConnections.Status removed;
    try {
      removed = formerCloud().remove();
    } catch ( org.pentaho.platform.dataaccess.vfs.FormerCloudConnections.Refused r ) {
      throw new DatasetApiException( Code.CONFLICT, r.getMessage() );
    }
    org.apache.commons.logging.LogFactory.getLog( StagingMove.AUDIT_LOGGER ).info( String.format(
      "former cloud connections file removed by=%s connections=%d earlierVersions=%d", currentUser.get(),
      removed.connections().size(), removed.versions() ) );
    return formerCloud().status();
  }

  private void requireAdministrator( String why ) {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, why );
    }
  }

  private static DatasetDefinition.RemoteSource remoteOf( DatasetDefinition d ) {
    Source s = d == null ? null : d.getSource();
    return s == null || s.getType() != SourceType.FILE || s.getFile() == null ? null : s.getFile().getRemote();
  }

  private static boolean runsTransformation( DatasetDefinition.RemoteSource r ) {
    return r != null && r.getTransformation() != null && !r.getTransformation().isBlank();
  }

  /** What decides what a transformation dataset runs: the file, the step and its parameters. */
  static boolean sameRun( DatasetDefinition.RemoteSource a, DatasetDefinition.RemoteSource b ) {
    return java.util.Objects.equals( a.getTransformation() == null ? null : a.getTransformation().trim(),
      b.getTransformation() == null ? null : b.getTransformation().trim() )
      && java.util.Objects.equals( a.getStep(), b.getStep() ) && java.util.Objects.equals( a.getParameters(), b.getParameters() )
      && java.util.Objects.equals( blankToNull( a.getDataServiceConnection() ), blankToNull( b.getDataServiceConnection() ) );
  }

  private static String blankToNull( String s ) {
    return s == null || s.isBlank() ? null : s.trim();
  }

  /**
   * A live dataset's transformation runs in the server for every query through its data service (CWBA-197): before
   * this server sends one (sample, profile, preview, publish), the same checks as a staged run. After publishing,
   * report queries run the file as it is then; the trust boundary is the administrator-only folder.
   */
  private void requireLiveRunnable( DatasetDefinition d ) {
    if ( !DataServices.isLive( d.getSource() ) ) {
      return;
    }
    DatasetDefinition.RemoteSource r = d.getSource().getFile().getRemote();
    requireTrustedTransformation( r );
    try {
      requireNoCodeSteps( r.getTransformation().trim(), sources.repositoryFiles().read( r.getTransformation().trim() ) );
    } catch ( java.io.IOException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote.transformation", e.getMessage(), null, e );
    }
  }

  /**
   * Only administrators choose what a dataset runs: its transformation, step and parameters. Their save approves the
   * file as it is now: its version is kept, and a run of any other version is refused. Others may change the rest of
   * the dataset; the approved version stays.
   */
  private void guardTransformation( DatasetDefinition incoming, DatasetDefinition current ) {
    DatasetDefinition.RemoteSource in = remoteOf( incoming );
    if ( !runsTransformation( in ) ) {
      if ( in != null ) {
        in.setTransformationVersion( null );
      }
      return;
    }
    DatasetDefinition.RemoteSource was = remoteOf( current );
    if ( !permissions.canAdminister() ) {
      if ( !runsTransformation( was ) || !sameRun( in, was ) ) {
        throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.transformation", "Only administrators may choose the "
          + "transformation a dataset runs, its step or its parameters: running one runs code on the server", null, null );
      }
      in.setTransformationVersion( was.getTransformationVersion() );
      return;
    }
    org.pentaho.platform.dataaccess.dataset.source.TransformationSettings settings = sources.transformationSettings().get();
    String path = in.getTransformation().trim();
    if ( !settings.holds( path ) ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.file.remote.transformation", "must be in " + settings.getFolder()
        + ", the folder datasets' transformations come from (Settings)", List.of( new DatasetProblem( "source.file.remote.transformation",
        "must be in " + settings.getFolder() ) ), null );
    }
    in.setTransformationVersion( sources.transformationFiles().stamp( path ) );
  }

  /**
   * A dataset read through a native connector connection (CWBA-627) is saved onto it only by someone who may read it,
   * for an owner who may: when it is new, or names another connection. Saving other changes to a dataset whose
   * connection is no longer shared stays possible; its next load is refused.
   */
  private void guardNativeConnection( DatasetDefinition incoming, DatasetDefinition current ) {
    DatasetDefinition.RemoteSource in = remoteOf( incoming );
    if ( in == null || !in.readsConnector() ) {
      return;
    }
    DatasetDefinition.RemoteSource was = remoteOf( current );
    if ( was != null && was.readsConnector() && in.getNativeConnection().trim().equals( was.getNativeConnection().trim() ) ) {
      return;
    }
    in.setNativeConnection( in.getNativeConnection().trim() );
    org.pentaho.platform.dataaccess.connector.NativeConnectionService svc = nativeConnections();
    svc.check( currentUser.get(), in.getNativeConnection(), org.pentaho.platform.dataaccess.connector.NativeConnectionService.Access.READ );
    String owner = incoming.getOwner();
    if ( owner != null && !owner.isBlank() && !owner.equals( currentUser.get() ) ) {
      try {
        svc.check( owner, in.getNativeConnection(), org.pentaho.platform.dataaccess.connector.NativeConnectionService.Access.READ );
      } catch ( DatasetApiException e ) {
        throw new DatasetApiException( Code.FORBIDDEN, "owner", "The dataset's owner, " + owner + ", may not use the connector "
          + "connection \"" + in.getNativeConnection() + "\"", null, null );
      }
    }
  }

  /**
   * A dataset is set to write to a connector table (CWBA-628) only by someone who may write to it, for an owner who may,
   * on a connector that can, in the mode asked: when the target is new or changes (connection, table, mode or keys).
   */
  private void guardConnectorOutput( DatasetDefinition incoming, DatasetDefinition current ) {
    DatasetDefinition.ConnectorOutput in = incoming.getConnectorOutput();
    if ( in == null || in.getNativeConnection() == null || in.getNativeConnection().isBlank() ) {
      return;
    }
    in.setNativeConnection( in.getNativeConnection().trim() );
    DatasetDefinition.ConnectorOutput was = current == null ? null : current.getConnectorOutput();
    if ( was != null && sameTarget( in, was ) ) {
      return;
    }
    nativeWriter().check( in, incoming.getOwner() );
  }

  private static boolean sameTarget( DatasetDefinition.ConnectorOutput a, DatasetDefinition.ConnectorOutput b ) {
    return java.util.Objects.equals( a.getNativeConnection(), b.getNativeConnection() == null ? null : b.getNativeConnection().trim() )
      && a.getMode() == b.getMode() && java.util.Objects.equals( a.getKeys(), b.getKeys() )
      && a.getNativeTable() != null && b.getNativeTable() != null
      && java.util.Objects.equals( a.getNativeTable().getNamespace(), b.getNativeTable().getNamespace() )
      && java.util.Objects.equals( a.getNativeTable().getName(), b.getNativeTable().getName() );
  }

  private org.pentaho.platform.dataaccess.connector.NativeDatasetWriter nativeWriter;

  /** Writes datasets' rows through native connector connections (CWBA-628). */
  public synchronized org.pentaho.platform.dataaccess.connector.NativeDatasetWriter nativeWriter() {
    if ( nativeWriter == null ) {
      nativeWriter = new org.pentaho.platform.dataaccess.connector.NativeDatasetWriter( currentUser, this::nativeConnections );
    }
    return nativeWriter;
  }

  /**
   * Writes the dataset's loaded rows to its connector table now, as its owner (CWBA-628). Recorded in its history as a
   * WRITE, failed or not.
   */
  public DatasetRefresh writeToConnector( String id ) {
    requireManage();
    requireValidId( id, "" );
    return writeRecorded( writable( id ), DatasetRefresh.Trigger.USER );
  }

  private DatasetRefresh writeRecorded( StoredDataset stored, DatasetRefresh.Trigger trigger ) {
    DatasetDefinition d = stored.getDefinition();
    String id = d.getId();
    DatasetRefresh record = new DatasetRefresh();
    record.setId( java.util.UUID.randomUUID().toString() );
    record.setMode( DatasetRefresh.Mode.WRITE );
    record.setTrigger( trigger );
    record.setUser( currentUser.get() );
    record.setStarted( java.time.Instant.now().toString() );
    try {
      long rows = writeRows( d );
      record.setState( DatasetRefresh.State.SUCCEEDED );
      record.setRows( rows );
      return record;
    } catch ( RuntimeException e ) {
      SourceFailures.failed( "write", id, e );
      record.setState( DatasetRefresh.State.FAILED );
      record.setError( e.getMessage() );
      throw e;
    } finally {
      record.setFinished( java.time.Instant.now().toString() );
      try {
        sources.history().add( id, record );
      } catch ( RuntimeException e ) {
        LOG.warn( "Could not record the write of dataset " + id, e );
      }
    }
  }

  private long writeRows( DatasetDefinition d ) {
    DatasetDefinition.ConnectorOutput o = d.getConnectorOutput();
    if ( o == null ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "connectorOutput", "This dataset isn't written anywhere", null, null );
    }
    List<DatasetProblem> problems = validator.validate( d ).stream().filter( p -> p.getPath().startsWith( "connectorOutput" ) )
      .collect( Collectors.toList() );
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(), "The rows can't be written: "
        + problems.get( 0 ), problems, null );
    }
    String table = stagedTable( d );
    if ( table == null ) {
      throw new DatasetApiException( Code.CONFLICT, "connectorOutput", "The dataset has no loaded rows yet; load it first", null, null );
    }
    Map<String, String> stagedBySource = new java.util.HashMap<>();
    for ( DatasetDefinition.StagedColumn c : d.getSource().getFile().getStagedColumns() ) {
      stagedBySource.put( c.getSourceName(), c.getName() );
    }
    List<org.pentaho.platform.dataaccess.connector.NativeDatasetWriter.Out> columns = new ArrayList<>();
    List<String> stagedNames = new ArrayList<>();
    for ( DatasetDefinition.Column c : d.getColumns() ) {
      if ( c.getExpression() != null && !c.getExpression().isBlank() || c.getSourceName() == null ) {
        continue; // calculated: not in the staged table
      }
      String staged = stagedBySource.getOrDefault( c.getSourceName(), c.getSourceName() );
      columns.add( new org.pentaho.platform.dataaccess.connector.NativeDatasetWriter.Out( c.getName(), c.getType(), staged ) );
      stagedNames.add( staged );
    }
    if ( columns.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "columns", "The dataset has no loaded columns to write", null, null );
    }
    CsvStager stager = sources.stager();
    String connection = d.getSource().getConnection();
    return nativeWriter().write( o, d.getOwner(), d.getName(), columns,
      new org.pentaho.platform.dataaccess.connector.NativeDatasetWriter.Staged() {
        @Override
        public <T> T read( org.pentaho.platform.dataaccess.connector.NativeDatasetWriter.StagedReading<T> reading ) {
          return stager.read( d.getId(), connection, table, stagedNames, reading::read );
        }
      } );
  }

  private org.pentaho.platform.dataaccess.connector.NativeDatasetReader nativeReader;

  /** Reads datasets' tables through native connector connections (CWBA-627). */
  public synchronized org.pentaho.platform.dataaccess.connector.NativeDatasetReader nativeReader() {
    if ( nativeReader == null ) {
      nativeReader = new org.pentaho.platform.dataaccess.connector.NativeDatasetReader( currentUser, this::nativeConnections,
        sources.maxStagedRows() );
    }
    return nativeReader;
  }

  /** The tables a connector connection shared with the caller offers, for the dataset editor. */
  public List<org.pentaho.platform.dataaccess.connector.NativeDatasetReader.Table> connectorTables( String connection ) {
    requireManage();
    return nativeReader().tables( connection );
  }

  /** A table's columns, through a connector connection shared with the caller. */
  public List<org.pentaho.platform.dataaccess.connector.NativeDatasetReader.ColumnInfo> connectorColumns( String connection,
                                                                                                         DatasetDefinition.NativeTable table ) {
    requireManage();
    return nativeReader().columns( connection, table );
  }

  /** A table's first rows, through a connector connection shared with the caller, before any dataset is saved. */
  public org.pentaho.platform.dataaccess.connector.NativeDatasetReader.Preview connectorPreview( String connection,
                                                                                               DatasetDefinition.NativeTable table, int limit ) {
    requireManage();
    if ( limit < 1 || limit > org.pentaho.platform.dataaccess.dataset.source.SourceLimits.MAX_SAMPLE_ROWS ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "limit", "must be between 1 and "
        + org.pentaho.platform.dataaccess.dataset.source.SourceLimits.MAX_SAMPLE_ROWS, null, null );
    }
    return nativeReader().preview( connection, table, limit );
  }

  /**
   * Says, on save, which kind of connection a remote file source names, and for a Helix VFS connection keeps its id
   * (CWBA-393). Nothing is guessed later from the name: a dataset stays on the connection it was saved with even when a
   * PDI connection with the same name appears, or the VFS connection is renamed. The kind and id sent by a client
   * (or found in an imported package) are not trusted: when the connection is unchanged they are kept as saved here,
   * otherwise they are decided again. A saved VFS connection that no longer exists is decided again too, so choosing a
   * new connection with the old name repairs the dataset; a fetch never does that.
   */
  private void stampConnection( DatasetDefinition incoming, DatasetDefinition current ) {
    DatasetDefinition.RemoteSource in = remoteOf( incoming );
    if ( in == null || in.getConnection() == null || in.getConnection().isBlank() ) {
      if ( in != null ) {
        in.setConnectionKind( null );
        in.setConnectionId( null );
      }
      return;
    }
    DatasetDefinition.RemoteSource was = remoteOf( current );
    if ( was != null && was.getConnectionKind() != null && sameConnection( in.getConnection(), was ) ) {
      if ( !was.isVfsConnection() ) {
        in.setConnectionKind( was.getConnectionKind() );
        in.setConnectionId( null );
        return;
      }
      java.util.Optional<org.pentaho.platform.dataaccess.vfs.VfsConnectionRecord> still = vfsRecord( was.getConnectionId() );
      if ( still.isPresent() ) {
        in.setConnectionKind( was.getConnectionKind() );
        in.setConnectionId( was.getConnectionId() );
        in.setConnection( still.get().getName() );
        return;
      }
    }
    decideKind( in );
  }

  /** Whether a name sent on save still names the saved connection: its saved name, or its name now after a rename. */
  private boolean sameConnection( String name, DatasetDefinition.RemoteSource was ) {
    if ( name.trim().equalsIgnoreCase( was.getConnection() == null ? "" : was.getConnection().trim() ) ) {
      return true;
    }
    return was.isVfsConnection() && vfsRecord( was.getConnectionId() ).map( c -> name.trim().equalsIgnoreCase( c.getName() ) ).orElse( false );
  }

  private java.util.Optional<org.pentaho.platform.dataaccess.vfs.VfsConnectionRecord> vfsRecord( String id ) {
    return id == null || id.isBlank() ? java.util.Optional.empty() : sources.vfsConnections().byId( id );
  }

  /**
   * The kind (and id) of a source that has none yet, decided by which connections <b>exist</b> (by name, ignoring case),
   * never by what the caller may read: a Helix VFS connection with the name, else a PDI one. Whether the caller and the
   * owner may read it is checked afterwards, and refused as before.
   */
  private void decideKind( DatasetDefinition.RemoteSource r ) {
    java.util.Optional<org.pentaho.platform.dataaccess.vfs.VfsConnectionRecord> vfs = r.getConnection() == null || r.getConnection().isBlank()
      ? java.util.Optional.empty() : sources.vfsConnections().named( r.getConnection().trim() );
    if ( vfs.isPresent() ) {
      r.setConnectionKind( DatasetDefinition.RemoteSource.KIND_VFS );
      r.setConnectionId( vfs.get().getId() );
    } else {
      r.setConnectionKind( DatasetDefinition.RemoteSource.KIND_PDI );
      r.setConnectionId( null );
    }
  }

  /**
   * A remote source as a fetch reads it. One saved before CWBA-393 gets its kind decided now, on a copy, so the fetch
   * doesn't save it (the next deliberate save does). A saved kind and id are used as they are.
   */
  private DatasetDefinition.RemoteSource kindOf( DatasetDefinition.RemoteSource r ) {
    if ( r.getConnectionKind() != null ) {
      return r;
    }
    DatasetDefinition.RemoteSource copy = new DatasetDefinition.RemoteSource();
    copy.setConnection( r.getConnection() );
    copy.setFolder( r.getFolder() );
    copy.setPattern( r.getPattern() );
    decideKind( copy );
    return copy;
  }

  /**
   * The dataset as the editor shows it: a Helix VFS connection renamed since the save is shown by its name now, to
   * people who may read it (CWBA-393). Nothing is saved.
   */
  private StoredDataset withCurrentNames( StoredDataset s ) {
    DatasetDefinition.RemoteSource r = remoteOf( s.getDefinition() );
    if ( r == null || !r.isVfsConnection() || r.getConnectionId() == null ) {
      return s;
    }
    String now;
    try {
      now = vfsFiles().currentName( r.getConnectionId() ).orElse( null );
    } catch ( RuntimeException e ) {
      LOG.debug( "The current name of VFS connection " + r.getConnectionId() + " couldn't be read", e );
      return s;
    }
    if ( now == null || now.equals( r.getConnection() ) ) {
      return s;
    }
    DatasetDefinition d = json.read( json.write( s.getDefinition() ) );
    remoteOf( d ).setConnection( now );
    return new StoredDataset( d, s.getVersion(), s.getUpdated() );
  }

  /** Before a run: the file is in the trusted folder, only administrators can change it, and it's the approved version. */
  private void requireTrustedTransformation( DatasetDefinition.RemoteSource r ) {
    org.pentaho.platform.dataaccess.dataset.source.TransformationSettings settings = sources.transformationSettings().get();
    String path = r.getTransformation().trim();
    String refused = "The transformation " + path + " won't run: ";
    if ( !settings.holds( path ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.transformation", refused + "it isn't in " + settings.getFolder()
        + ", the folder datasets' transformations come from", null, null );
    }
    String others = sources.transformationFiles().writableByOthers( path );
    if ( others != null ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.transformation", refused + others + ". Only administrators may "
        + "be able to change what the server runs", null, null );
    }
    String now = sources.transformationFiles().stamp( path );
    if ( now == null || !now.equals( r.getTransformationVersion() ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.transformation", refused + "it changed since an administrator "
        + "saved this dataset. An administrator reviews it and saves the dataset again", null, null );
    }
  }

  /** Steps that run code are refused unless an administrator allowed them. */
  private void requireNoCodeSteps( String path, byte[] ktr ) throws java.io.IOException {
    if ( sources.transformationSettings().get().isAllowCodeSteps() ) {
      return;
    }
    List<String> code = org.pentaho.studio.pdi.TransformationPolicy.codeSteps( ktr );
    if ( !code.isEmpty() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.transformation", "The transformation " + path + " won't run: "
        + "its steps " + String.join( ", ", code ) + " run code, which administrators haven't allowed (Settings)", null, null );
    }
  }

  /** Administrators: where datasets' transformations come from, and whether code steps are allowed. */
  public org.pentaho.platform.dataaccess.dataset.source.TransformationSettings transformationSettings() {
    requireAdministrator( "Only administrators see where datasets' transformations come from" );
    return sources.transformationSettings().get();
  }

  public org.pentaho.platform.dataaccess.dataset.source.TransformationSettings setTransformationSettings(
    org.pentaho.platform.dataaccess.dataset.source.TransformationSettings settings ) {
    requireAdministrator( "Only administrators choose where datasets' transformations come from" );
    String f = settings.getFolder() == null ? "" : settings.getFolder().trim().replaceAll( "/+$", "" );
    if ( !f.startsWith( "/" ) || f.length() < 2 || org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.climbs( f ) ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "folder", "must be a repository folder such as "
        + org.pentaho.platform.dataaccess.dataset.source.TransformationSettings.DEFAULT_FOLDER, null, null );
    }
    settings.setFolder( f );
    sources.transformationSettings().set( settings );
    return sources.transformationSettings().get();
  }

  /**
   * One of a transformation dataset's run logs (CWBA-78), for those who may change the dataset: a Kettle log can print
   * parameter values and database URLs.
   */
  public RunLogs.RunLog runLog( String id, String logId ) {
    requireManage();
    requireValidId( id, "" );
    writable( id );
    return sources.runLogs().get( id, logId )
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No run log " + logId + " for this dataset (the last " + RunLogs.KEEP
        + " are kept)" ) );
  }

  /**
   * The VFS connections a remote file dataset may read from (those an administrator allowed): names and types, no
   * settings.
   */
  public List<org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.Connection> fileConnections() {
    requireManage();
    // The cloud connections shared with the caller (CWBA-367), then PDI's that an administrator allowed.
    List<org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.Connection> out = new ArrayList<>( vfsFiles().usable() );
    try {
      List<org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed> allowed = sources.fileAccess().get();
      sources.remote().connections().stream()
        .filter( c -> org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.find( allowed, c.name ).isPresent() )
        // A PDI connection whose name is a Helix VFS connection's is hidden, whether or not the caller may read that one.
        .filter( c -> !sources.vfsConnections().named( c.name ).isPresent() )
        .forEach( out::add );
      return out;
    } catch ( RuntimeException e ) {
      LOG.warn( "The file connections couldn't be listed", e );
      throw new DatasetApiException( Code.SOURCE_FAILED, "", "The file connections couldn't be listed: " + e.getMessage(), null, e );
    }
  }

  /**
   * Refuses a VFS connection an administrator hasn't allowed for datasets, or a folder outside the root they gave it
   * (or one that climbs with {@code ..}).
   */
  private void requireFileAccess( String connection, String folder ) {
    VfsDatasetFiles.requireSafeFolder( folder );
    org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed a = org.pentaho.platform.dataaccess.dataset.source
      .FileConnectionAccess.find( sources.fileAccess().get(), connection )
      .orElseThrow( () -> {
        // the same answer as for a VFS connection that isn't shared (CWBA-422): a name nobody may use names nothing
        LOG.info( "The file connection \"" + org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.forLog( connection ) + "\" was refused for "
          + currentUser.get() + ": " + ( pdiConnectionNames().contains( connection ) ? "datasets aren't allowed to use this PDI connection"
          : "there is no such connection" ) );
        return new DatasetApiException( Code.FORBIDDEN, "source.file.remote.connection", org.pentaho.platform.dataaccess.vfs.ConnectionRefusal
          .named( connection ), null, null );
      } );
    if ( !org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.within( a.getRoot(), folder ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.folder", "Datasets may read only "
        + ( a.getRoot() == null || a.getRoot().isBlank() ? "folders of" : "folders under " + a.getRoot() + " in" ) + " \"" + connection
        + "\", without ..", null, null );
    }
  }

  /** Administrators: every VFS connection, whether datasets may use it, and under which folder. */
  public List<java.util.Map<String, Object>> fileConnectionAccess() {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may see which file connections datasets may use" );
    }
    List<org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed> allowed = sources.fileAccess().get();
    List<java.util.Map<String, Object>> out = new ArrayList<>();
    for ( org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.Connection c : sources.remote().connections() ) {
      java.util.Optional<org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed> a =
        org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.find( allowed, c.name );
      java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
      row.put( "name", c.name );
      row.put( "type", c.type );
      row.put( "allowed", a.isPresent() );
      a.map( org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed::getRoot ).filter( r -> !r.isBlank() )
        .ifPresent( r -> row.put( "root", r ) );
      out.add( row );
    }
    return out;
  }

  /** Administrators: the VFS connections datasets may use, each with an optional root folder; the rest are refused. */
  public List<java.util.Map<String, Object>> setFileConnectionAccess(
    List<org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed> allowed ) {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may choose which file connections datasets may use" );
    }
    List<DatasetProblem> problems = new ArrayList<>();
    List<org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed> clean = new ArrayList<>();
    for ( int i = 0; i < allowed.size(); i++ ) {
      org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed a = allowed.get( i );
      if ( a.getName() == null || a.getName().isBlank() ) {
        problems.add( new DatasetProblem( "[" + i + "].name", "is required" ) );
        continue;
      }
      if ( org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.climbs( a.getRoot() ) ) {
        problems.add( new DatasetProblem( "[" + i + "].root", "may not contain .." ) );
        continue;
      }
      String root = org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.normalise( a.getRoot() );
      clean.add( new org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed( a.getName().trim(), root.isEmpty() ? null : root ) );
    }
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(), "The file connections can't be saved: "
        + problems.get( 0 ), problems, null );
    }
    sources.fileAccess().set( clean );
    return fileConnectionAccess();
  }

  /** The VFS connection types this server can create (key and label). */
  public List<org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.Connection> fileConnectionTypes() {
    requireManage();
    return sources.remote().types();
  }

  /**
   * Administrators: creates or replaces a VFS connection through PDI (it is kept where PDI keeps connections, the
   * repository's metastore), tested first unless {@code test} is false. Its settings are never returned.
   */
  public void saveFileConnection( String type, String name, java.util.Map<String, String> properties, boolean test ) {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may create file connections" );
    }
    if ( name == null || !name.trim().matches( "[A-Za-z0-9][A-Za-z0-9 _.-]{0,63}" ) ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "name", "A connection's name is letters, digits, spaces, _ . or -", null, null );
    }
    if ( type == null || type.isBlank() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "type", "Say which kind of connection, such as s3", null, null );
    }
    try {
      sources.remote().save( type.trim(), name.trim(), properties == null ? java.util.Map.of() : properties, test );
    } catch ( java.io.IOException | RuntimeException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "", e.getMessage(), null, e );
    }
  }

  /** Administrators: deletes a VFS connection. */
  public void deleteFileConnection( String name ) {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may delete file connections" );
    }
    try {
      sources.remote().delete( name );
    } catch ( java.io.IOException e ) {
      throw new DatasetApiException( Code.NOT_FOUND, e.getMessage() );
    }
  }

  /** The files a remote dataset would choose from, newest first (the first is what a pull reads). */
  public List<org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.Found> remoteFiles( String connection, String folder, String pattern ) {
    requireManage();
    DatasetDefinition.RemoteSource r = browsed( connection, folder );
    r.setPattern( pattern );
    if ( r.isVfsConnection() ) {
      return vfsFiles().list( r, null, null );
    }
    requireFileAccess( connection, folder );
    try {
      return sources.remote().list( connection, folder == null ? "" : folder, pattern );
    } catch ( java.io.IOException | RuntimeException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", "The folder couldn't be read: " + e.getMessage(), null, e );
    }
  }

  /** The subfolders of a folder of a file connection (CWBA-367), for browsing under its root. */
  public List<String> remoteFolders( String connection, String folder ) {
    requireManage();
    DatasetDefinition.RemoteSource r = browsed( connection, folder );
    if ( r.isVfsConnection() ) {
      return vfsFiles().folders( r );
    }
    requireFileAccess( connection, folder );
    try {
      return sources.remote().folders( connection, folder == null ? "" : folder );
    } catch ( java.io.IOException | RuntimeException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", "The folder couldn't be read: " + e.getMessage(), null, e );
    }
  }

  private VfsDatasetFiles vfsFiles;

  /** A connection named in the editor, before any dataset is saved with it: its kind decided as a save would. */
  private DatasetDefinition.RemoteSource browsed( String connection, String folder ) {
    DatasetDefinition.RemoteSource r = new DatasetDefinition.RemoteSource();
    r.setConnection( connection );
    r.setFolder( folder );
    decideKind( r );
    return r;
  }

  /**
   * Datasets' files in Helix VFS connections, through the platform's service (CWBA-393), which the helix-cloud-storage
   * plugin publishes (CWBA-573). Whether a connection exists at all is read from the connections file here, whoever
   * may use it: for the message and the audit line only.
   */
  VfsDatasetFiles vfsFiles() {
    if ( vfsFiles == null ) {
      vfsFiles = new VfsDatasetFiles( currentUser, sources::vfsService, r -> r.getConnectionId() != null && !r.getConnectionId().isBlank()
        ? sources.vfsConnections().byId( r.getConnectionId() ).isPresent() : sources.vfsConnections().named( r.getConnection() ).isPresent(),
        sources::vfsRefused );
    }
    return vfsFiles;
  }

  /**
   * The secure settings handles granted to other plugins (CWBA-573): files of the administrator-only folder, read and
   * written as the system, sealed with the VFS connections' key. The VFS connections are read once first, so the former
   * connections file is moved over before a plugin gets the handle.
   */
  public org.pentaho.platform.dataaccess.secure.SecureSettingsGrants secureSettings() {
    return new org.pentaho.platform.dataaccess.secure.SecureSettingsGrants(
      new org.pentaho.platform.dataaccess.secure.RepositorySecureFiles(
        () -> org.pentaho.platform.engine.core.system.PentahoSystem.get(
          org.pentaho.platform.api.repository2.unified.IUnifiedRepository.class ) ),
      sources.cloudSecrets(), () -> sources.vfsConnections().get() );
  }

  /**
   * Which datasets read from a VFS connection, and the names of the PDI connections (CWBA-573), for the plugin that
   * manages them.
   */
  public org.pentaho.platform.dataaccess.vfs.VfsConnectionUsageImpl vfsUsage() {
    return new org.pentaho.platform.dataaccess.vfs.VfsConnectionUsageImpl( store::list, this::pdiConnectionNames );
  }

  private org.pentaho.platform.dataaccess.connector.NativeConnectionService nativeConnections;

  /** Who is calling. */
  public String currentUser() {
    return currentUser.get();
  }

  /** Native connector connections (CWBA-717): made by data source managers, used by the people they are shared with. */
  public synchronized org.pentaho.platform.dataaccess.connector.NativeConnectionService nativeConnections() {
    if ( nativeConnections == null ) {
      nativeConnections = new org.pentaho.platform.dataaccess.connector.NativeConnectionService( sources.nativeConnectionStore(),
        sources.cloudSecrets(), sources.nativeConnectors(), sources.mayManageConnections(), currentUser, sources.rolesOf(),
        nativeAdminRole(), sources.nativeAudit(), java.time.Clock.systemUTC() ).withUsage( this::datasetsReading );
    }
    return nativeConnections;
  }

  /** The names of the datasets that read through the connector connection named {@code name} (CWBA-627). */
  private List<String> datasetsReading( String name ) {
    List<String> out = new ArrayList<>();
    for ( StoredDataset s : store.list() ) {
      DatasetDefinition.RemoteSource r = remoteOf( s.getDefinition() );
      if ( r != null && r.readsConnector() && r.getNativeConnection().trim().equalsIgnoreCase( name ) ) {
        out.add( s.getDefinition().getName() );
      }
    }
    return out;
  }

  private static String nativeAdminRole() {
    try {
      return org.pentaho.platform.dataaccess.dataset.SecureFiles.adminRole();
    } catch ( RuntimeException | LinkageError e ) {
      return null; // no platform (tests): only shares grant access
    }
  }

  /** The names of the server's PDI file connections, as they are; none when they can't be listed. */
  private List<String> pdiConnectionNames() {
    try {
      return sources.remote().connections().stream().map( c -> c.name ).collect( Collectors.toList() );
    } catch ( RuntimeException e ) {
      LOG.warn( "PDI's file connections couldn't be listed", e );
      return List.of();
    }
  }

  /**
   * The API connections' names, sorted (CWBA-785): for the console's list of what a dataset author may read from.
   * The same rule as {@link #apiConnections()}, and never a base URL or a header.
   */
  public List<String> apiConnectionNames() {
    requireManage();
    return sources.apiConnections().get().stream().map( org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection::getName )
      .sorted( String.CASE_INSENSITIVE_ORDER ).collect( Collectors.toList() );
  }

  /** The named API connections, as anyone who manages datasets sees them: names, addresses and header names. */
  public List<org.pentaho.platform.dataaccess.dataset.source.ApiConnections.View> apiConnections() {
    requireManage();
    return sources.apiConnections().get().stream().map( org.pentaho.platform.dataaccess.dataset.source.ApiConnections.View::new )
      .collect( Collectors.toList() );
  }

  /**
   * Administrators: replaces the API connections. A header sent without a value (null) keeps the value saved for that
   * connection and header, so secrets need not be sent again.
   */
  public List<org.pentaho.platform.dataaccess.dataset.source.ApiConnections.View> setApiConnections(
    List<org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection> incoming ) {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may change the API connections" );
    }
    java.util.Map<String, org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection> saved = new java.util.HashMap<>();
    sources.apiConnections().get().forEach( c -> saved.put( c.getName(), c ) );
    java.util.Set<String> names = new java.util.HashSet<>();
    List<DatasetProblem> problems = new ArrayList<>();
    for ( int i = 0; i < incoming.size(); i++ ) {
      org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection c = incoming.get( i );
      String at = "[" + i + "]";
      if ( c.getName() == null || !c.getName().trim().matches( "[A-Za-z0-9][A-Za-z0-9 _.-]{0,63}" ) ) {
        problems.add( new DatasetProblem( at + ".name", "must be letters, digits, spaces, _ . or -" ) );
      } else if ( !names.add( c.getName().trim().toLowerCase( Locale.ROOT ) ) ) {
        problems.add( new DatasetProblem( at + ".name", "is used twice" ) );
      }
      if ( c.getBaseUrl() == null || !c.getBaseUrl().trim().matches( "(?i)https?://[^/\\s]+(/\\S*)?" ) ) {
        problems.add( new DatasetProblem( at + ".baseUrl", "must be an http(s) address" ) );
      }
      org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection was = c.getName() == null ? null : saved.get( c.getName() );
      java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
      c.getHeaders().forEach( ( k, v ) -> headers.put( k, v != null ? v : was == null ? null : was.getHeaders().get( k ) ) );
      headers.forEach( ( k, v ) -> {
        if ( v == null ) {
          problems.add( new DatasetProblem( at + ".headers." + k, "needs a value" ) );
        }
      } );
      c.setHeaders( headers );
      if ( c.getName() != null ) {
        c.setName( c.getName().trim() );
      }
    }
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(), "The API connections can't be saved: "
        + problems.get( 0 ), problems, null );
    }
    sources.apiConnections().set( incoming );
    return apiConnections();
  }

  /**
   * Fetches a remote file dataset's file now (CWBA-77): the newest file matching its pattern in its folder, or what its
   * URL answers on its API connection. It is stored as an upload would be and becomes the dataset's file; the version
   * changes. Load it afterwards. With {@code onlyNew}, a file no newer than the last one fetched is left alone.
   */
  public Pulled pull( String id, String expectedVersion, boolean onlyNew ) {
    requireManage();
    requireValidId( id, "" );
    requireVersion( expectedVersion );
    StoredDataset current = writable( id );
    if ( !current.getVersion().equals( expectedVersion ) ) {
      throw new DatasetApiException( Code.STALE_VERSION, "The dataset changed since it was read; read it again before fetching its file" );
    }
    DatasetDefinition d = json.read( json.write( current.getDefinition() ) );
    FileSource file = d.getSource() == null || d.getSource().getType() != SourceType.FILE ? null : d.getSource().getFile();
    if ( file == null || file.getRemote() == null ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "source.file.remote", "This dataset's file isn't fetched from anywhere", null, null );
    }
    List<DatasetProblem> problems = validator.validate( d ).stream().filter( p -> p.getPath().startsWith( "source.file.remote" ) )
      .collect( Collectors.toList() );
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(), "The file can't be fetched: " + problems.get( 0 ),
        problems, null );
    }
    DatasetDefinition.RemoteSource r = file.getRemote();
    if ( r.isLive() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "source.file.remote.dataServiceConnection", LIVE_NOT_LOADED, null, null );
    }
    DatasetFiles files = sources.files();
    String stored;
    String name;
    DatasetDefinition.RemoteFile meta;
    String now = java.time.Instant.now().toString();
    try {
      if ( r.getTransformation() != null && !r.getTransformation().isBlank() ) {
        // A PDI transformation (CWBA-78): run now, its step's rows written as CSV, its log kept.
        String ktrPath = r.getTransformation().trim();
        requireTrustedTransformation( r );
        byte[] ktr = sources.repositoryFiles().read( ktrPath );
        requireNoCodeSteps( ktrPath, ktr );
        java.nio.file.Path tmp = java.nio.file.Files.createTempFile( "dataset-run-", ".csv" );
        try {
          org.pentaho.platform.dataaccess.dataset.source.TransformationRunner.Result res;
          try ( java.io.OutputStream out = java.nio.file.Files.newOutputStream( tmp ) ) {
            res = sources.transformations().run( ktr, r.getStep(), r.getParameters(), out );
          }
          RunLogs.RunLog log = new RunLogs.RunLog();
          log.id = java.util.UUID.randomUUID().toString();
          log.at = now;
          log.transformation = ktrPath;
          log.ok = res.ok;
          log.rows = res.rows;
          log.log = res.log;
          try {
            sources.runLogs().add( id, log );
          } catch ( RuntimeException e ) {
            LOG.warn( "The run log of dataset " + id + " couldn't be kept", e );
          }
          if ( !res.ok ) {
            throw new RunFailed( "The transformation " + ktrPath + " failed: " + res.error + lastLines( res.log ), log.id );
          }
          String base = ktrPath.substring( ktrPath.lastIndexOf( '/' ) + 1 ).replaceAll( "(?i)\\.ktr$", "" );
          name = base + ".csv";
          meta = new DatasetDefinition.RemoteFile( ktrPath, now, java.nio.file.Files.size( tmp ), now );
          meta.setRows( res.rows );
          meta.setRunLog( log.id );
          try ( java.io.InputStream in = java.nio.file.Files.newInputStream( tmp ) ) {
            stored = files.store( id, name, in );
          }
          // Written by the runner: a header, commas, double quotes.
          file.setHeaderRow( true );
          file.setDelimiter( "," );
          file.setEnclosure( "\"" );
          file.setEncoding( "UTF-8" );
        } finally {
          java.nio.file.Files.deleteIfExists( tmp );
        }
      } else if ( r.readsConnector() ) {
        // A native connector connection (CWBA-627): checked for the caller, read as the dataset's owner, written as CSV.
        java.nio.file.Path tmp = java.nio.file.Files.createTempFile( "dataset-connector-", ".csv" );
        try {
          long rows;
          try ( java.io.OutputStream out = java.nio.file.Files.newOutputStream( tmp ) ) {
            rows = nativeReader().load( r, current.getDefinition().getOwner(), d.getName(), out, files.getMaxBytes() );
          }
          String table = r.getNativeTable().getName();
          name = table.replaceAll( "[^A-Za-z0-9_.-]", "_" ) + ".csv";
          String label = String.join( ".", r.getNativeTable().getNamespace() );
          meta = new DatasetDefinition.RemoteFile( r.getNativeConnection() + ": " + ( label.isEmpty() ? "" : label + "." ) + table, now,
            java.nio.file.Files.size( tmp ), now );
          meta.setRows( rows );
          try ( java.io.InputStream in = java.nio.file.Files.newInputStream( tmp ) ) {
            stored = files.store( id, name, in );
          }
          file.setHeaderRow( true );
          file.setDelimiter( "," );
          file.setEnclosure( "\"" );
          file.setEncoding( "UTF-8" );
        } finally {
          java.nio.file.Files.deleteIfExists( tmp );
        }
      } else if ( r.getConnection() != null && !r.getConnection().isBlank() ) {
        // A Helix VFS connection (CWBA-393) is read through the platform's service, checked for the caller and the
        // dataset's owner every time; a PDI connection needs an administrator's allowance for datasets.
        boolean vfs = kindOf( r ).isVfsConnection();
        String owner = current.getDefinition().getOwner();
        if ( !vfs ) {
          requireFileAccess( r.getConnection(), r.getFolder() );
        }
        List<org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.Found> found = vfs
          ? vfsFiles().list( r, owner, d.getName() )
          : sources.remote().list( r.getConnection(), r.getFolder() == null ? "" : r.getFolder(), r.getPattern() );
        if ( found.isEmpty() ) {
          throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", "No file in " + ( r.getFolder() == null || r.getFolder().isEmpty() ? "the connection's root" : r.getFolder() ) + ( r.getPattern() == null
            ? "" : " matches " + r.getPattern() ), null, null );
        }
        org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.Found newest = found.get( 0 );
        meta = new DatasetDefinition.RemoteFile( newest.name, newest.modified.toString(), newest.size, now );
        DatasetDefinition.RemoteFile last = r.getLastFile();
        if ( onlyNew && last != null && newest.name.equals( last.getName() ) && newest.modified.toString().equals( last.getModified() )
          && file.getPath() != null && !file.getPath().isBlank() ) {
          return new Pulled( current, last, true );
        }
        name = newest.name;
        if ( newest.size > files.getMaxBytes() ) {
          throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", newest.name + " is larger than "
            + files.getMaxBytes() / ( 1024 * 1024 ) + " MB, the most this server accepts", null, null );
        }
        try ( java.io.InputStream in = vfs ? vfsFiles().open( r, newest.name, owner, d.getName() )
          : sources.remote().open( r.getConnection(), r.getFolder() == null ? "" : r.getFolder(), newest.name ) ) {
          stored = files.store( id, name, in );
        }
      } else {
        org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection c = sources.apiConnections().get().stream()
          .filter( x -> x.getName().equals( r.getApiConnection() ) ).findFirst()
          .orElseThrow( () -> new DatasetApiException( Code.VALIDATION_FAILED, "source.file.remote.apiConnection",
            "No API connection is named \"" + r.getApiConnection() + "\"", null, null ) );
        org.pentaho.platform.dataaccess.dataset.source.ApiConnections.Fetched got =
          org.pentaho.platform.dataaccess.dataset.source.ApiConnections.get( c, r.getUrl(), files.getMaxBytes() );
        name = got.name;
        meta = new DatasetDefinition.RemoteFile( r.getUrl(), now, (long) got.body.length, now );
        stored = files.store( id, name, new java.io.ByteArrayInputStream( got.body ) );
      }
    } catch ( java.io.IOException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", "The file couldn't be fetched: " + e.getMessage(), null, e );
    }
    String previous = file.getPath();
    file.setPath( stored );
    file.setOriginalName( displayName( name ) );
    DatasetDefinition.FileFormat format = formatOf( stored );
    if ( file.getFormat() != format ) {
      file.setSheet( null );
      file.setStartRow( 0 );
    }
    file.setFormat( format );
    r.setLastFile( meta );
    StoredDataset updated;
    try {
      updated = store.update( d, expectedVersion );
    } catch ( RuntimeException e ) {
      files.delete( stored );
      throw e;
    }
    if ( previous != null && !previous.equals( stored ) && DatasetFiles.isStored( previous ) ) {
      files.delete( previous );
    }
    return new Pulled( updated, meta, false );
  }

  // ------------------------------------------------------------------------------------------------
  // Lineage (CWBA-80)

  /** What feeds a dataset. */
  @com.fasterxml.jackson.annotation.JsonInclude( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY )
  public static final class Upstream {
    public SourceType type;
    public String connection;
    public List<String> tables;
    public String sql;
    /** A file dataset: the uploaded file's name, and the table it is loaded into. */
    public String file;
    public String stagingTable;
    /** Its scheduled reload (cron), if any. */
    public String schedule;
    /** The Data Source Wizard source it was upgraded from. */
    public String upgradedFrom;
  }

  /** A dataset's lineage: what feeds it, and the reports that use what it published. */
  @com.fasterxml.jackson.annotation.JsonInclude( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL )
  @com.fasterxml.jackson.annotation.JsonPropertyOrder( { "upstream", "published", "domainId", "catalogName", "domainDetached",
    "catalogDetached", "downstream", "hidden", "scannedAt", "scanned", "scanMillis" } )
  public static final class LineageView {
    public Upstream upstream;
    public boolean published;
    public String domainId;
    public String catalogName;
    /** When the domain or the catalog was made independent of the dataset (CWBA-348): it is no longer published from it. */
    public DatasetDefinition.Detached domainDetached;
    public DatasetDefinition.Detached catalogDetached;
    public List<org.pentaho.platform.dataaccess.dataset.lineage.Lineage.Report> downstream;
    /** Reports the caller may not open that use it too: counted, not named. */
    public int hidden;
    public String scannedAt;
    public Integer scanned;
    public Long scanMillis;
  }

  private static final class Downstream {
    final List<org.pentaho.platform.dataaccess.dataset.lineage.Lineage.Report> reports;
    final int hidden;

    Downstream( List<org.pentaho.platform.dataaccess.dataset.lineage.Lineage.Report> reports, int hidden ) {
      this.reports = reports;
      this.hidden = hidden;
    }
  }

  /** The reports using what the dataset published that the caller may open, and how many others. */
  private Downstream downstream( DatasetDefinition d ) {
    if ( !PublishedIds.published( d ) ) {
      return new Downstream( List.of(), 0 );
    }
    PublishedIds ids = PublishedIds.of( d );
    org.pentaho.platform.dataaccess.dataset.lineage.Lineage lineage = sources.lineage();
    List<org.pentaho.platform.dataaccess.dataset.lineage.Lineage.Report> visible = new ArrayList<>();
    int hidden = 0;
    for ( org.pentaho.platform.dataaccess.dataset.lineage.Lineage.Report r : lineage.downstream( ids.getDomainId(), ids.getCatalogName() ) ) {
      if ( lineage.visible( r.getPath() ) ) {
        visible.add( r );
      } else {
        hidden++;
      }
    }
    return new Downstream( visible, hidden );
  }

  /** How long a delete waits for the lineage scan of changed reports. */
  static final java.time.Duration DELETE_SCAN_BUDGET = java.time.Duration.ofSeconds( 5 );

  private void refreshLineageQuietly() {
    refreshLineageQuietly( null );
  }

  private org.pentaho.platform.dataaccess.dataset.lineage.LineageIndex refreshLineageQuietly( java.time.Duration budget ) {
    try {
      return sources.lineage().refresh( budget );
    } catch ( RuntimeException e ) {
      LOG.warn( "The lineage scan failed; what reports use is as of the last scan", e );
      return null;
    }
  }

  /**
   * What feeds the dataset and which reports use it (CWBA-80). From the lineage index (scanned nightly); with
   * {@code refresh}, the repository is scanned for changes first.
   */
  public LineageView lineage( String id, boolean refresh ) {
    requireView();
    requireValidId( id, "" );
    DatasetDefinition d = readable( id ).getDefinition();
    if ( refresh ) {
      refreshLineageQuietly();
    }
    LineageView v = new LineageView();
    Upstream u = new Upstream();
    if ( d.getSource() != null ) {
      u.type = d.getSource().getType();
      u.connection = d.getSource().getConnection();
      u.tables = d.getSource().getTables() == null || d.getSource().getTables().isEmpty() ? null : d.getSource().getTables();
      u.sql = d.getSource().getSql();
      if ( d.getSource().getFile() != null ) {
        u.file = d.getSource().getFile().getOriginalName() != null ? d.getSource().getFile().getOriginalName() : d.getSource().getFile().getPath();
        u.stagingTable = d.getSource().getFile().getStagingTable();
      }
    }
    try {
      sources.schedules().get( id ).ifPresent( sch -> u.schedule = sch.getCron() );
    } catch ( RuntimeException e ) {
      // No scheduler: no schedule shown.
    }
    if ( d.getLegacy() != null ) {
      u.upgradedFrom = d.getLegacy().getUpgradedFrom();
    }
    v.upstream = u;
    v.published = PublishedIds.published( d );
    if ( v.published ) {
      PublishedIds ids = PublishedIds.of( d );
      v.domainId = ids.getDomainId();
      v.catalogName = ids.getCatalogName();
      v.domainDetached = d.getLegacy().getDomainDetached();
      v.catalogDetached = d.getLegacy().getCatalogDetached();
    }
    Downstream used = downstream( d );
    v.downstream = used.reports;
    v.hidden = used.hidden;
    org.pentaho.platform.dataaccess.dataset.lineage.LineageIndex index = sources.lineage().index();
    v.scannedAt = index.getScannedAt();
    if ( index.getScannedAt() != null ) {
      v.scanned = index.getScanned();
      v.scanMillis = index.getScanMillis();
    }
    return v;
  }

  /** Scans the repository's reports for changes now; for those who manage datasets. */
  public org.pentaho.platform.dataaccess.dataset.lineage.LineageIndex scanLineage() {
    requireManage();
    org.pentaho.platform.dataaccess.dataset.lineage.LineageIndex index = sources.lineage().refresh();
    // The summary, not every file.
    index.setFiles( java.util.Map.of() );
    index.setSeen( java.util.Map.of() );
    return index;
  }

  /** A report an edit breaks, and the names it reads that the edit removes. */
  @com.fasterxml.jackson.annotation.JsonInclude( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL )
  @com.fasterxml.jackson.annotation.JsonPropertyOrder( { "path", "title", "type", "via", "missing" } )
  public static final class Affected {
    public String path;
    public String title;
    public String type;
    public String via;
    public List<String> missing;
  }

  /** What publishing a changed definition would break. */
  @com.fasterxml.jackson.annotation.JsonPropertyOrder( { "removed", "affected", "hidden" } )
  public static final class Impact {
    /** Names reports could use that publishing the change would remove. */
    public List<String> removed = new ArrayList<>();
    public List<Affected> affected = new ArrayList<>();
    /** Reports the caller may not open that it breaks too. */
    public int hidden;
  }

  /**
   * Which reports publishing {@code draft} would break (CWBA-80): the names they read (logical columns, cube members)
   * that the published version has and the draft doesn't. Empty for a dataset never published.
   */
  public Impact impact( String id, DatasetDefinition draft ) {
    requireManage();
    requireValidId( id, "" );
    DatasetDefinition stored = writable( id ).getDefinition();
    Impact impact = new Impact();
    if ( !PublishedIds.published( stored ) ) {
      return impact;
    }
    // What reports read now: the last published version (or the stored definition, published before versions were kept).
    DatasetDefinition published = stored;
    List<DatasetVersion> versions = sources.versions().list( id );
    if ( !versions.isEmpty() && versions.get( versions.size() - 1 ).getDefinition() != null ) {
      published = json.read( versions.get( versions.size() - 1 ).getDefinition().toString() );
      published.setLegacy( stored.getLegacy() );
    }
    DatasetDefinition next = json.read( json.write( draft ) );
    next.setLegacy( stored.getLegacy() );
    List<DatasetProblem> problems = validator.validate( next );
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(), "The change can't be checked: " + problems.get( 0 ),
        problems, null );
    }
    java.util.Set<String> before = fields( published );
    java.util.Set<String> after = fields( next );
    java.util.Set<String> removed = new java.util.TreeSet<>( before );
    removed.removeAll( after );
    impact.removed.addAll( removed );
    if ( removed.isEmpty() ) {
      return impact;
    }
    Downstream used = downstream( stored );
    java.util.Map<String, Affected> byPath = new java.util.LinkedHashMap<>();
    for ( org.pentaho.platform.dataaccess.dataset.lineage.Lineage.Report r : used.reports ) {
      if ( r.getVia() != null ) {
        continue;
      }
      List<String> missing = new ArrayList<>();
      for ( org.pentaho.platform.dataaccess.dataset.lineage.ReportReference ref : r.getReferences() ) {
        ref.getFields().stream().filter( removed::contains ).forEach( missing::add );
        // A cube the change no longer publishes: every Analyzer view on it breaks.
        if ( ref.getKind() == org.pentaho.platform.dataaccess.dataset.lineage.ReportReference.Kind.CATALOG && ref.getFields().isEmpty()
          && after.stream().noneMatch( f -> f.startsWith( "[" ) ) && before.stream().anyMatch( f -> f.startsWith( "[" ) ) ) {
          missing.add( "the cube " + PublishedIds.of( stored ).getCatalogName() );
        }
      }
      if ( !missing.isEmpty() ) {
        Affected a = new Affected();
        a.path = r.getPath();
        a.title = r.getTitle();
        a.type = r.getType();
        a.missing = missing;
        byPath.put( r.getPath(), a );
      }
    }
    // Dashboards that show a broken report break with it.
    for ( org.pentaho.platform.dataaccess.dataset.lineage.Lineage.Report r : used.reports ) {
      if ( r.getVia() != null && byPath.containsKey( r.getVia() ) ) {
        Affected a = new Affected();
        a.path = r.getPath();
        a.title = r.getTitle();
        a.type = r.getType();
        a.via = r.getVia();
        a.missing = byPath.get( r.getVia() ).missing;
        byPath.put( r.getPath(), a );
      }
    }
    impact.affected.addAll( byPath.values() );
    impact.hidden = used.hidden;
    return impact;
  }

  /** The names a definition publishes for reports to read. */
  private java.util.Set<String> fields( DatasetDefinition d ) {
    ModelPublisher publisher = sources.publisher();
    String connection = d.getSource().getConnection();
    PhysicalSource source = physical( d, connection, publisher );
    return org.pentaho.platform.dataaccess.dataset.lineage.PublishedFields.of( generator.generate( d, source, PublishedIds.of( d ) ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Modeling assistant (CWBA-79)

  /**
   * The assistant's settings as anyone who may see datasets sees them, so the console knows: whether it is on, and the
   * shared AI provider and model (CWBA-968), never an address or a key.
   */
  public org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.View assistantSettings() {
    requireView();
    return new org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.View( sources.assistant().get(), sources.ai().current() );
  }

  /** Why a change to Datasets' own settings that names a provider, model or key is refused. */
  public static final String SHARED_PROVIDER = "The AI provider, model and key are set for all assistants in the Console, under "
    + "Administration, AI providers.";

  /**
   * Administrators: turns the modeling assistant on or off. Its provider, model and key are the shared ones (CWBA-968);
   * those saved here before are left as they were, for going back to an earlier version.
   */
  public org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.View setAssistantEnabled( boolean enabled ) {
    requireAdminister( "Only administrators may turn the modeling assistant on or off" );
    org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings own = sources.assistant().get();
    own.setEnabled( enabled );
    sources.assistant().set( own );
    LOG.info( "Modeling assistant turned " + ( enabled ? "on" : "off" ) + " by " + currentUser.get() );
    return new org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.View( sources.assistant().get(), sources.ai().current() );
  }

  /** Administrators: the AI provider of all assistants (CWBA-969), without its keys. */
  public java.util.Map<String, Object> aiProviders() {
    requireAdminister( "Only administrators may see the AI provider setting" );
    return sources.ai().view();
  }

  /** Administrators: changes the AI provider of all assistants; a key left out is kept while the provider stays. */
  public java.util.Map<String, Object> setAiProviders( com.fasterxml.jackson.databind.JsonNode change ) {
    requireAdminister( "Only administrators may change the AI provider" );
    try {
      return sources.ai().save( change, currentUser.get() );
    } catch ( IllegalArgumentException e ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, e.getMessage() );
    } catch ( DatasetApiException e ) {
      throw e;
    } catch ( Exception e ) {
      LOG.warn( "The AI provider setting couldn't be saved: " + e.getMessage() );
      throw new IllegalStateException( "The AI provider setting couldn't be saved; the server's log says why" );
    }
  }

  /**
   * Administrators: tries the AI provider as entered (not saved; a key left out is the saved one) with one small call.
   * Saves nothing; the provider's words come back when it fails, never a key.
   */
  public org.pentaho.platform.dataaccess.dataset.ai.AiProviders.Test testAiProviders( com.fasterxml.jackson.databind.JsonNode change ) {
    requireAdminister( "Only administrators may test the AI provider" );
    return sources.ai().test( change, currentUser.get() );
  }

  private void requireAdminister( String message ) {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, message );
    }
  }

  /** What the assistant proposes for a dataset; nothing is applied. */
  @com.fasterxml.jackson.annotation.JsonInclude( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL )
  @com.fasterxml.jackson.annotation.JsonPropertyOrder( { "provider", "sentData", "explanation", "suggestions", "warnings" } )
  public static final class Suggestions {
    private final org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Provider provider;
    private final boolean sentData;
    private final String explanation;
    private final List<org.pentaho.platform.dataaccess.dataset.assistant.Suggestion> suggestions;
    private final List<String> warnings;

    Suggestions( org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Provider provider, boolean sentData, String explanation,
                 List<org.pentaho.platform.dataaccess.dataset.assistant.Suggestion> suggestions, List<String> warnings ) {
      this.provider = provider;
      this.sentData = sentData;
      this.explanation = explanation;
      this.suggestions = suggestions;
      this.warnings = warnings;
    }

    /** Which model described the dataset; NONE for the rules alone. */
    public org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Provider getProvider() {
      return provider;
    }

    /** Whether anything about the dataset was sent outside the server (to Claude). */
    public boolean isSentData() {
      return sentData;
    }

    public String getExplanation() {
      return explanation;
    }

    public List<org.pentaho.platform.dataaccess.dataset.assistant.Suggestion> getSuggestions() {
      return suggestions;
    }

    public List<String> getWarnings() {
      return warnings;
    }
  }

  /**
   * The modeling assistant's suggestions for a dataset (or the editor's unsaved {@code draft}), CWBA-79: field types,
   * measures, time and place hierarchies, categories and joins from rules on the server; and, when an administrator
   * configured a language model, business descriptions and an explanation. The model gets only column names, labels,
   * types, simple statistics and a few values the caller may see (row security applies). For those who may change the
   * dataset; refused (404) when the assistant is turned off.
   */
  public Suggestions suggestions( String id, DatasetDefinition draft ) {
    return suggestions( id, draft, null );
  }

  /** As {@link #suggestions(String, DatasetDefinition)}, with example values from this session's draft table (CWBA-828). */
  public Suggestions suggestions( String id, DatasetDefinition draft, String session ) {
    DRAFT_SESSION.set( session );
    try {
      return suggestionsOf( id, draft, session );
    } finally {
      DRAFT_SESSION.remove();
    }
  }

  private Suggestions suggestionsOf( String id, DatasetDefinition draft, String session ) {
    org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings settings = sources.assistant().get();
    if ( !settings.isEnabled() ) {
      throw new DatasetApiException( Code.NOT_FOUND, "The modeling assistant is turned off" );
    }
    requireManage();
    requireValidId( id, "" );
    DatasetDefinition stored = writable( id ).getDefinition();
    DatasetDefinition d = draft == null ? json.read( json.write( stored ) ) : draft;
    List<String> warnings = new ArrayList<>();

    // What the values look like: each source column's profile (types, distinct values).
    java.util.Map<String, org.pentaho.platform.dataaccess.dataset.source.ColumnProfiler.ColumnProfile> profiles = new java.util.HashMap<>();
    try {
      if ( d.getSource() != null && validator.validate( d ).stream().noneMatch( p -> p.getPath().startsWith( "source" ) ) ) {
        List<String> tables = d.getSource().getType() == SourceType.TABLES && d.getSource().getTables().size() > 1
          ? d.getSource().getTables() : java.util.Collections.singletonList( null );
        java.util.Map<String, DatasetDefinition.Column> bySource = new java.util.HashMap<>();
        d.getColumns().forEach( c -> bySource.put( ( c.getTable() == null ? "" : c.getTable() ) + "\u0000"
          + ( c.getSourceName() == null ? c.getName() : c.getSourceName() ), c ) );
        requireLiveRunnable( d );
        for ( String table : tables ) {
          for ( org.pentaho.platform.dataaccess.dataset.source.ColumnProfiler.ColumnProfile p
            : sources.forSource( DataServices.readable( d.getSource() ) ).profile( DataServices.readable( d.getSource() ), 1000, table ).getColumns() ) {
            DatasetDefinition.Column c = bySource.get( ( table == null ? "" : table ) + "\u0000" + p.getName() );
            if ( c == null && table == null ) {
              c = bySource.get( ( p.getTable() == null ? "" : p.getTable() ) + "\u0000" + p.getName() );
            }
            if ( c != null ) {
              profiles.put( c.getName(), p );
            }
          }
        }
      }
    } catch ( RuntimeException e ) {
      LOG.info( "Dataset " + id + " couldn't be profiled for suggestions: " + e.getMessage() );
      warnings.add( "The source couldn't be read, so field types weren't checked" );
    }
    useDraftTable( id, d, session ); // CWBA-828: example values before the file is loaded
    List<org.pentaho.platform.dataaccess.dataset.source.JoinSuggestion> joins;
    try {
      joins = joinSuggestions( d );
    } catch ( RuntimeException e ) {
      joins = List.of();
    }
    List<org.pentaho.platform.dataaccess.dataset.assistant.Suggestion> out =
      new ArrayList<>( org.pentaho.platform.dataaccess.dataset.assistant.RuleSuggester.suggest( d, profiles, joins ) );

    // Business words, from the language model an administrator chose.
    String explanation = null;
    boolean sent = false;
    org.pentaho.studio.common.ai.AiSettings ai = sources.ai().current();
    org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Provider provider =
      org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Provider.of( ai );
    org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel model = sources.model( ai );
    if ( model == null && ai.provider() != null ) {
      warnings.add( "The AI provider isn't set up completely (" + String.join( ", ", ai.missing() ) + " missing): descriptions weren't suggested" );
    }
    if ( model != null ) {
      try {
        sent = provider.sendsData();
        org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.Output described = model.describe( facts( d, profiles, out ) );
        explanation = described.explanation();
        out.addAll( descriptions( d, described ) );
      } catch ( RuntimeException e ) {
        // the text only: the exception and its causes can quote the key or its header (CWBA-811)
        String error = org.pentaho.platform.dataaccess.dataset.ai.AiProviders.withoutSecrets(
          org.pentaho.platform.dataaccess.dataset.assistant.Models.safeMessage( e, ai.apiKey() ), ai );
        LOG.warn( "The modeling assistant's language model failed for dataset " + id + ": " + error );
        warnings.add( "The language model couldn't describe the dataset: " + error );
      }
    }
    return new Suggestions( model == null ? org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings.Provider.NONE
      : provider, sent, explanation, out, warnings );
  }

  /**
   * What the model is told: names, labels, types, the profile's statistics, and up to three values per column that the
   * caller may see (from a preview under row security), never more.
   */
  private org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.Input facts( DatasetDefinition d,
    java.util.Map<String, org.pentaho.platform.dataaccess.dataset.source.ColumnProfiler.ColumnProfile> profiles,
    List<org.pentaho.platform.dataaccess.dataset.assistant.Suggestion> suggested ) {
    java.util.Map<String, List<String>> examples = examples( d );
    List<org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.ColumnFacts> columns = new ArrayList<>();
    for ( DatasetDefinition.Column c : d.getColumns() ) {
      if ( c == null || c.isHidden() ) {
        continue;
      }
      org.pentaho.platform.dataaccess.dataset.source.ColumnProfiler.ColumnProfile p = profiles.get( c.getName() );
      // Only what row security lets the caller see: statistics come from the raw source, so they go only when unsecured.
      boolean raw = !org.pentaho.platform.dataaccess.dataset.model.RowSecurity.secured( d );
      columns.add( new org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.ColumnFacts( c.getName(), c.getLabel(),
        c.getType() == null ? null : c.getType().name(), c.getTable(), p == null || !raw ? null : p.getDistinct(),
        p == null || !raw ? null : p.getEmpty(), p == null || !raw ? null : p.getMin(), p == null || !raw ? null : p.getMax(),
        examples.getOrDefault( c.getName(), List.of() ) ) );
    }
    List<String> measures = new ArrayList<>();
    List<String> dimensions = new ArrayList<>();
    if ( d.getModel() != null ) {
      d.getModel().getMeasures().forEach( m -> measures.add( m.getName() ) );
      d.getModel().getDimensions().forEach( m -> dimensions.add( m.getName() ) );
    }
    for ( org.pentaho.platform.dataaccess.dataset.assistant.Suggestion s : suggested ) {
      if ( s.getKind() == org.pentaho.platform.dataaccess.dataset.assistant.Suggestion.Kind.MEASURE ) {
        measures.add( s.getChange().path( "measure" ).path( "name" ).asText() );
      } else if ( s.getKind() == org.pentaho.platform.dataaccess.dataset.assistant.Suggestion.Kind.HIERARCHY ) {
        dimensions.add( s.getChange().path( "dimension" ).path( "name" ).asText() );
      }
    }
    return new org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.Input( d.getName(), d.getDescription(), columns, measures,
      dimensions );
  }

  /** Up to three distinct values of each kept column, as a preview shows them to the caller (row security applies). */
  private java.util.Map<String, List<String>> examples( DatasetDefinition d ) {
    java.util.Map<String, List<String>> out = new java.util.HashMap<>();
    try {
      if ( !validator.validate( d ).isEmpty() || d.getSource().getConnection() == null || sources.connections() == null ) {
        return out;
      }
      List<String> fields = new ArrayList<>();
      for ( DatasetDefinition.Column c : d.getColumns() ) {
        if ( c != null && !c.isHidden() && fields.size() < 20 ) {
          fields.add( c.getName() );
        }
      }
      org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request r = new org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request();
      r.setFields( fields );
      r.setMeasures( List.of() );
      r.setLimit( 20 );
      ModelPublisher publisher = sources.publisher();
      PhysicalSource source = physical( d, d.getSource().getConnection(), publisher );
      DatasetModelGenerator.Generated g = generator.generate( d, source, PublishedIds.of( d ) );
      Viewer viewer = permissions.viewer();
      org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Result rows = org.pentaho.platform.dataaccess.dataset.model.DatasetPreview
        .run( d, source, g, sources.connections(), r, System.nanoTime(), null, viewer.getUser(), viewer.getRoles(), viewer.getAttributes() );
      for ( int i = 0; i < rows.getColumns().size(); i++ ) {
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for ( List<Object> row : rows.getRows() ) {
          if ( row.get( i ) != null && seen.size() < 3 ) {
            String v = String.valueOf( row.get( i ) ).trim();
            seen.add( v.length() > 60 ? v.substring( 0, 60 ) : v );
          }
        }
        out.put( rows.getColumns().get( i ).getName(), new ArrayList<>( seen ) );
      }
    } catch ( RuntimeException e ) {
      LOG.info( "No example values for dataset " + d.getId() + ": " + e.getMessage() );
    }
    return out;
  }

  /** The model's descriptions as suggestions, for columns and measures that have none yet. */
  private static List<org.pentaho.platform.dataaccess.dataset.assistant.Suggestion> descriptions( DatasetDefinition d,
    org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.Output described ) {
    List<org.pentaho.platform.dataaccess.dataset.assistant.Suggestion> out = new ArrayList<>();
    com.fasterxml.jackson.databind.ObjectMapper m = new com.fasterxml.jackson.databind.ObjectMapper();
    java.util.Map<String, DatasetDefinition.Column> columns = new java.util.HashMap<>();
    d.getColumns().forEach( c -> columns.put( c.getName(), c ) );
    for ( org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.Described x
      : described.columns() == null ? List.<org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.Described>of() : described.columns() ) {
      DatasetDefinition.Column c = x.name() == null ? null : columns.get( x.name() );
      if ( c != null && ( c.getDescription() == null || c.getDescription().isBlank() ) && x.description() != null && !x.description().isBlank() ) {
        out.add( new org.pentaho.platform.dataaccess.dataset.assistant.Suggestion( org.pentaho.platform.dataaccess.dataset.assistant.Suggestion.Kind.DESCRIPTION,
          org.pentaho.platform.dataaccess.dataset.assistant.Suggestion.Source.MODEL, "column:" + c.getName(), "Describe " + c.getName(),
          x.description().trim(), m.createObjectNode().put( "column", c.getName() ).put( "description", x.description().trim() ) ) );
      }
    }
    java.util.Set<String> measured = new java.util.HashSet<>();
    if ( d.getModel() != null ) {
      d.getModel().getMeasures().stream().filter( mm -> mm.getDescription() != null && !mm.getDescription().isBlank() )
        .forEach( mm -> measured.add( mm.getName() ) );
    }
    for ( org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.Described x
      : described.measures() == null ? List.<org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel.Described>of() : described.measures() ) {
      if ( x.name() != null && !measured.contains( x.name() ) && x.description() != null && !x.description().isBlank() ) {
        out.add( new org.pentaho.platform.dataaccess.dataset.assistant.Suggestion( org.pentaho.platform.dataaccess.dataset.assistant.Suggestion.Kind.DESCRIPTION,
          org.pentaho.platform.dataaccess.dataset.assistant.Suggestion.Source.MODEL, "measure:" + x.name(), "Describe measure " + x.name(),
          x.description().trim(), m.createObjectNode().put( "measure", x.name() ).put( "description", x.description().trim() ) ) );
      }
    }
    return out;
  }

  // ------------------------------------------------------------------------------------------------
  // Model as code (CWBA-81)

  /**
   * The dataset as files to review and promote (a zip; see {@link DatasetPackage}): its definition without what
   * belongs to this server, its versions, and the domain and Mondrian schema publishing generates now (left out when
   * they can't be generated, such as for a file not loaded yet).
   */
  public byte[] export( String id ) {
    requireView();
    DatasetDefinition stored = readable( id ).getDefinition();
    DatasetDefinition portable = DatasetPackage.portable( stored, json );
    java.util.Map<String, String> generated = new java.util.LinkedHashMap<>();
    try {
      DatasetDefinition d = json.read( json.write( stored ) );
      if ( validator.validate( d ).isEmpty() && d.getSource().getConnection() != null && sources.canPublish() ) {
        ModelPublisher publisher = sources.publisher();
        PhysicalSource source = physical( d, d.getSource().getConnection(), publisher );
        PublishedIds ids = PublishedIds.of( d );
        DatasetModelGenerator.Generated g = generator.generate( d, source, ids, reportAccess( d ) );
        generated.put( ids.getDomainId().endsWith( ".xmi" ) ? ids.getDomainId() : ids.getDomainId() + ".xmi", g.getXmi() );
        if ( g.getMondrianSchema() != null ) {
          generated.put( ids.getCatalogName() + ".mondrian.xml", g.getMondrianSchema() );
        }
      }
    } catch ( RuntimeException e ) {
      LOG.info( "Dataset " + id + " was exported without its generated files: " + e.getMessage() );
    }
    List<DatasetVersion> versions = sources.versions().list( id );
    try {
      return DatasetPackage.write( portable, versions, generated, json );
    } catch ( java.io.IOException e ) {
      throw new DatasetApiException( Code.INTERNAL, "", "The dataset could not be exported", null, e );
    }
  }

  /** What importing a package would do, or did. */
  @com.fasterxml.jackson.annotation.JsonInclude( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL )
  @com.fasterxml.jackson.annotation.JsonPropertyOrder( { "datasetId", "exists", "applied", "problems", "changes", "versions", "published",
    "warnings" } )
  public static final class Import {
    private final String datasetId;
    private final boolean exists;
    private final boolean applied;
    private final List<DatasetProblem> problems;
    private final List<DatasetDiff.Change> changes;
    private final Integer versions;
    private final java.util.Map<String, Object> published;
    private final List<String> warnings;

    Import( String datasetId, boolean exists, boolean applied, List<DatasetProblem> problems, List<DatasetDiff.Change> changes,
            Integer versions, java.util.Map<String, Object> published, List<String> warnings ) {
      this.datasetId = datasetId;
      this.exists = exists;
      this.applied = applied;
      this.problems = problems;
      this.changes = changes;
      this.versions = versions;
      this.published = published;
      this.warnings = warnings;
    }

    public String getDatasetId() {
      return datasetId;
    }

    /** Whether the server already has a dataset with this id (it is updated) or not (it is created). */
    public boolean isExists() {
      return exists;
    }

    public boolean isApplied() {
      return applied;
    }

    /** What stops the import; empty when it can be applied. */
    public List<DatasetProblem> getProblems() {
      return problems;
    }

    /** What would change (or changed) in the dataset on this server; null for a new one. */
    public List<DatasetDiff.Change> getChanges() {
      return changes;
    }

    /** For a new dataset, how many published versions came with it. */
    public Integer getVersions() {
      return versions;
    }

    public java.util.Map<String, Object> getPublished() {
      return published;
    }

    public List<String> getWarnings() {
      return warnings;
    }
  }

  /**
   * Imports a package (or a {@code dataset.json}), CWBA-81. First the checks: the definition is valid, its connection
   * exists on this server (by name: passwords are never exported), and the names it publishes under aren't another
   * data source's; then what would change in the dataset here. With {@code apply}, a dataset with no problems is
   * created (with its published versions) or updated, keeping the names it was published with, and, with
   * {@code publish}, published as the next version, which generates the same files as on the server it came from.
   */
  public Import importPackage( byte[] body, boolean apply, boolean publish, String note ) {
    requireManage();
    DatasetPackage.Contents in = DatasetPackage.read( body, json );
    DatasetDefinition d = in.definition;
    if ( d.getId() == null || d.getId().trim().isEmpty() ) {
      throw new DatasetApiException( Code.INVALID_DEFINITION, "id", DatasetPackage.DEFINITION + " has no id: export the dataset again", null,
        null );
    }
    requireValidId( d.getId(), "id" );
    java.util.Optional<StoredDataset> existing = store.load( d.getId() );
    if ( existing.isPresent() ) {
      writable( d.getId() );
    }
    DatasetDefinition current = existing.map( StoredDataset::getDefinition ).orElse( null );
    boolean file = d.getSource() != null && d.getSource().getType() == SourceType.FILE;
    if ( file && current != null ) {
      // The loaded data stays: the file, its table and its connection are this server's.
      DatasetDefinition here = current;
      d.getSource().setConnection( here.getSource() == null ? null : here.getSource().getConnection() );
      d.getSource().setFile( here.getSource() == null || here.getSource().getFile() == null ? d.getSource().getFile()
        : json.read( json.write( here ) ).getSource().getFile() );
    }
    List<DatasetProblem> problems = new ArrayList<>( validator.validate( d ) );
    problems.removeIf( p -> file && p.getPath().startsWith( "source.file.path" ) );
    String connection = d.getSource() == null ? null : d.getSource().getConnection();
    if ( !file && connection != null && !connection.trim().isEmpty() && !sources.connectionExists( connection ) ) {
      problems.add( new DatasetProblem( "source.connection", "there is no connection named \"" + connection + "\" on this server; "
        + "create it first (connections are exported by name, never with their passwords)" ) );
    }
    problems.addAll( publishedNames( d, current ) );
    List<DatasetDiff.Change> changes = current == null ? null : DatasetDiff.between( json.tree( current ), json.tree( d ) );
    List<String> warnings = new ArrayList<>();
    if ( file && current == null ) {
      warnings.add( "A file dataset's data isn't exported: upload and load its file here after importing" );
    }
    if ( !apply || !problems.isEmpty() ) {
      return new Import( d.getId(), current != null, false, problems, changes, current == null ? in.versions.size() : null, null, warnings );
    }

    // Apply: the server's fields as import allows them (the published names, checked above), then the dataset.
    DatasetDefinition.LegacyIds legacy = d.getLegacy();
    StoredDataset saved;
    if ( current == null ) {
      d.setOwner( null );
      saved = create( d );
      for ( DatasetVersion v : in.versions ) {
        sources.versions().add( d.getId(), v );
      }
    } else {
      d.setOwner( current.getOwner() );
      saved = update( d.getId(), d, existing.get().getVersion() );
    }
    if ( legacy != null ) {
      DatasetDefinition withNames = json.read( json.write( saved.getDefinition() ) );
      DatasetDefinition.LegacyIds keep = current != null && current.getLegacy() != null ? current.getLegacy() : legacy;
      keep.setPublishedAt( current != null && current.getLegacy() != null ? current.getLegacy().getPublishedAt() : null );
      withNames.setLegacy( keep );
      saved = store.update( withNames, saved.getVersion() );
    }
    java.util.Map<String, Object> result = null;
    if ( publish && !file ) {
      Published p = publish( d.getId(), saved.getVersion(), note == null || note.trim().isEmpty() ? "Imported" : note, null );
      result = new java.util.LinkedHashMap<>();
      result.put( "domainId", p.getIds().getDomainId() );
      result.put( "modelId", p.getIds().getModelId() );
      result.put( "catalogName", p.getIds().getCatalogName() );
      result.put( "analysis", p.isAnalysis() );
      warnings.addAll( p.getWarnings() );
    }
    return new Import( d.getId(), current != null, true, List.of(), changes, current == null ? in.versions.size() : null, result, warnings );
  }

  /**
   * The names an imported dataset publishes under (its domain and catalog) may be another data source's on this
   * server: then it would replace that one. Its own (the same dataset, already here) are fine.
   */
  private List<DatasetProblem> publishedNames( DatasetDefinition d, DatasetDefinition current ) {
    List<DatasetProblem> out = new ArrayList<>();
    DatasetDefinition.LegacyIds l = d.getLegacy();
    if ( l == null || !sources.canPublish() ) {
      return out;
    }
    DatasetDefinition.LegacyIds mine = current == null ? null : current.getLegacy();
    ModelPublisher publisher = sources.publisher();
    if ( l.getDomainId() != null && publisher.domainExists( l.getDomainId() ) && ( mine == null || !l.getDomainId().equals( mine.getDomainId() ) ) ) {
      out.add( new DatasetProblem( "legacy.domainId", "\"" + l.getDomainId() + "\" is another data source's on this server; importing "
        + "would replace it" ) );
    }
    if ( l.getCatalogName() != null && publisher.catalogExists( l.getCatalogName() )
      && ( mine == null || !l.getCatalogName().equals( mine.getCatalogName() ) ) ) {
      out.add( new DatasetProblem( "legacy.catalogName", "the analysis catalog \"" + l.getCatalogName() + "\" is another data source's "
        + "on this server; importing would replace it" ) );
    }
    return out;
  }

  // ------------------------------------------------------------------------------------------------
  // Versions (CWBA-76)

  private void recordVersion( DatasetDefinition published, String note, Integer restoredFrom, List<String> warnings ) {
    try {
      List<DatasetVersion> before = sources.versions().list( published.getId() );
      int number = before.isEmpty() ? 1 : before.get( before.size() - 1 ).getNumber() + 1;
      String text = note == null || note.trim().isEmpty() ? null : note.trim();
      if ( text != null && text.length() > 1000 ) {
        text = text.substring( 0, 1000 );
      }
      sources.versions().add( published.getId(), new DatasetVersion( number, currentUser.get(), java.time.Instant.now().toString(),
        text, restoredFrom, json.tree( published ) ) );
    } catch ( RuntimeException e ) {
      LOG.warn( "Dataset " + published.getId() + " was published but its version could not be recorded", e );
      warnings.add( "Published, but this version could not be recorded" );
    }
  }

  /** The dataset's published versions, newest first, without their definitions. */
  public List<DatasetVersion> versions( String id ) {
    requireView();
    readable( id );
    List<DatasetVersion> out = new ArrayList<>();
    sources.versions().list( id ).forEach( v -> out.add( 0, v.summary() ) );
    return out;
  }

  /** One published version, with the definition it published. */
  public DatasetVersion version( String id, int number ) {
    requireView();
    readable( id );
    return sources.versions().list( id ).stream().filter( v -> v.getNumber() == number ).findFirst()
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "Dataset \"" + id + "\" has no version " + number ) );
  }

  /**
   * What changed from version {@code from} to version {@code to}; {@code to} null compares with the dataset as it is
   * now (perhaps changed since it was last published).
   */
  public List<DatasetDiff.Change> diff( String id, int from, Integer to ) {
    com.fasterxml.jackson.databind.JsonNode before = version( id, from ).getDefinition();
    com.fasterxml.jackson.databind.JsonNode after = to == null ? json.tree( readable( id ).getDefinition() ) : version( id, to ).getDefinition();
    return DatasetDiff.between( before, after );
  }

  /**
   * Publishes an earlier version again, as a new version (CWBA-76): its name, description, fields, model,
   * relationships and row security, and its source unless the dataset reads a loaded file (whose data stays current).
   * The ids the dataset was published with are kept, so reports keep working.
   */
  public Published restore( String id, int number, String expectedVersion, String note ) {
    requireManage();
    requireValidId( id, "" );
    requireVersion( expectedVersion );
    StoredDataset current = writable( id );
    if ( !current.getVersion().equals( expectedVersion ) ) {
      throw new DatasetApiException( Code.STALE_VERSION, "The dataset changed since it was read; read it again before restoring" );
    }
    DatasetDefinition old = json.read( version( id, number ).getDefinition().toString() );
    DatasetDefinition d = json.read( json.write( current.getDefinition() ) );
    d.setName( old.getName() );
    d.setDescription( old.getDescription() );
    d.setColumns( old.getColumns() );
    d.setExcludedColumns( old.getExcludedColumns() );
    d.setModel( old.getModel() );
    d.setRelationships( old.getRelationships() );
    d.setSecurity( old.getSecurity() );
    boolean file = d.getSource() != null && d.getSource().getType() == SourceType.FILE;
    if ( !file && old.getSource() != null && old.getSource().getType() != SourceType.FILE ) {
      d.setSource( old.getSource() );
    }
    StoredDataset saved = update( id, d, expectedVersion );
    String why = note == null || note.trim().isEmpty() ? "Restored version " + number : note;
    return publish( id, saved.getVersion(), why, number );
  }

  /**
   * What would make totals across the dataset's joins wrong without stopping it from publishing (CWBA-73): a join
   * whose looked-up column repeats a value. Empty when the dataset has no joins, or they can't be checked now.
   */
  public List<String> joinWarnings( String id ) {
    requireView();
    DatasetDefinition d = readable( id ).getDefinition();
    // They quote a value of the source: under row security, for those who may change the dataset only.
    return mayReadRawRows( d ) ? joinWarnings( d ) : List.of();
  }

  /**
   * A dataset whose source rows the caller may read directly (sample, profile). With row rules (CWBA-75), only those
   * who may change the dataset: its readers see the rows the rules grant them, through reports and the preview.
   */
  private DatasetDefinition rawRows( String id ) {
    DatasetDefinition d = readable( id ).getDefinition();
    if ( !mayReadRawRows( d ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "This dataset has row security: its source rows are for those who may change "
        + "it. The preview shows the rows the rules grant you" );
    }
    return d;
  }

  private boolean mayReadRawRows( DatasetDefinition d ) {
    return !org.pentaho.platform.dataaccess.dataset.model.RowSecurity.secured( d )
      || permissions.canManage() && ( isOwnerOrAdmin( d ) || sharing.canWrite( d.getId() ) );
  }

  private List<String> joinWarnings( DatasetDefinition d ) {
    if ( d.getSource() == null || d.getSource().getType() != SourceType.TABLES || d.getRelationships().isEmpty() ) {
      return List.of();
    }
    try {
      return sources.tables().repeatedKeys( d.getSource(), d.getRelationships() );
    } catch ( RuntimeException e ) {
      LOG.warn( "The joins of dataset " + d.getId() + " could not be checked for repeated keys", e );
      return List.of();
    }
  }

  /**
   * Joins the dataset's tables could use (CWBA-73): the database's foreign keys among them, then columns named like
   * another table's primary key; those the dataset already has are left out.
   */
  public List<org.pentaho.platform.dataaccess.dataset.source.JoinSuggestion> joinSuggestions( String id ) {
    requireManage();
    requireValidId( id, "" );
    return joinSuggestions( readable( id ).getDefinition() );
  }

  private List<org.pentaho.platform.dataaccess.dataset.source.JoinSuggestion> joinSuggestions( DatasetDefinition d ) {
    if ( d.getSource() == null || d.getSource().getType() != SourceType.TABLES || d.getSource().getTables().size() < 2 ) {
      return List.of();
    }
    Set<String> have = new java.util.HashSet<>();
    for ( DatasetDefinition.Relationship r : d.getRelationships() ) {
      have.add( joinKey( r.getFromTable(), r.getFromColumn(), r.getToTable(), r.getToColumn() ) );
      have.add( joinKey( r.getToTable(), r.getToColumn(), r.getFromTable(), r.getFromColumn() ) );
    }
    return sources.tables().suggestJoins( d.getSource() ).stream()
      .filter( s -> !have.contains( joinKey( s.getFromTable(), s.getFromColumn(), s.getToTable(), s.getToColumn() ) ) )
      .collect( Collectors.toList() );
  }

  private static String joinKey( String fromTable, String fromColumn, String toTable, String toColumn ) {
    return ( fromTable + "." + fromColumn + ">" + toTable + "." + toColumn ).toLowerCase( Locale.ROOT );
  }

  /** The Agile BI modeler's suggestion for the dataset's model, from its kept columns; nothing is stored. */
  public DatasetDefinition.Model suggestModel( String id ) {
    requireManage();
    requireValidId( id, "" );
    DatasetDefinition d = readable( id ).getDefinition();
    requireReadableSource( d );
    String connection = d.getSource().getConnection();
    if ( connection == null || connection.trim().isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.connection",
        d.getSource().getType() == SourceType.FILE ? "Load the file first" : "The source has no connection", null, null );
    }
    return generator.suggest( d, physical( d, connection, sources.publisher() ) );
  }

  /** A first publish takes the dataset's id and name unless another data source has them; then "name (2)", and so on. */
  private static PublishedIds unique( PublishedIds ids, ModelPublisher publisher ) {
    String domain = ids.getDomainId();
    for ( int n = 2; publisher.domainExists( domain ); n++ ) {
      domain = ids.getDomainId().replaceFirst( "\\.xmi$", "" ) + "-" + n + ".xmi";
    }
    String catalog = ids.getCatalogName();
    for ( int n = 2; publisher.catalogExists( catalog ); n++ ) {
      catalog = ids.getCatalogName() + " (" + n + ")";
    }
    return new PublishedIds( domain, ids.getModelId(), catalog );
  }

  /**
   * Stores a CSV file as the dataset's source file: {@code source.file.path} then names it, and
   * {@code source.file.originalName} records the uploader's file name. A dataset without a source
   * gets a FILE source (CSV, header row). The file it replaces is deleted; its staging table stays
   * until the next load replaces it. Needs the version the caller read, checked before the upload
   * is read so a stale change doesn't store anything.
   *
   * @param originalName the file's name on the uploader's computer; may be null
   */
  public StoredDataset uploadFile( String id, String expectedVersion, String originalName, InputStream body ) {
    requireManage();
    requireValidId( id, "" );
    requireVersion( expectedVersion );
    StoredDataset current = writable( id );
    if ( !current.getVersion().equals( expectedVersion ) ) {
      throw new DatasetApiException( Code.STALE_VERSION, "The dataset changed since it was read; read it again before uploading" );
    }
    DatasetDefinition d = json.read( json.write( current.getDefinition() ) );
    Source source = d.getSource();
    if ( source == null ) {
      source = new Source();
      source.setType( SourceType.FILE );
      d.setSource( source );
    } else if ( source.getType() != SourceType.FILE ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "source.type",
        "Files can only be uploaded to a FILE source; this dataset's source is " + source.getType(), null, null );
    }
    FileSource file = source.getFile();
    if ( file == null ) {
      file = new FileSource();
      file.setFormat( DatasetDefinition.FileFormat.CSV );
      file.setHeaderRow( true );
      source.setFile( file );
    }
    DatasetFiles files = sources.files();
    String stored = files.store( id, originalName, body );
    String previous = file.getPath();
    file.setPath( stored );
    file.setOriginalName( displayName( originalName ) );
    // The format follows the file: a workbook's sheet and start row stay while it is a workbook (a newer copy).
    DatasetDefinition.FileFormat format = formatOf( stored );
    if ( file.getFormat() != format ) {
      file.setSheet( null );
      file.setStartRow( 0 );
    }
    file.setFormat( format );
    StoredDataset updated;
    try {
      updated = store.update( d, expectedVersion );
    } catch ( RuntimeException e ) {
      files.delete( stored );
      throw e;
    }
    if ( previous != null && !previous.equals( stored ) && DatasetFiles.isStored( previous ) ) {
      files.delete( previous );
    }
    return updated;
  }

  /** "C:\\Users\\suzy\\Sales 2026.csv" -> "Sales 2026.csv": the base name, without control characters, at most 255. */
  /** The format a stored file's extension says. */
  static DatasetDefinition.FileFormat formatOf( String stored ) {
    return stored.endsWith( ".xlsx" ) ? DatasetDefinition.FileFormat.XLSX : stored.endsWith( ".parquet" ) ? DatasetDefinition.FileFormat.PARQUET
      : stored.endsWith( ".json" ) ? DatasetDefinition.FileFormat.JSON : DatasetDefinition.FileFormat.CSV;
  }

  static String displayName( String originalName ) {
    if ( originalName == null ) {
      return null;
    }
    String n = originalName.substring( Math.max( originalName.lastIndexOf( '/' ), originalName.lastIndexOf( '\\' ) ) + 1 )
      .replaceAll( "\\p{Cntrl}", "" ).trim();
    if ( n.isEmpty() ) {
      return null;
    }
    return n.length() > 255 ? n.substring( 0, 255 ) : n;
  }

  /**
   * The first rows of the dataset's source, with its columns as the source reports them. Anyone who
   * can see the dataset can sample it: the source is the one its managers defined.
   *
   * @param limit rows wanted, 1 to {@link SourceLimits#MAX_SAMPLE_ROWS}; null for {@link SourceLimits#DEFAULT_SAMPLE_ROWS}
   * @param table for a TABLES source, which table; null for the first
   */
  public Sample sample( String id, Integer limit, String table ) {
    requireView();
    DatasetDefinition d = rawRows( id );
    int n = limit == null ? SourceLimits.DEFAULT_SAMPLE_ROWS : limit;
    if ( n < 1 || n > SourceLimits.MAX_SAMPLE_ROWS ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "limit", "limit must be between 1 and " + SourceLimits.MAX_SAMPLE_ROWS,
        null, null );
    }
    requireReadableSource( d );
    requireLiveRunnable( d );
    Source read = DataServices.readable( d.getSource() );
    return sources.forSource( read ).sample( read, n, table );
  }

  /**
   * What reports will see (CWBA-67): a small query on the model publishing would generate, grouped by {@code fields}
   * and totalling {@code measures}. With {@code draft}, the editor's unsaved definition of this dataset is previewed
   * instead of the stored one, so the preview follows each change; only those who may change the dataset may send one.
   * Nothing is stored or published.
   */
  public org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Result preview( String id, DatasetDefinition draft,
                                                                                       org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request request ) {
    return preview( id, draft, request, null );
  }

  /**
   * As the preview without a session; a file dataset not loaded yet reads the
   * draft table {@link #prepareDraftTable} made for this user and {@code session} (CWBA-828), if this node has one.
   */
  public org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Result preview( String id, DatasetDefinition draft,
                                                                                       org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request request,
                                                                                       String session ) {
    DRAFT_SESSION.set( session );
    try {
      return previewOf( id, draft, request, session );
    } finally {
      DRAFT_SESSION.remove();
    }
  }

  private org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Result previewOf( String id, DatasetDefinition draft,
                                                                                         org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request request,
                                                                                         String session ) {
    long started = System.nanoTime();
    requireView();
    requireValidId( id, "" );
    DatasetDefinition d;
    if ( draft != null ) {
      requireManage();
      DatasetDefinition stored = writable( id ).getDefinition();
      if ( !id.equals( draft.getId() ) ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "definition.id", "The draft is of another dataset", null, null );
      }
      d = draft;
      // The ids it was published with, and its upgrade from the wizard, if the editor didn't send them back.
      if ( d.getLegacy() == null ) {
        d.setLegacy( stored.getLegacy() );
      }
      // The server's fields (a file's connection and staged table among them) come from the stored dataset, never the
      // draft; a live draft runs only what an administrator approved, through the server-set connection.
      keepServerFields( d, stored );
      if ( DataServices.isLive( d.getSource() ) || DataServices.isLive( stored.getSource() ) ) {
        guardTransformation( d, stored );
      }
    } else {
      d = json.read( json.write( readable( id ).getDefinition() ) );
    }
    List<DatasetProblem> problems = validator.validate( d );
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(),
        "The dataset can't be previewed: " + problems.get( 0 ), problems, null );
    }
    requireLiveRunnable( d );
    useDraftTable( id, d, session );
    String connection = d.getSource().getConnection();
    if ( connection == null || connection.trim().isEmpty() ) {
      if ( d.getSource().getType() == SourceType.FILE ) {
        // CWBA-828: no draft table for this user and session on this node (none made, another node, no session)
        throw new DatasetApiException( Code.VALIDATION_FAILED, DRAFT_TABLE, NOT_LOADED, null, null );
      }
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.connection", "The source has no connection", null, null );
    }
    if ( sources.connections() == null ) {
      throw new DatasetApiException( Code.INTERNAL, "", "Previews aren't available on this server", null, null );
    }
    ModelPublisher publisher = sources.publisher();
    PhysicalSource source = physical( d, connection, publisher );
    DatasetModelGenerator.Generated g = generator.generate( d, source, PublishedIds.of( d ) );
    // One preview query per user: the editor previews as the author types, and a newer preview stops the older one.
    // Rows as the dataset's row rules grant them (CWBA-75): to the caller, or, for administrators, to a role.
    String asRole = request == null ? null : request.getAsRole();
    Viewer viewer;
    if ( asRole != null && !asRole.trim().isEmpty() ) {
      if ( !permissions.canAdminister() ) {
        throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may preview as a role" );
      }
      viewer = Viewer.ofRole( asRole.trim() );
    } else {
      viewer = permissions.viewer();
    }
    return org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.run( d, source, g, sources.connections(), request, started,
      currentUser.get(), viewer.getUser(), viewer.getRoles(), viewer.getAttributes() );
  }

  /** Rows profiled when no limit is asked for, and the most that may be. */
  public static final int DEFAULT_PROFILE_ROWS = 100_000;
  public static final int MAX_PROFILE_ROWS = 1_000_000;

  /**
   * Each column's profile over the source's first {@code limit} rows (100,000 by default): empty and distinct
   * values, range, a small histogram, how well values fit the type, and problems to look at. A TABLES source's
   * {@code table} (the first by default); SQL and tables sources are profiled over a sample of at most 1,000 rows.
   */
  public org.pentaho.platform.dataaccess.dataset.source.DatasetProfile profile( String id, Integer limit, String table ) {
    requireView();
    DatasetDefinition d = rawRows( id );
    int n = limit == null ? DEFAULT_PROFILE_ROWS : limit;
    if ( n < 1 || n > MAX_PROFILE_ROWS ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "limit", "limit must be between 1 and " + MAX_PROFILE_ROWS, null, null );
    }
    requireReadableSource( d );
    requireLiveRunnable( d );
    Source read = DataServices.readable( d.getSource() );
    return sources.forSource( read ).profile( read, n, table );
  }

  /**
   * The tables and views on a connection, for choosing a TABLES source. For people who manage
   * datasets, since it shows what a database holds.
   */
  public TableList connectionTables( String connection ) {
    requireManage();
    return sources.tables().list( connection );
  }

  /** Where uploaded files are loaded: in effect, as saved by an administrator, and the settings.xml defaults. */
  @com.fasterxml.jackson.annotation.JsonInclude( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL )
  public static final class StagingState {
    private final String connection;
    private final String schema;
    private final StagingSettings saved;
    private final StagingSettings defaults;
    private Integer moved;

    StagingState( StagingConfig config ) {
      this.connection = config.connection();
      this.schema = config.schema();
      this.saved = config.saved();
      this.defaults = config.defaults();
    }

    /** Datasets moved to another database whose old tables are kept until the move is undone or finished (CWBA-413). */
    @com.fasterxml.jackson.annotation.JsonInclude( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL )
    public Integer getMoved() {
      return moved;
    }

    public String getConnection() {
      return connection;
    }

    public String getSchema() {
      return schema;
    }

    public StagingSettings getSaved() {
      return saved;
    }

    public StagingSettings getDefaults() {
      return defaults;
    }
  }

  /**
   * What moving the data of datasets loaded from files to {@code to} would do (CWBA-413); nothing is changed.
   * Administrators only.
   */
  public StagingMove.Report planStagingMove( String to, String schema ) {
    requireAdministrator( "Only an administrator can move where uploaded files are loaded" );
    return stagingMove().plan( to, schema );
  }

  /**
   * Starts moving the data of datasets loaded from files to {@code to}, in the background, and from then on loads
   * uploaded files there (CWBA-413). Administrators only. A move already running is returned instead.
   */
  public StagingMove.Report startStagingMove( String to, String schema ) {
    requireAdministrator( "Only an administrator can move where uploaded files are loaded" );
    return stagingMove().start( to, schema );
  }

  /** The move running now or the last one; NOT_FOUND when none ran since the server started. Administrators only. */
  public StagingMove.Report stagingMoveStatus() {
    requireAdministrator( "Only an administrator can move where uploaded files are loaded" );
    return stagingMove().status().orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND,
      "No move of uploaded data ran since the server started" ) );
  }

  StagingMove stagingMove() {
    if ( !sources.canStage() ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server doesn't load uploaded files" );
    }
    StagingConfig config = sources.staging();
    String user = currentUser.get();
    return new StagingMove( new StagingMove.Environment() {
      @Override
      public List<StoredDataset> list() {
        return store.list();
      }

      @Override
      public java.util.Optional<StoredDataset> load( String id ) {
        return store.load( id );
      }

      @Override
      public StoredDataset update( DatasetDefinition d, String expectedVersion ) {
        return store.update( d, expectedVersion );
      }

      @Override
      public java.sql.Connection open( String connection ) throws java.sql.SQLException {
        return sources.connections().open( connection );
      }

      @Override
      public boolean exists( String connection ) {
        return sources.connectionExists( connection );
      }

      @Override
      public boolean loading( String id ) {
        StagingJobs.Job job = sources.jobs().last( id );
        return job != null && job.getState() == StagingJobs.State.RUNNING;
      }

      @Override
      public Boolean reloadable( DatasetDefinition.FileSource f ) {
        if ( f.getRemote() != null ) {
          return null;
        }
        List<String> paths = new ArrayList<>();
        paths.add( f.getPath() );
        if ( f.getAppended() != null ) {
          f.getAppended().forEach( a -> paths.add( a.getPath() ) );
        }
        for ( String p : paths ) {
          if ( p == null || !sources.hasFiles() || ( DatasetFiles.isStored( p ) && sources.files().locate( p ).isEmpty() ) ) {
            return false;
          }
        }
        return true;
      }

      @Override
      public boolean canPublish() {
        return sources.canPublish();
      }

      @Override
      public void republish( DatasetDefinition d ) {
        DatasetService.this.republish( d );
      }

      @Override
      public void stageInto( String connection, String schema ) {
        config.save( new StagingSettings( connection, schema ) );
      }

      @Override
      public String user() {
        return user;
      }

      @Override
      public void audit( String line ) {
        org.apache.commons.logging.LogFactory.getLog( StagingMove.AUDIT_LOGGER ).info( line );
      }

      @Override
      public CsvStager stager() {
        return sources.stager();
      }

      @Override
      public List<String> wizardModels() {
        List<String> out = new ArrayList<>();
        try {
          for ( WizardSource w : wizardSources() ) {
            if ( w.getKind() == WizardSourceConverter.Kind.CSV && w.getStatus() != WizardSource.Status.UPGRADED ) {
              out.add( w.getName() == null ? w.getDomainId() : w.getName() );
            }
          }
        } catch ( RuntimeException e ) {
          LOG.debug( "Data Source Wizard models couldn't be listed for a move", e );
        }
        return out;
      }
    }, sources.move() );
  }

  // ---- CWBA-1055: API connections to the REST connector ------------------------------------------------------------

  private static final String API_MOVE_ADMIN = "Only an administrator can move API connections to the REST connector";

  /** What moving the API connections would do, and how many outside calls a check makes; calls nothing. */
  public ApiConnectionMove.Report planApiConnectionMove() {
    requireAdministrator( API_MOVE_ADMIN );
    return apiConnectionMove().plan();
  }

  /** Reads each dataset both ways in the background, changing nothing; a check or move already running is returned. */
  public ApiConnectionMove.Report startApiConnectionCheck() {
    requireAdministrator( API_MOVE_ADMIN );
    return apiConnectionMove().check();
  }

  /** Checks again and moves the datasets whose rows are the same, in the background. */
  public ApiConnectionMove.Report startApiConnectionMove() {
    requireAdministrator( API_MOVE_ADMIN );
    return apiConnectionMove().move();
  }

  /** The check or move running now or the last one; NOT_FOUND when none ran since the server started. */
  public ApiConnectionMove.Report apiConnectionMoveStatus() {
    requireAdministrator( API_MOVE_ADMIN );
    return apiConnectionMove().status().orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND,
      "No check or move of API connections ran since the server started" ) );
  }

  /** Switches every moved dataset back to its API connection; answers how many. */
  public int undoApiConnectionMove() {
    requireAdministrator( API_MOVE_ADMIN );
    return apiConnectionMove().undo();
  }

  /** Ends the move: removes the API connections no dataset reads any more; answers how many datasets it ended. */
  public int finishApiConnectionMove() {
    requireAdministrator( API_MOVE_ADMIN );
    return apiConnectionMove().finish();
  }

  ApiConnectionMove apiConnectionMove() {
    String user = currentUser.get();
    org.pentaho.platform.dataaccess.connector.NativeConnectionService svc = nativeConnections();
    return new ApiConnectionMove( new ApiConnectionMove.Environment() {
      @Override
      public List<StoredDataset> list() {
        return store.list();
      }

      @Override
      public java.util.Optional<StoredDataset> load( String id ) {
        return store.load( id );
      }

      @Override
      public StoredDataset update( DatasetDefinition d, String expectedVersion ) {
        return store.update( d, expectedVersion );
      }

      @Override
      public List<org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection> apiConnections() {
        return sources.apiConnections().get();
      }

      @Override
      public void setApiConnections( List<org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection> c ) {
        sources.apiConnections().set( c );
      }

      @Override
      public boolean restInstalled() {
        return sources.nativeConnectors().find( ApiConnectionMove.CONNECTOR ).isPresent();
      }

      @Override
      public java.util.Set<String> connectionNames() {
        java.util.Set<String> out = new java.util.HashSet<>();
        svc.list().forEach( v -> out.add( v.name ) );
        return out;
      }

      @Override
      public long maxBytes() {
        return sources.files().getMaxBytes();
      }

      @Override
      public org.pentaho.platform.dataaccess.dataset.source.RowsSample readOld(
        org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection c, String url, String jsonPath,
        int keep ) throws java.io.IOException {
        return ApiConnectionMove.readThroughApi( c, url, jsonPath, keep, sources.files().getMaxBytes() );
      }

      @Override
      public org.pentaho.platform.dataaccess.dataset.source.RowsSample readNew(
        org.pentaho.platform.dataaccess.connector.NativeConnectionService.Request r, DatasetDefinition.NativeTable table,
        int keep ) {
        return svc.trial( r, "move check", session -> nativeReader().sample( session, table, keep ) );
      }

      @Override
      public void create( org.pentaho.platform.dataaccess.connector.NativeConnectionService.Request r ) {
        svc.create( r );
      }

      @Override
      public void delete( String connection ) {
        svc.list().stream().filter( v -> v.name.equals( connection ) ).findFirst().ifPresent( v -> svc.delete( v.id, true ) );
      }

      @Override
      public void deleteFile( String path ) {
        if ( DatasetFiles.isStored( path ) ) {
          sources.files().delete( path );
        }
      }

      @Override
      public String user() {
        return user;
      }

      @Override
      public void audit( String line ) {
        org.apache.commons.logging.LogFactory.getLog( StagingMove.AUDIT_LOGGER ).info( line );
      }

      @Override
      public void pause( long millis ) throws InterruptedException {
        Thread.sleep( millis );
      }

      @Override
      public long now() {
        return System.currentTimeMillis();
      }
    }, sources.apiMove() );
  }

  /** Where uploaded files are loaded. For people who manage datasets. */
  public StagingState getStaging() {
    requireManage();
    StagingState state = new StagingState( sources.staging() );
    if ( permissions.canAdminister() && sources.canStage() ) {
      state.moved = stagingMove().pending();
    }
    return state;
  }

  /**
   * Moves back each moved dataset still reading the copy the move made (CWBA-413); one loaded again since keeps its
   * newer data. Administrators only.
   */
  public List<StagingMove.Outcome> undoStagingMove() {
    requireAdministrator( "Only an administrator can move where uploaded files are loaded" );
    return stagingMove().undo();
  }

  /** Drops the tables moved datasets were moved from, where no dataset reads them (CWBA-413). Administrators only. */
  public List<StagingMove.Outcome> finishStagingMove() {
    requireAdministrator( "Only an administrator can move where uploaded files are loaded" );
    return stagingMove().finish();
  }

  /**
   * Sets where uploaded files are loaded from now on; empty values go back to settings.xml.
   * Administrators only. Datasets already loaded keep their tables until they are next loaded.
   */
  public StagingState setStaging( StagingSettings settings ) {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only an administrator can change where uploaded files are loaded" );
    }
    if ( settings == null ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Send the staging settings as JSON in the request body" );
    }
    String schema = settings.getSchema();
    if ( schema != null && !schema.matches( "[A-Za-z_][A-Za-z0-9_$]{0,127}" ) ) {
      String why = "must be a plain schema name (letters, digits, _ and $)";
      throw new DatasetApiException( Code.VALIDATION_FAILED, "schema", "The schema " + why,
        List.of( new DatasetProblem( "schema", why ) ), null );
    }
    // CWBA-413: uploaded data goes in a database of its own, not the server's; one already in use may stay chosen
    StagingConfig current = sources.staging();
    String wanted = settings.getConnection();
    if ( wanted != null && org.pentaho.platform.dataaccess.dataset.source.StagingDefault.platformDatabase( wanted )
      && !wanted.trim().equalsIgnoreCase( String.valueOf( current.connection() ).trim() ) ) {
      String why = "is one of the server's own databases (\"" + wanted + "\"); uploaded data goes in a database of its own,"
        + " such as " + org.pentaho.platform.dataaccess.dataset.source.StagingDefault.DATASETS;
      throw new DatasetApiException( Code.VALIDATION_FAILED, "connection", "The connection " + why,
        List.of( new DatasetProblem( "connection", why ) ), null );
    }
    if ( settings.getConnection() != null && !sources.connectionExists( settings.getConnection() ) ) {
      String why = "names no connection this server can open (\"" + settings.getConnection() + "\")";
      throw new DatasetApiException( Code.VALIDATION_FAILED, "connection", "The connection " + why,
        List.of( new DatasetProblem( "connection", why ) ), null );
    }
    StagingConfig config = sources.staging();
    config.save( settings );
    return new StagingState( config );
  }

  /** A dataset after its file was loaded, and the table it was loaded into. */
  public static final class Staging {
    private final StoredDataset dataset;
    private final StagedTable table;

    Staging( StoredDataset dataset, StagedTable table ) {
      this.dataset = dataset;
      this.table = table;
    }

    public StoredDataset getDataset() {
      return dataset;
    }

    public StagedTable getTable() {
      return table;
    }
  }

  /**
   * Loads the dataset's uploaded file into a new table on the staging connection and points the
   * dataset at it ({@code source.file.stagingTable}, {@code source.connection}); the table it used
   * before is dropped. Needs the version the caller read, as an update does, since the definition
   * changes.
   */
  public Staging stage( String id, String expectedVersion ) {
    PreparedLoad load = prepareLoad( id, expectedVersion );
    return performLoad( load, CsvStager.Progress.NONE );
  }

  /**
   * As {@link #stage}, in the background: the checks happen now (permission, version, source),
   * the load on a worker. Follow it with {@link #loadStatus}; stop it with {@link #cancelLoad}.
   * One load per dataset at a time (ALREADY_EXISTS otherwise).
   */
  public StagingJobs.Job startLoad( String id, String expectedVersion ) {
    return runInBackground( prepareLoad( id, expectedVersion ) );
  }

  /** The dataset's running or last background load; NOT_FOUND when there has been none since the server started. */
  public StagingJobs.Job loadStatus( String id ) {
    requireView();
    readable( id );
    StagingJobs.Job job = sources.jobs().last( id );
    if ( job == null ) {
      throw new DatasetApiException( Code.NOT_FOUND, "This dataset hasn't been loaded in the background since the server started" );
    }
    return job;
  }

  /** Asks the dataset's running background load to stop. */
  public StagingJobs.Job cancelLoad( String id ) {
    requireManage();
    writable( id );
    StagingJobs.Job job = sources.jobs().cancel( id );
    if ( job == null ) {
      throw new DatasetApiException( Code.NOT_FOUND, "No load of this dataset is running" );
    }
    return job;
  }

  /**
   * Refreshes a file dataset with a new file, in the background: REPLACE loads it instead of the
   * dataset's files, APPEND loads it after them. The new file must have the dataset's columns (by
   * name, with types that fit), or it is refused with every difference. The load is strict: a value
   * that doesn't fit its column fails it, and the dataset keeps its data. A successful load swaps the
   * new table in and, for a published dataset, republishes it under the same names, so reports read
   * the new rows. Follow it with {@link #loadStatus}; every refresh is recorded ({@link #refreshes}).
   */
  public StagingJobs.Job startRefresh( String id, String expectedVersion, DatasetRefresh.Mode mode, String originalName,
                                       InputStream body ) {
    if ( mode != DatasetRefresh.Mode.REPLACE && mode != DatasetRefresh.Mode.APPEND ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "mode", "mode must be replace or append", null, null );
    }
    PreparedLoad base = prepareLoad( id, expectedVersion );
    if ( mode == DatasetRefresh.Mode.APPEND && stagedTable( base.definition ) == null ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "mode", "The dataset hasn't been loaded yet: load it before appending to it",
        null, null );
    }
    DatasetFiles files = sources.files();
    String stored = files.store( id, originalName, body );
    DatasetDefinition.AppendedFile file = new DatasetDefinition.AppendedFile( stored, displayName( originalName ) );
    try {
      requireSameColumns( base.definition, file );
    } catch ( RuntimeException e ) {
      files.delete( stored );
      throw e;
    }
    PreparedLoad load = base.as( mode, DatasetRefresh.Trigger.USER, true, file );
    return runInBackground( load );
  }

  /**
   * Loads the dataset's files again, strictly, now (for a schedule): nothing changes when a value
   * doesn't fit. As the caller, who must be able to change the dataset.
   */
  public DatasetRefresh reload( String id, DatasetRefresh.Trigger trigger ) {
    StoredDataset current = writable( id );
    if ( DataServices.isLive( current.getDefinition().getSource() ) ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "source.file.remote.dataServiceConnection", LIVE_NOT_LOADED, null, null );
    }
    FileSource f = current.getDefinition().getSource() == null ? null : current.getDefinition().getSource().getFile();
    if ( f != null && f.getRemote() != null ) {
      // A remote file is fetched first; with onlyNew, a reload with no newer file does nothing (reload on arrival).
      Pulled pulled;
      String started = java.time.Instant.now().toString();
      try {
        pulled = pull( id, current.getVersion(), f.getRemote().isOnlyNew() );
      } catch ( RuntimeException e ) {
        // A source that couldn't be fetched (a transformation that failed) is a failed refresh: the dataset warns of it.
        SourceFailures.failed( "reload", id, e );
        DatasetRefresh failed = new DatasetRefresh();
        failed.setId( java.util.UUID.randomUUID().toString() );
        failed.setMode( DatasetRefresh.Mode.LOAD );
        failed.setTrigger( trigger );
        failed.setUser( currentUser.get() );
        failed.setStarted( started );
        failed.setFinished( java.time.Instant.now().toString() );
        failed.setState( DatasetRefresh.State.FAILED );
        failed.setError( e.getMessage() );
        if ( e instanceof RunFailed ) {
          failed.setRunLog( ( (RunFailed) e ).runLog );
        }
        try {
          sources.history().add( id, failed );
        } catch ( RuntimeException h ) {
          LOG.warn( "Could not record the failed load of dataset " + id, h );
        }
        throw e;
      }
      if ( pulled.unchanged ) {
        LOG.info( "Dataset " + id + ": no newer file than " + f.getRemote().getLastFile().getName() + ", so not reloaded" );
        return null;
      }
      current = pulled.dataset;
    }
    PreparedLoad load = prepareLoad( id, current.getVersion() ).as( DatasetRefresh.Mode.LOAD, trigger, true, null );
    performLoad( load, CsvStager.Progress.NONE );
    List<DatasetRefresh> recorded = sources.history().list( id );
    return recorded.stream().filter( r -> r.getMode() != DatasetRefresh.Mode.WRITE ).findFirst().orElse( null );
  }

  /** The dataset's scheduled reload, if it has one. */
  public java.util.Optional<DatasetSchedule> schedule( String id ) {
    requireView();
    readable( id );
    return sources.schedules().get( id );
  }

  /**
   * Schedules the file dataset to be loaded again (strictly; see {@link #reload}), replacing any
   * schedule it has. The caller owns the job and the reloads run as them.
   */
  public DatasetSchedule setSchedule( String id, DatasetSchedule schedule ) {
    requireManage();
    StoredDataset current = writable( id );
    Source source = current.getDefinition().getSource();
    if ( source == null || source.getType() != SourceType.FILE ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "source.type", "Only file datasets are loaded on a schedule", null, null );
    }
    if ( stagedTable( current.getDefinition() ) == null ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "", "Load the dataset once before scheduling it", null, null );
    }
    // CWBA-1034: a transformation dataset's refresh needs the Pipelines engine; the scheduler pauses it while it is missing
    boolean transformation = runsTransformation( remoteOf( current.getDefinition() ) );
    return sources.schedules().set( id, "Refresh " + current.getDefinition().getName(), currentUser.get(), schedule,
      transformation ? "pipelines" : null );
  }

  /** Stops the dataset's scheduled reloads. */
  public void removeSchedule( String id ) {
    requireManage();
    writable( id );
    sources.schedules().remove( id );
  }

  /** The dataset's loads, newest first: what started each, rows, duration, and errors. */
  public List<DatasetRefresh> refreshes( String id ) {
    requireView();
    readable( id );
    return sources.history().list( id );
  }

  private StagingJobs.Job runInBackground( PreparedLoad load ) {
    IPentahoSession session = PentahoSessionHolder.getSession();
    return sources.jobs().start( load.id, progress -> {
      // The worker acts for the caller who started it.
      PentahoSessionHolder.setSession( session );
      try {
        Staging done = performLoad( load, progress );
        return Map.entry( done.getTable(), done.getDataset().getVersion() );
      } finally {
        PentahoSessionHolder.removeSession();
      }
    } );
  }

  /** A load that passed its checks: what to load, how, and the table it replaces. */
  private static final class PreparedLoad {
    final String id;
    final String expectedVersion;
    final DatasetDefinition definition;
    final CsvStager stager;
    final String previousConnection;
    final String previous;
    final DatasetRefresh.Mode mode;
    final DatasetRefresh.Trigger trigger;
    /** A value that doesn't fit its column fails the load (refreshes), instead of loading as empty (the editor). */
    final boolean strict;
    /** REPLACE, APPEND: the new file, already stored. */
    final DatasetDefinition.AppendedFile newFile;

    PreparedLoad( String id, String expectedVersion, DatasetDefinition definition, CsvStager stager, String previousConnection,
                  String previous, DatasetRefresh.Mode mode, DatasetRefresh.Trigger trigger, boolean strict,
                  DatasetDefinition.AppendedFile newFile ) {
      this.id = id;
      this.expectedVersion = expectedVersion;
      this.definition = definition;
      this.stager = stager;
      this.previousConnection = previousConnection;
      this.previous = previous;
      this.mode = mode;
      this.trigger = trigger;
      this.strict = strict;
      this.newFile = newFile;
    }

    PreparedLoad as( DatasetRefresh.Mode m, DatasetRefresh.Trigger t, boolean s, DatasetDefinition.AppendedFile f ) {
      return new PreparedLoad( id, expectedVersion, definition, stager, previousConnection, previous, m, t, s, f );
    }
  }

  private static final String LIVE_NOT_LOADED =
    "This dataset reads its transformation live, through a data service: nothing is fetched or loaded, reports query it each time";

  private PreparedLoad prepareLoad( String id, String expectedVersion ) {
    requireManage();
    requireValidId( id, "" );
    requireVersion( expectedVersion );
    StoredDataset current = writable( id );
    if ( !current.getVersion().equals( expectedVersion ) ) {
      throw new DatasetApiException( Code.STALE_VERSION, "The dataset changed since it was read; read it again before loading" );
    }
    DatasetDefinition d = json.read( json.write( current.getDefinition() ) );
    Source source = d.getSource();
    if ( source == null || source.getType() != SourceType.FILE ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "source.type", "Only FILE sources are loaded into staging tables",
        null, null );
    }
    requireReadableSource( d );
    if ( DataServices.isLive( source ) ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "source.file.remote.dataServiceConnection", LIVE_NOT_LOADED, null, null );
    }
    CsvStager stager = sources.stager();
    stager.connection(); // fails now, not on the worker, when no staging connection is configured
    // source.connection is where the server put the last load (clients can't set it): the previous table is dropped there.
    return new PreparedLoad( id, expectedVersion, d, stager, source.getConnection(), stagedTable( d ), DatasetRefresh.Mode.LOAD,
      DatasetRefresh.Trigger.USER, false, null );
  }

  /** The files a load reads, in order: the dataset's file and those appended to it, or the new file instead or after them. */
  private List<Source> parts( PreparedLoad load ) {
    Source source = load.definition.getSource();
    FileSource f = source.getFile();
    List<Source> parts = new ArrayList<>();
    if ( load.mode != DatasetRefresh.Mode.REPLACE ) {
      parts.add( source );
      for ( DatasetDefinition.AppendedFile a : f.getAppended() ) {
        parts.add( withFile( source, a ) );
      }
    }
    if ( load.newFile != null ) {
      parts.add( withFile( source, load.newFile ) );
    }
    return parts;
  }

  private Source withFile( Source source, DatasetDefinition.AppendedFile file ) {
    DatasetDefinition holder = new DatasetDefinition();
    holder.setSource( source );
    Source copy = json.read( json.write( holder ) ).getSource();
    copy.getFile().setPath( file.getPath() );
    copy.getFile().setOriginalName( file.getOriginalName() );
    copy.getFile().setFormat( formatOf( file.getPath() ) );
    return copy;
  }

  /**
   * A new file must have the columns the dataset was loaded with, by name, and fit the types the
   * dataset gives them; otherwise it is refused with every difference.
   */
  private void requireSameColumns( DatasetDefinition d, DatasetDefinition.AppendedFile file ) {
    Source current = d.getSource();
    Sample fresh = sources.forSource( current ).sample( withFile( current, file ), 50, null );
    Map<String, DatasetDefinition.ColumnType> found = new java.util.LinkedHashMap<>();
    fresh.getColumns().forEach( c -> found.put( c.getName(), c.getType() ) );
    List<String> expected = new ArrayList<>();
    current.getFile().getStagedColumns().forEach( c -> expected.add( c.getSourceName() ) );
    if ( expected.isEmpty() ) {
      sources.forSource( current ).sample( current, 1, null ).getColumns().forEach( c -> expected.add( c.getName() ) );
    }
    List<DatasetProblem> problems = new ArrayList<>();
    for ( String name : expected ) {
      if ( !found.containsKey( name ) ) {
        problems.add( new DatasetProblem( "file.columns", "column \"" + name + "\" is missing" ) );
      }
    }
    for ( String name : found.keySet() ) {
      if ( !expected.contains( name ) ) {
        problems.add( new DatasetProblem( "file.columns", "column \"" + name + "\" isn't one of the dataset's" ) );
      }
    }
    for ( DatasetDefinition.Column c : d.getColumns() ) {
      String name = c.getSourceName() == null || c.getSourceName().isEmpty() ? c.getName() : c.getSourceName();
      DatasetDefinition.ColumnType got = found.get( name );
      if ( got != null && c.getType() != null && !fits( got, c.getType() ) ) {
        problems.add( new DatasetProblem( "file.columns", "column \"" + name + "\" holds " + got + " values; the dataset's is "
          + c.getType() ) );
      }
    }
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "file",
        "The file's columns don't match the dataset's: " + problems.get( 0 ).getMessage(), problems, null );
    }
  }

  /** Whether values detected as {@code found} load into a column of type {@code into}. */
  static boolean fits( DatasetDefinition.ColumnType found, DatasetDefinition.ColumnType into ) {
    switch ( into ) {
      case STRING:
        return true;
      case DECIMAL:
        return found == DatasetDefinition.ColumnType.DECIMAL || found == DatasetDefinition.ColumnType.INTEGER;
      case TIMESTAMP:
        return found == DatasetDefinition.ColumnType.TIMESTAMP || found == DatasetDefinition.ColumnType.DATE;
      default:
        return found == into;
    }
  }

  /**
   * Loads into the current staging connection and swaps the new table in: the dataset points at it,
   * the table it replaces is dropped, and a published dataset is republished under the same names.
   * A failed load changes nothing (its table is dropped, a new file discarded). Each load is recorded.
   */
  /** Loads, then writes the rows to the dataset's connector table when it asks for that after each load (CWBA-628). */
  private Staging performLoad( PreparedLoad load, CsvStager.Progress progress ) {
    Staging done = loadOnly( load, progress );
    DatasetDefinition.ConnectorOutput o = done.getDataset().getDefinition().getConnectorOutput();
    if ( o != null && o.isAfterLoad() ) {
      try {
        writeRecorded( done.getDataset(), load.trigger );
      } catch ( RuntimeException e ) {
        // recorded in the history and the log; the load itself succeeded and stays
      }
    }
    return done;
  }

  private Staging loadOnly( PreparedLoad load, CsvStager.Progress progress ) {
    DatasetRefresh record = new DatasetRefresh();
    record.setId( java.util.UUID.randomUUID().toString() );
    record.setMode( load.mode );
    record.setTrigger( load.trigger );
    record.setUser( currentUser.get() );
    record.setFile( load.newFile == null ? null : load.newFile.getOriginalName() );
    record.setStarted( java.time.Instant.now().toString() );
    FileSource loaded = load.definition.getSource() == null ? null : load.definition.getSource().getFile();
    if ( loaded != null && loaded.getRemote() != null && loaded.getRemote().getTransformation() != null && loaded.getRemote().getLastFile() != null ) {
      record.setRunLog( loaded.getRemote().getLastFile().getRunLog() );
    }
    try {
      DatasetDefinition d = load.definition;
      Source source = d.getSource();
      FileSource file = source.getFile();
      String connection = load.stager.connection();
      StagedTable table = load.stager.stage( load.id, parts( load ), d.getColumns(), progress );
      if ( load.strict && table.getRejected() > 0 ) {
        load.stager.drop( load.id, connection, table.getTable() );
        List<DatasetProblem> problems = table.getWarnings().stream().map( w -> new DatasetProblem( "file", w ) )
          .collect( Collectors.toList() );
        throw new DatasetApiException( Code.VALIDATION_FAILED, "file", table.getRejected()
          + " value(s) don't fit their column's type, so nothing was changed: " + ( problems.isEmpty() ? "" : problems.get( 0 ).getMessage() ),
          problems, null );
      }
      source.setConnection( connection );
      file.setStagingTable( table.getTable() );
      file.setKeptTable( null ); // a table of its own now
      drafts.removeDataset( load.id ); // CWBA-828: loaded, so its previews read the real table
      file.setStagedColumns( table.getColumns().stream()
        .map( c -> new DatasetDefinition.StagedColumn( c.getSourceName(), c.getName() ) ).collect( Collectors.toList() ) );
      List<String> replaced = new ArrayList<>();
      if ( load.mode == DatasetRefresh.Mode.REPLACE ) {
        replaced.add( file.getPath() );
        file.getAppended().forEach( a -> replaced.add( a.getPath() ) );
        file.setPath( load.newFile.getPath() );
        file.setOriginalName( load.newFile.getOriginalName() );
        file.setFormat( formatOf( load.newFile.getPath() ) );
        file.setAppended( new ArrayList<>() );
      } else if ( load.mode == DatasetRefresh.Mode.APPEND ) {
        file.getAppended().add( load.newFile );
      }
      StoredDataset updated;
      try {
        updated = store.update( d, load.expectedVersion );
      } catch ( RuntimeException e ) {
        load.stager.drop( load.id, connection, table.getTable() );
        throw e;
      }
      if ( load.previous != null && !( load.previous.equals( table.getTable() ) && connection.equals( load.previousConnection ) ) ) {
        load.stager.drop( load.id, load.previousConnection, load.previous );
      }
      if ( sources.hasFiles() ) {
        replaced.stream().filter( DatasetFiles::isStored ).forEach( sources.files()::delete );
      }
      List<String> warnings = new ArrayList<>( table.getWarnings() );
      if ( PublishedIds.published( updated.getDefinition() ) && sources.canPublish() ) {
        try {
          republish( updated.getDefinition() );
          record.setRepublished( true );
        } catch ( RuntimeException e ) {
          LOG.warn( "Dataset " + load.id + " was loaded but could not be republished", e );
          record.setRepublished( false );
          warnings.add( 0, "Loaded, but reports still read the previous data: republishing failed (" + e.getMessage() + ")" );
        }
      }
      record.setState( DatasetRefresh.State.SUCCEEDED );
      record.setRows( table.getRows() );
      record.setWarnings( warnings.subList( 0, Math.min( 10, warnings.size() ) ) );
      LOG.debug( "Dataset " + load.id + " loaded " + table.getRows() + " rows into " + table.getTable() );
      return new Staging( updated, table );
    } catch ( RuntimeException e ) {
      if ( load.newFile != null && sources.hasFiles() ) {
        sources.files().delete( load.newFile.getPath() );
      }
      record.setState( DatasetRefresh.State.FAILED );
      record.setError( e instanceof CsvStager.Cancelled ? "Stopped before it finished" : e.getMessage() );
      throw e;
    } finally {
      record.setFinished( java.time.Instant.now().toString() );
      try {
        sources.history().add( load.id, record );
      } catch ( RuntimeException e ) {
        LOG.warn( "Could not record the load of dataset " + load.id, e );
      }
    }
  }

  /** Brings a published dataset's domain and catalog up to date, under the names it was first published with. */
  private void republish( DatasetDefinition d ) {
    ModelPublisher publisher = sources.publisher();
    String connection = d.getSource().getConnection();
    PhysicalSource source = physical( d, connection, publisher );
    publisher.publish( connection, generator.generate( d, source, PublishedIds.of( d ), reportAccess( d ) ),
      !PublishedIds.domainDetached( d ), !PublishedIds.catalogDetached( d ) && sources.analysisInstalled() );
  }

  /** The publish warning when the Analysis engine isn't installed (CWBA-1036); the console words it from this text. */
  static final String NO_ANALYSIS =
    "The Analysis plugin isn't installed, so no analysis model was published. Publish again once it is installed";

  /** What publishing left alone because it was made independent (CWBA-348). */
  private static List<String> detachedWarnings( DatasetDefinition d ) {
    List<String> out = new ArrayList<>();
    PublishedIds ids = PublishedIds.of( d );
    if ( PublishedIds.domainDetached( d ) ) {
      out.add( "The metadata domain " + ids.getDomainId() + " is independent of this dataset, so publishing didn't replace it" );
    }
    if ( PublishedIds.catalogDetached( d ) ) {
      out.add( "The analysis model " + ids.getCatalogName() + " is independent of this dataset, so publishing didn't replace it" );
    }
    return out;
  }

  // ------------------------------------------------------------------------------------------------
  // Independent models (CWBA-348)

  /** Which published artifacts a detach or reattach is about. */
  public enum Artifact {
    DOMAIN, CATALOG, BOTH;

    /** "domain", "catalog" or "both", in any case. */
    public static Artifact parse( String s ) {
      if ( s != null ) {
        for ( Artifact a : values() ) {
          if ( a.name().equalsIgnoreCase( s.trim() ) ) {
            return a;
          }
        }
      }
      throw new DatasetApiException( Code.INVALID_REQUEST, "artifact", "Say which: \"domain\", \"catalog\" or \"both\"", null, null );
    }

    boolean domain() {
      return this != CATALOG;
    }

    boolean catalog() {
      return this != DOMAIN;
    }
  }

  /**
   * Makes what the dataset published independent of it (CWBA-348): its metadata domain, its Mondrian catalog, or both.
   * Publishing then leaves that artifact as it is, so it can be changed in a model designer without being replaced,
   * and deleting the dataset leaves it in place. For the dataset's owner, an administrator, or someone it is shared
   * with for changing; only once the dataset has been published.
   */
  public StoredDataset detach( String id, String expectedVersion, Artifact artifact ) {
    return setDetached( id, expectedVersion, artifact, true );
  }

  /**
   * Gives the artifact back to the dataset: the next publish replaces it with what the dataset generates, and
   * changes made to it meanwhile are lost then.
   */
  public StoredDataset reattach( String id, String expectedVersion, Artifact artifact ) {
    return setDetached( id, expectedVersion, artifact, false );
  }

  private StoredDataset setDetached( String id, String expectedVersion, Artifact artifact, boolean detach ) {
    requireManage();
    requireValidId( id, "" );
    requireVersion( expectedVersion );
    StoredDataset current = writable( id );
    if ( !current.getVersion().equals( expectedVersion ) ) {
      throw new DatasetApiException( Code.STALE_VERSION, "The dataset changed since it was read; read it again first" );
    }
    DatasetDefinition d = json.read( json.write( current.getDefinition() ) );
    if ( !PublishedIds.published( d ) ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "", "The dataset hasn't published anything yet, so there is nothing to "
        + ( detach ? "make independent" : "give back to it" ), null, null );
    }
    DatasetDefinition.LegacyIds l = d.getLegacy();
    DatasetDefinition.Detached mark = detach ? new DatasetDefinition.Detached( java.time.Instant.now().toString(), currentUser.get() ) : null;
    boolean changed = false;
    if ( artifact.domain() && ( l.getDomainDetached() != null ) != detach ) {
      l.setDomainDetached( mark );
      changed = true;
    }
    if ( artifact.catalog() && ( l.getCatalogDetached() != null ) != detach ) {
      l.setCatalogDetached( mark );
      changed = true;
    }
    return changed ? store.update( d, expectedVersion ) : current;
  }

  /**
   * Who may use the published models in reports: everyone signed in, or, when the dataset is shared with a list, its
   * owner and that list (as the metadata security property the platform checks before listing or querying).
   */
  private org.pentaho.metadata.model.concept.security.Security reportAccess( DatasetDefinition d ) {
    DatasetShare share = sharing.get( d.getId() );
    if ( share == null || !share.isRestricted() ) {
      return null;
    }
    org.pentaho.metadata.model.concept.security.Security s = new org.pentaho.metadata.model.concept.security.Security();
    // Those who may change the dataset get every right on its model; those it is shared with to use, read (query).
    for ( DatasetShare.Entry e : share.getEntries() ) {
      s.putOwnerRights( new org.pentaho.metadata.model.concept.security.SecurityOwner( e.getType() == DatasetShare.RecipientType.ROLE
        ? org.pentaho.metadata.model.concept.security.SecurityOwner.OwnerType.ROLE
        : org.pentaho.metadata.model.concept.security.SecurityOwner.OwnerType.USER, e.getRecipient() ),
        e.getAccess() == DatasetShare.Access.WRITE ? DatasetModelGenerator.ALL_RIGHTS : DatasetModelGenerator.READ_RIGHTS );
    }
    if ( d.getOwner() != null && !d.getOwner().isEmpty() ) {
      s.putOwnerRights( new org.pentaho.metadata.model.concept.security.SecurityOwner(
        org.pentaho.metadata.model.concept.security.SecurityOwner.OwnerType.USER, d.getOwner() ), DatasetModelGenerator.ALL_RIGHTS );
    }
    return s;
  }

  /** Who the dataset is shared with. Anyone who can see the dataset can see this. */
  public DatasetShare getSharing( String id ) {
    requireView();
    readable( id );
    return sharing.get( id );
  }

  /**
   * Changes who the dataset is shared with; only its owner or an administrator may. {@code expectedTag}
   * is the sharing's {@link DatasetShare#tag()} from the caller's last read. A restricted dataset
   * always keeps its owner, with write access, so nobody locks the owner out.
   */
  public DatasetShare setSharing( String id, DatasetShare share, String expectedTag ) {
    requireManage();
    DatasetDefinition d = readable( id ).getDefinition();
    if ( !isOwnerOrAdmin( d ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only the dataset's owner or an administrator can change who it is shared with" );
    }
    requireVersion( expectedTag );
    String now = sharing.get( id ).tag();
    if ( !now.equals( expectedTag ) ) {
      throw new DatasetApiException( Code.STALE_VERSION,
        "The sharing changed since it was read; read it again and reapply the change" );
    }
    List<DatasetProblem> problems = problems( share );
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(),
        "The sharing is not valid: " + problems.get( 0 ), problems, null );
    }
    DatasetShare toStore = share.normalized();
    if ( toStore.isRestricted() && d.getOwner() != null && !d.getOwner().isEmpty() ) {
      toStore.getEntries().removeIf( e -> e.getType() == DatasetShare.RecipientType.USER && e.getRecipient().equals( d.getOwner() ) );
      toStore.getEntries().add( new DatasetShare.Entry( d.getOwner(), DatasetShare.RecipientType.USER, DatasetShare.Access.WRITE ) );
    }
    DatasetShare before = sharing.get( id );
    sharing.set( id, toStore );
    // Reports follow who the dataset is shared with: a published model is published again with its new access. If that
    // fails, the sharing goes back as it was, so that it never says one thing while the published model does another.
    if ( PublishedIds.published( d ) && sources.canPublish() ) {
      try {
        republish( d );
      } catch ( RuntimeException e ) {
        LOG.warn( "Dataset " + id + " could not be published with its new sharing; the sharing was left as it was", e );
        sharing.set( id, before );
        throw new DatasetApiException( Code.SOURCE_FAILED, "", "The sharing was not changed: the published dataset could not be "
          + "updated to match (" + e.getMessage() + ")", null, e );
      }
    }
    return sharing.get( id );
  }

  // ------------------------------------------------------------------------------------------------

  /**
   * The ids a dataset was published with, a FILE source's staging connection, table and columns, and its
   * uploaded file's name and original name are the server's to set (by publishing, uploading and loading).
   * From a client they are taken from the stored definition instead: a definition can't name another data
   * source's domain or catalog for a publish to replace, a table for the server to drop, or another
   * dataset's uploaded file to read. A file in the wizard's upload folders may still be named.
   */
  private static void keepServerFields( DatasetDefinition incoming, DatasetDefinition current ) {
    incoming.setLegacy( current == null ? null : current.getLegacy() );
    incoming.setCertification( current == null ? null : current.getCertification() );
    Source in = incoming.getSource();
    if ( in == null || in.getType() != SourceType.FILE ) {
      return;
    }
    Source was = current == null ? null : current.getSource();
    FileSource wasFile = was != null && was.getType() == SourceType.FILE ? was.getFile() : null;
    in.setConnection( wasFile == null ? null : was.getConnection() );
    FileSource file = in.getFile();
    if ( file == null ) {
      return;
    }
    String path = file.getPath();
    String stored = wasFile == null ? null : wasFile.getPath();
    if ( DatasetFiles.isStored( path ) && !path.equals( stored ) ) {
      String why = "names an uploaded file this dataset doesn't have; upload a file instead (PUT .../file)";
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.file.path", "The source's file.path " + why,
        List.of( new DatasetProblem( "source.file.path", why ) ), null );
    }
    boolean sameFile = path != null && path.equals( stored );
    file.setOriginalName( sameFile ? wasFile.getOriginalName() : null );
    if ( DataServices.isLive( in ) ) {
      // Queried live through a data service (CWBA-197): read through its connection, nothing staged.
      in.setConnection( file.getRemote().getDataServiceConnection().trim() );
      file.setStagingTable( null );
      file.setKeptTable( null );
      file.setMovedFrom( wasFile == null ? null : wasFile.getMovedFrom() );
      file.setApiMove( wasFile == null ? null : wasFile.getApiMove() );
      file.setStagedColumns( null );
      file.setAppended( null );
      return;
    }
    if ( wasFile != null && DataServices.isLive( was ) ) {
      in.setConnection( null ); // the data service's connection isn't a staging connection
    }
    file.setStagingTable( wasFile == null ? null : wasFile.getStagingTable() );
    file.setKeptTable( wasFile == null ? null : wasFile.getKeptTable() );
    file.setMovedFrom( wasFile == null ? null : wasFile.getMovedFrom() ); // CWBA-413: the server's alone
    file.setApiMove( wasFile == null ? null : wasFile.getApiMove() ); // CWBA-1055: the server's alone
    file.setStagedColumns( wasFile == null ? null : wasFile.getStagedColumns() );
    file.setAppended( wasFile == null ? null : wasFile.getAppended() );
  }

  /** Whether two definitions read the same data the same way: source, columns, model, joins and row security. */
  private boolean sameContent( DatasetDefinition a, DatasetDefinition b ) {
    com.fasterxml.jackson.databind.ObjectMapper m = DatasetJson.mapper();
    return java.util.Objects.equals( m.valueToTree( a.getSource() ), m.valueToTree( b.getSource() ) )
      && java.util.Objects.equals( m.valueToTree( a.getColumns() ), m.valueToTree( b.getColumns() ) )
      && java.util.Objects.equals( m.valueToTree( a.getModel() ), m.valueToTree( b.getModel() ) )
      && java.util.Objects.equals( m.valueToTree( a.getRelationships() ), m.valueToTree( b.getRelationships() ) )
      && java.util.Objects.equals( m.valueToTree( a.getSecurity() ), m.valueToTree( b.getSecurity() ) );
  }

  private void requireReadableSource( DatasetDefinition d ) {
    List<DatasetProblem> problems = validator.validate( d ).stream()
      .filter( p -> p.getPath().equals( "source" ) || p.getPath().startsWith( "source." ) )
      .collect( Collectors.toList() );
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(),
        "The source can't be read yet: " + problems.get( 0 ), problems, null );
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Draft tables (CWBA-828): a file's first rows, so the editor previews before the first save

  /** The problem path of a preview that has no table to read yet. */
  public static final String DRAFT_TABLE = "draftTable";
  /** What the editor shows when a file dataset has no table for its previews (CWBA-828). */
  public static final String NOT_LOADED = "Save to load the file; then this shows what reports will see.";

  /** What preparing a draft table did: {@code ready} with its rows, or why not, in words to show. */
  public static final class DraftTable {
    private final boolean ready;
    private final boolean loaded;
    private final long rows;
    private final boolean capped;
    private final int cap;
    private final List<String> warnings;
    private final String reason;

    DraftTable( boolean ready, boolean loaded, long rows, boolean capped, List<String> warnings, String reason ) {
      this.ready = ready;
      this.loaded = loaded;
      this.rows = rows;
      this.capped = capped;
      this.cap = DraftTables.ROW_CAP;
      this.warnings = warnings == null ? List.of() : List.copyOf( warnings );
      this.reason = reason;
    }

    static DraftTable notReady( String reason ) {
      return new DraftTable( false, false, 0, false, List.of(), reason );
    }

    /** Whether previews can read the file's rows now. */
    public boolean isReady() {
      return ready;
    }

    /** The dataset is loaded already: its previews read its own table. */
    public boolean isLoaded() {
      return loaded;
    }

    public long getRows() {
      return rows;
    }

    /** The file has more rows than the draft table holds. */
    public boolean isCapped() {
      return capped;
    }

    public int getCap() {
      return cap;
    }

    public List<String> getWarnings() {
      return warnings;
    }

    /** Why previews can't read the rows yet; null when ready. */
    public String getReason() {
      return reason;
    }
  }

  /**
   * CWBA-828: loads the first {@link DraftTables#ROW_CAP} rows of a file dataset that isn't loaded yet into a draft
   * table for this user and HTTP {@code session}, so "What reports will see" and the assistant's example values work
   * before the first save. Without a session (a token call) nothing is made and the reason says to save. For those who
   * may change the dataset. Made again when the dataset's file changed; otherwise the same table is kept.
   */
  public DraftTable prepareDraftTable( String id, String session ) {
    requireManage();
    requireValidId( id, "" );
    DatasetDefinition stored = writable( id ).getDefinition();
    Source source = stored.getSource();
    if ( source == null || source.getType() != SourceType.FILE || DataServices.isLive( source ) || stagedTable( stored ) != null ) {
      return new DraftTable( true, true, 0, false, List.of(), null ); // previews read the source or its own table
    }
    FileSource file = source.getFile();
    if ( file == null || file.getPath() == null || file.getPath().trim().isEmpty() ) {
      return DraftTable.notReady( "Choose or upload the file first." );
    }
    if ( session == null || !sources.canStage() ) {
      return DraftTable.notReady( NOT_LOADED );
    }
    DraftTables.Key key = new DraftTables.Key( id, currentUser.get(), session );
    String fileKey = draftFileKey( stored );
    java.util.Optional<DraftTables.Entry> have = drafts.use( key );
    if ( have.isPresent() && have.get().file().equals( fileKey ) ) {
      return new DraftTable( true, false, have.get().rows(), have.get().capped(), List.of(), null );
    }
    org.pentaho.platform.dataaccess.dataset.source.CsvStager stager = sources.stager();
    List<Source> parts = new ArrayList<>();
    parts.add( source );
    for ( DatasetDefinition.AppendedFile a : file.getAppended() ) {
      parts.add( withFile( source, a ) );
    }
    org.pentaho.platform.dataaccess.dataset.source.StagedTable t;
    try {
      t = stager.stageDraft( parts, stored.getColumns(), DraftTables.ROW_CAP, DraftTables.CHAR_CAP );
    } catch ( DatasetApiException e ) {
      LOG.info( "Dataset " + id + ": no draft table: " + e.getMessage() );
      return DraftTable.notReady( "The file's first rows couldn't be read for the preview: " + e.getMessage() );
    }
    String connection = t.getConnection();
    String table = t.getTable();
    drafts.put( key, new DraftTables.Entry( connection, table, fileKey, t.getColumns().stream()
      .map( c -> new DatasetDefinition.StagedColumn( c.getSourceName(), c.getName() ) ).collect( Collectors.toList() ),
      t.getRows(), t.isCapped(), () -> stager.dropDraft( connection, table ) ) );
    return new DraftTable( true, false, t.getRows(), t.isCapped(), t.getWarnings(), null );
  }

  /** CWBA-828: the editor closed without saving: drops this user's and session's draft table of the dataset. */
  public void dropDraftTable( String id, String session ) {
    requireValidId( id, "" );
    if ( session != null ) {
      drafts.remove( new DraftTables.Key( id, currentUser.get(), session ) );
    }
  }

  /** An HTTP session ended: its draft tables go. */
  public static void sessionEnded( String session ) {
    DraftTables.shared().removeSession( session );
  }

  /** At start: drops draft tables a restart or crash left behind; only {@code dsp_} tables (CWBA-828). */
  public int dropLeftDraftTables() {
    return sources.canStage() ? sources.stager().dropAllDrafts() : 0;
  }

  /** Which file, and files appended to it, a draft table was loaded from. */
  private static String draftFileKey( DatasetDefinition d ) {
    FileSource f = d.getSource().getFile();
    StringBuilder k = new StringBuilder( String.valueOf( f.getPath() ) );
    for ( DatasetDefinition.AppendedFile a : f.getAppended() ) {
      k.append( '\n' ).append( a.getPath() );
    }
    return k.toString();
  }

  /**
   * A file dataset that isn't loaded reads this user's and session's draft table, when this node has one for the
   * dataset's current file: set on {@code d}, a copy for this request only. Otherwise {@code d} is left as it is.
   */
  private void useDraftTable( String id, DatasetDefinition d, String session ) {
    Source s = d.getSource();
    if ( session == null || s == null || s.getType() != SourceType.FILE || DataServices.isLive( s ) || s.getFile() == null
      || stagedTable( d ) != null || ( s.getConnection() != null && !s.getConnection().trim().isEmpty() ) ) {
      return;
    }
    DatasetDefinition stored = store.load( id ).map( StoredDataset::getDefinition ).orElse( null );
    if ( stored == null || stored.getSource() == null || stored.getSource().getFile() == null ) {
      return;
    }
    DraftTables.Key key = new DraftTables.Key( id, currentUser.get(), session );
    java.util.Optional<DraftTables.Entry> e = drafts.use( key );
    if ( e.isEmpty() ) {
      return;
    }
    if ( !e.get().file().equals( draftFileKey( stored ) ) ) {
      drafts.remove( key ); // the dataset's file changed: the table holds another file
      return;
    }
    s.setConnection( e.get().connection() );
    s.getFile().setStagingTable( e.get().table() );
    s.getFile().setStagedColumns( new ArrayList<>( e.get().columns() ) );
  }

  private static String stagedTable( DatasetDefinition d ) {
    Source s = d.getSource();
    FileSource f = s == null || s.getType() != SourceType.FILE ? null : s.getFile();
    String table = f == null ? null : f.getStagingTable();
    return table == null || table.trim().isEmpty() ? null : table;
  }

  // ------------------------------------------------------------------------------------------------
  // Upgrading Data Source Wizard sources (CWBA-64)

  private static final Object UPGRADE_LOCK = new Object();

  /** A wizard source on the server: ready to upgrade, upgraded (to {@code datasetId}), or unreadable (with a reason). */
  public static final class WizardSource {
    public enum Status { READY, UPGRADED, UNREADABLE }

    private final String domainId;
    private final String name;
    private final WizardSourceConverter.Kind kind;
    private final Status status;
    private final String reason;
    private final String datasetId;

    WizardSource( String domainId, String name, WizardSourceConverter.Kind kind, Status status, String reason, String datasetId ) {
      this.domainId = domainId;
      this.name = name;
      this.kind = kind;
      this.status = status;
      this.reason = reason;
      this.datasetId = datasetId;
    }

    public String getDomainId() {
      return domainId;
    }

    public String getName() {
      return name;
    }

    public WizardSourceConverter.Kind getKind() {
      return kind;
    }

    public Status getStatus() {
      return status;
    }

    public String getReason() {
      return reason;
    }

    public String getDatasetId() {
      return datasetId;
    }
  }

  /** A wizard source as a dataset would hold it, and what publishing that dataset would change; nothing is stored. */
  public static final class WizardPreview {
    private final WizardSourceConverter.Conversion conversion;
    private final RepublishCheck.Result check;
    private final String datasetId;

    WizardPreview( WizardSourceConverter.Conversion conversion, RepublishCheck.Result check, String datasetId ) {
      this.conversion = conversion;
      this.check = check;
      this.datasetId = datasetId;
    }

    public WizardSourceConverter.Conversion getConversion() {
      return conversion;
    }

    /** Null when the source can't be read. */
    public RepublishCheck.Result getCheck() {
      return check;
    }

    /** The dataset it was upgraded to, or null. */
    public String getDatasetId() {
      return datasetId;
    }
  }

  /** The server's wizard sources, each with whether it can be upgraded or was. */
  public List<WizardSource> wizardSources() {
    requireManage();
    WizardSources wizard = sources.wizardSources();
    Map<String, String> upgraded = upgradedDomains();
    List<WizardSource> out = new ArrayList<>();
    for ( String domainId : wizard.domainIds() ) {
      Domain domain;
      try {
        domain = wizard.domain( domainId );
      } catch ( RuntimeException e ) {
        LOG.warn( "Domain " + domainId + " could not be read for the wizard source list", e );
        continue;
      }
      WizardSourceConverter.Kind kind = WizardSourceConverter.kind( domain );
      if ( kind == null ) {
        continue;
      }
      if ( upgraded.containsKey( domainId ) ) {
        out.add( new WizardSource( domainId, domainName( domain ), kind, WizardSource.Status.UPGRADED, null, upgraded.get( domainId ) ) );
        continue;
      }
      WizardSourceConverter.Conversion c = new WizardSourceConverter().convert( domainId, domain );
      out.add( new WizardSource( domainId, c.getName(), kind, c.isReadable() ? WizardSource.Status.READY : WizardSource.Status.UNREADABLE,
        c.getUnreadable(), null ) );
    }
    out.sort( Comparator.comparing( ( WizardSource w ) -> w.getName() == null ? "" : w.getName().toLowerCase( Locale.ROOT ) ) );
    return out;
  }

  /** A wizard source opened read-only: the definition it would become, what isn't carried over, what publishing would change. */
  public WizardPreview wizardSource( String domainId ) {
    requireManage();
    Domain domain = wizardDomain( domainId );
    WizardSourceConverter.Conversion c = convertWizardSource( domainId, domain );
    RepublishCheck.Result check = null;
    if ( c.isReadable() ) {
      check = RepublishCheck.check( domain, sources.wizardSources().mondrianSchema( c.getDefinition().getLegacy().getCatalogName() ),
        json.read( json.write( c.getDefinition() ) ) );
    }
    return new WizardPreview( c, check, upgradedDomains().get( domainId ) );
  }

  /**
   * Upgrades a wizard source to a dataset: the definition is stored (owned by the caller, marked as upgraded,
   * with the source's domain, model and catalog ids) and a copy of the original files is kept with it. The
   * source itself is left as it is, so reports keep running on it until the dataset is published. Upgrading
   * an upgraded source returns its dataset, and finishes an upgrade that failed halfway.
   *
   * @throws DatasetApiException NOT_FOUND for an unknown domain or one the wizard didn't make; VALIDATION_FAILED
   *                             when its state can't be read (nothing is stored)
   */
  public StoredDataset upgradeWizardSource( String domainId ) {
    return upgrade( domainId ).getDataset();
  }

  /** What an upgrade did: the dataset, and whether it was created now (not upgraded earlier). */
  public static final class Upgrade {
    private final StoredDataset dataset;
    private final boolean created;

    Upgrade( StoredDataset dataset, boolean created ) {
      this.dataset = dataset;
      this.created = created;
    }

    public StoredDataset getDataset() {
      return dataset;
    }

    public boolean isCreated() {
      return created;
    }
  }

  /** As {@link #upgradeWizardSource}, saying whether the dataset was created now. */
  public Upgrade upgrade( String domainId ) {
    return upgrade( domainId, null );
  }

  /**
   * Upgrades a wizard source. A CSV source's file is loaded again into a table of the dataset's own: the table name the
   * wizard's domain gives isn't trusted (a hand-made domain could name any table). When the file is gone, only an
   * administrator may keep the wizard's loaded table, by naming it in {@code keepTable} after seeing it; a table of the
   * platform's own, or another dataset's, is refused in any case.
   */
  public Upgrade upgrade( String domainId, String keepTable ) {
    requireManage();
    WizardSources wizard = sources.wizardSources();
    synchronized ( UPGRADE_LOCK ) {
      String existing = upgradedDomains().get( domainId );
      if ( existing != null ) {
        StoredDataset s = load( existing );
        if ( wizard.original( existing ).isEmpty() ) {
          keepOriginal( existing, domainId, wizardDomain( domainId ), s.getDefinition().getLegacy().getCatalogName() );
        }
        return new Upgrade( s, false );
      }
      Domain domain = wizardDomain( domainId );
      WizardSourceConverter.Conversion c = convertWizardSource( domainId, domain );
      if ( !c.isReadable() ) {
        throw new DatasetApiException( Code.VALIDATION_FAILED, "", "\"" + c.getName() + "\" can't be upgraded: " + c.getUnreadable()
          + ". It is left as it is.", List.of( new DatasetProblem( "", c.getUnreadable() ) ), null );
      }
      DatasetDefinition d = c.getDefinition();
      d.setId( uniqueId( d.getName() ) );
      d.setOwner( currentUser.get() );
      d.setSchemaVersion( DatasetUpgrades.CURRENT_VERSION );
      d.getLegacy().setUpgradedAt( java.time.Instant.now().toString() );
      FileSource wizardFile = d.getSource() != null && d.getSource().getType() == SourceType.FILE ? d.getSource().getFile() : null;
      String wizardTable = wizardFile == null ? null : wizardFile.getStagingTable();
      String wizardConnection = wizardFile == null ? null : d.getSource().getConnection();
      if ( wizardFile != null ) {
        wizardFile.setStagingTable( null );
        wizardFile.setKeptTable( null );
        d.getSource().setConnection( null );
      }
      StoredDataset created = store.create( d );
      if ( wizardFile != null ) {
        created = loadWizardFile( created, wizardTable, wizardConnection, keepTable );
      }
      keepOriginal( d.getId(), domainId, domain, d.getLegacy().getCatalogName() );
      return new Upgrade( created, true );
    }
  }

  /**
   * A wizard CSV source's file loaded again into the new dataset's own table; when it can't be, the wizard's table kept
   * by an administrator who named it, else the new dataset removed and the upgrade refused.
   */
  private StoredDataset loadWizardFile( StoredDataset created, String wizardTable, String wizardConnection, String keepTable ) {
    String id = created.getDefinition().getId();
    String why;
    try {
      if ( !sources.canStage() ) {
        throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server can't load files into staging tables" );
      }
      return stage( id, created.getVersion() ).getDataset();
    } catch ( DatasetApiException e ) {
      why = e.getMessage();
    }
    boolean admin = permissions.canAdminister();
    boolean keep = admin && wizardTable != null && wizardTable.equals( keepTable ) && wizardConnection != null
      && !platformTable( id, wizardTable );
    if ( keep ) {
      StoredDataset now = load( id );
      DatasetDefinition k = json.read( json.write( now.getDefinition() ) );
      k.getSource().setConnection( wizardConnection );
      k.getSource().getFile().setStagingTable( wizardTable );
      k.getSource().getFile().setKeptTable( wizardTable );
      LOG.warn( "Dataset " + id + ": the wizard's file couldn't be loaded again (" + why + "); " + currentUser.get()
        + " kept its loaded table \"" + wizardTable + "\" on \"" + wizardConnection + "\"" );
      return store.update( k, now.getVersion() );
    }
    store.delete( id, load( id ).getVersion() );
    String table = admin && wizardTable != null && !platformTable( id, wizardTable )
      ? " An administrator can keep the table the wizard loaded, \"" + wizardTable + "\", by naming it (keepTable)." : "";
    throw new DatasetApiException( Code.VALIDATION_FAILED, "source.file", "The wizard source's file can't be loaded again (" + why + ")."
      + table + " Otherwise upload the file to a new dataset.", null, null );
  }

  /** A table the platform keeps, or another dataset's staged table: never kept for a wizard upgrade. */
  static boolean platformTable( String datasetId, String table ) {
    String full = table.toLowerCase( Locale.ROOT ).trim();
    String schema = full.contains( "." ) ? full.substring( 0, full.lastIndexOf( '.' ) ) : "";
    String name = full.substring( full.lastIndexOf( '.' ) + 1 ).replace( "\"", "" );
    if ( schema.contains( "information_schema" ) || schema.startsWith( "system" ) || schema.equals( "pg_catalog" ) || schema.equals( "sys" ) ) {
      return true;
    }
    return name.equals( "datasource" ) || name.startsWith( "qrtz_" ) || name.startsWith( "pentaho_" ) || name.startsWith( "pro_" )
      || name.startsWith( "jcr" ) || name.contains( "audit" ) || name.startsWith( "system_" ) || name.startsWith( "sys_" )
      || ( name.startsWith( "ds_" ) && !org.pentaho.platform.dataaccess.dataset.source.CsvStager.isOwnTable( datasetId, name ) );
  }

  /** The original files of the wizard source a dataset was upgraded from (a zip). */
  public byte[] wizardOriginal( String id ) {
    // The original files hold the source's data or SQL: for those who may change the dataset, not all who may use it.
    requireManage();
    StoredDataset s = writable( id );
    if ( s.getDefinition().getLegacy() == null || s.getDefinition().getLegacy().getUpgradedFrom() == null ) {
      throw new DatasetApiException( Code.NOT_FOUND, "Dataset \"" + id + "\" wasn't upgraded from a Data Source Wizard source" );
    }
    return sources.wizardSources().original( id ).orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND,
      "The original files of \"" + id + "\" weren't kept; upgrade the source again to keep them" ) );
  }

  /** Domain id -> the dataset upgraded from it, for every upgraded dataset (whoever may see it). */
  private Map<String, String> upgradedDomains() {
    Map<String, String> out = new java.util.HashMap<>();
    for ( StoredDataset s : store.list() ) {
      DatasetDefinition.LegacyIds l = s.getDefinition().getLegacy();
      if ( l != null && l.getUpgradedFrom() != null && l.getDomainId() != null ) {
        out.put( l.getDomainId(), s.getDefinition().getId() );
      }
    }
    return out;
  }

  private Domain wizardDomain( String domainId ) {
    Domain domain = domainId == null ? null : sources.wizardSources().domain( domainId );
    if ( domain == null || WizardSourceConverter.kind( domain ) == null ) {
      throw new DatasetApiException( Code.NOT_FOUND, "No Data Source Wizard source with id \"" + domainId + "\"" );
    }
    return domain;
  }

  /**
   * The source converted, keeping the name of the Mondrian catalog the server really has for it: the
   * wizard can leave a stale name on the reporting model, and publishing over the wrong one would leave
   * the source's own catalog (which saved analysis reports open) behind.
   */
  private WizardSourceConverter.Conversion convertWizardSource( String domainId, Domain domain ) {
    WizardSourceConverter.Conversion c = new WizardSourceConverter().convert( domainId, domain );
    if ( c.isReadable() ) {
      WizardSources wizard = sources.wizardSources();
      for ( String name : WizardSourceConverter.catalogNames( domain, WizardSourceConverter.wizardModel( domain ), c.getName() ) ) {
        String schema = wizard.mondrianSchema( name );
        if ( schema != null ) {
          // Again with the catalog, which says what the cube reads where the domain no longer does.
          c = new WizardSourceConverter().convert( domainId, domain, schema );
          if ( c.isReadable() ) {
            c.getDefinition().getLegacy().setCatalogName( name );
          }
          break;
        }
      }
      if ( c.isReadable() ) {
        orientJoins( c );
      }
    }
    return c;
  }

  /**
   * The wizard saved every join as one-to-one, so the converter reads each from the wizard's left table (CWBA-186).
   * Where the database shows the other side is the one that repeats, the join is read from there: the dataset then has
   * the right fact table, and totals across the join aren't counted more than once. Left as it is when both or neither
   * side repeats, or the database can't say.
   */
  private void orientJoins( WizardSourceConverter.Conversion c ) {
    DatasetDefinition d = c.getDefinition();
    if ( d.getSource() == null || d.getSource().getType() != SourceType.TABLES || d.getRelationships().isEmpty() ) {
      return;
    }
    org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter tables;
    try {
      tables = sources.tables();
    } catch ( DatasetApiException e ) {
      return; // this server can't read tables
    }
    for ( DatasetDefinition.Relationship r : d.getRelationships() ) {
      if ( r.getCardinality() == DatasetDefinition.Cardinality.ONE_TO_ONE ) {
        continue;
      }
      boolean reversed = r.getCardinality() == DatasetDefinition.Cardinality.ONE_TO_MANY;
      String manyTable = reversed ? r.getToTable() : r.getFromTable();
      String manyColumn = reversed ? r.getToColumn() : r.getFromColumn();
      String oneTable = reversed ? r.getFromTable() : r.getToTable();
      String oneColumn = reversed ? r.getFromColumn() : r.getToColumn();
      try {
        Boolean oneRepeats = tables.repeats( d.getSource(), oneTable, oneColumn );
        Boolean manyRepeats = tables.repeats( d.getSource(), manyTable, manyColumn );
        if ( Boolean.TRUE.equals( oneRepeats ) && Boolean.FALSE.equals( manyRepeats ) ) {
          r.setFromTable( oneTable );
          r.setFromColumn( oneColumn );
          r.setToTable( manyTable );
          r.setToColumn( manyColumn );
          r.setCardinality( DatasetDefinition.Cardinality.MANY_TO_ONE );
          c.note( "The join of \"" + manyTable + "\" and \"" + oneTable + "\" is read from \"" + oneTable + "\": its " + oneColumn
            + " repeats and " + manyTable + "." + manyColumn + " doesn't, so each " + oneTable + " row looks up its " + manyTable + " row" );
        }
      } catch ( RuntimeException e ) {
        // The driver's own message can be long or show internals: the note says what happened, the log has the rest.
        LOG.warn( "Could not check the direction of the join of " + manyTable + " and " + oneTable + " in wizard source upgrade", e );
        c.note( "The direction of the join of \"" + manyTable + "\" and \"" + oneTable + "\" couldn't be checked in the database ("
          + ( tookTooLong( e ) ? "the check took too long" : "the database refused the check" ) + "): it is read as the wizard listed it" );
      }
    }
  }

  /** Whether a database error was a query stopped for taking too long (some drivers say so only by SQL state). */
  static boolean tookTooLong( Throwable e ) {
    for ( Throwable t = e; t != null; t = t.getCause() ) {
      if ( t instanceof java.sql.SQLTimeoutException ) {
        return true;
      }
      if ( t instanceof java.sql.SQLException ) {
        String state = ( (java.sql.SQLException) t ).getSQLState();
        // HYT00/HYT01: timeout (SQL standard, SQL Server, H2); 57014: query canceled (PostgreSQL, DB2)
        if ( "HYT00".equals( state ) || "HYT01".equals( state ) || "57014".equals( state ) ) {
          return true;
        }
      }
    }
    return false;
  }

  private static String domainName( Domain domain ) {
    org.pentaho.metadata.model.LogicalModel m = domain.getLogicalModels().get( 0 );
    return m.getName() == null ? domain.getId() : m.getName().getString( "en_US" );
  }

  /** The source's XMI and Mondrian schema, zipped, kept with the dataset. */
  private void keepOriginal( String datasetId, String domainId, Domain domain, String catalogName ) {
    WizardSources wizard = sources.wizardSources();
    try {
      java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
      try ( java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream( bytes ) ) {
        String base = domainId.replaceAll( "\\.xmi$", "" ).replaceAll( "[^A-Za-z0-9._ -]", "_" );
        zip.putNextEntry( new java.util.zip.ZipEntry( base + ".xmi" ) );
        zip.write( wizard.xmi( domainId, domain ).getBytes( java.nio.charset.StandardCharsets.UTF_8 ) );
        zip.closeEntry();
        String schema = catalogName == null ? null : wizard.mondrianSchema( catalogName );
        if ( schema != null ) {
          zip.putNextEntry( new java.util.zip.ZipEntry( base + ".mondrian.xml" ) );
          zip.write( schema.getBytes( java.nio.charset.StandardCharsets.UTF_8 ) );
          zip.closeEntry();
        }
      }
      wizard.keepOriginal( datasetId, bytes.toByteArray() );
    } catch ( java.io.IOException | RuntimeException e ) {
      throw new DatasetApiException( Code.INTERNAL, "", "\"" + datasetId + "\" was upgraded, but the source's original files couldn't be "
        + "kept with it; upgrade the source again to finish", null, e );
    }
  }

  /** The dataset, if the caller may see it; otherwise NOT_FOUND, so its existence isn't revealed. */
  private StoredDataset readable( String id ) {
    StoredDataset s = load( id );
    if ( !mayRead( s.getDefinition() ) ) {
      throw notFound( id );
    }
    return s;
  }

  /** The dataset, if the caller may change it. */
  private StoredDataset writable( String id ) {
    StoredDataset s = readable( id );
    DatasetDefinition d = s.getDefinition();
    if ( !isOwnerOrAdmin( d ) && !sharing.canWrite( d.getId() ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "This dataset is shared with you to use, not to change" );
    }
    return s;
  }

  private boolean mayRead( DatasetDefinition d ) {
    return isOwnerOrAdmin( d ) || sharing.canRead( d.getId() );
  }

  private boolean isOwnerOrAdmin( DatasetDefinition d ) {
    String me = currentUser.get();
    return permissions.canAdminister() || ( me != null && me.equals( d.getOwner() ) );
  }

  private static DatasetApiException notFound( String id ) {
    return new DatasetApiException( Code.NOT_FOUND, "No dataset with id \"" + id + "\"" );
  }

  static List<DatasetProblem> problems( DatasetShare share ) {
    List<DatasetProblem> problems = new ArrayList<>();
    if ( share == null ) {
      problems.add( new DatasetProblem( "", "is required" ) );
      return problems;
    }
    List<DatasetShare.Entry> entries = share.getEntries();
    if ( !share.isRestricted() ) {
      if ( !entries.isEmpty() ) {
        problems.add( new DatasetProblem( "entries", "must be empty unless restricted is true" ) );
      }
      return problems;
    }
    if ( entries.size() > DatasetShare.MAX_ENTRIES ) {
      problems.add( new DatasetProblem( "entries", "has more than " + DatasetShare.MAX_ENTRIES + " entries" ) );
      return problems;
    }
    Set<String> seen = new HashSet<>();
    for ( int i = 0; i < entries.size(); i++ ) {
      DatasetShare.Entry e = entries.get( i );
      String at = "entries[" + i + "]";
      if ( e == null ) {
        problems.add( new DatasetProblem( at, "is empty" ) );
        continue;
      }
      String r = e.getRecipient();
      if ( r == null || r.trim().isEmpty() ) {
        problems.add( new DatasetProblem( at + ".recipient", "is required" ) );
      } else if ( r.length() > DatasetShare.MAX_RECIPIENT || r.chars().anyMatch( Character::isISOControl ) || !r.equals( r.trim() ) ) {
        problems.add( new DatasetProblem( at + ".recipient", "is not a valid user or role name" ) );
      }
      if ( e.getType() == null ) {
        problems.add( new DatasetProblem( at + ".type", "is required (USER or ROLE)" ) );
      }
      if ( e.getAccess() == null ) {
        problems.add( new DatasetProblem( at + ".access", "is required (READ or WRITE)" ) );
      }
      if ( r != null && e.getType() != null && !seen.add( e.getType() + ":" + r ) ) {
        problems.add( new DatasetProblem( at, "repeats " + e.getType().name().toLowerCase( Locale.ROOT ) + " \"" + r + "\"" ) );
      }
    }
    return problems;
  }

  private StoredDataset load( String id ) {
    requireValidId( id, "" );
    return store.load( id ).orElseThrow( () -> notFound( id ) );
  }

  private void requireView() {
    if ( !permissions.canView() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "You don't have permission to see datasets" );
    }
  }

  private void requireCertify() {
    if ( !permissions.canCertify() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "You don't have permission to certify datasets" );
    }
  }

  private void requireManage() {
    if ( !permissions.canManage() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "You don't have permission to create or change datasets" );
    }
  }

  private static void requireName( DatasetDefinition d ) {
    if ( d.getName() == null || d.getName().trim().isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "name", "A dataset needs a name",
        List.of( new DatasetProblem( "name", "is required" ) ), null );
    }
  }

  private static void requireValidId( String id, String path ) {
    if ( !DatasetPaths.isValidId( id ) ) {
      throw new DatasetApiException( Code.INVALID_DEFINITION, path,
        "\"" + id + "\" is not a valid dataset id (letters, digits, '.', '-' and '_'; starts with a letter or digit)", null, null );
    }
  }

  private static void requireVersion( String expectedVersion ) {
    if ( expectedVersion == null || expectedVersion.isEmpty() ) {
      throw new DatasetApiException( Code.VERSION_REQUIRED,
        "Say which version you are changing: send the ETag from your last read as If-Match" );
    }
  }

  /** A readable, unused id from a name. */
  String uniqueId( String name ) {
    String base = slug( name );
    String id = base;
    for ( int n = 2; store.load( id ).isPresent(); n++ ) {
      id = base + "-" + n;
    }
    return id;
  }

  static String slug( String name ) {
    String s = java.text.Normalizer.normalize( name, java.text.Normalizer.Form.NFKD )
      .replaceAll( "\\p{M}", "" )
      .toLowerCase( Locale.ROOT )
      .replaceAll( "[^a-z0-9]+", "-" )
      .replaceAll( "^-+|-+$", "" );
    if ( s.length() > MAX_GENERATED_ID ) {
      s = s.substring( 0, MAX_GENERATED_ID ).replaceAll( "-+$", "" );
    }
    return s.isEmpty() ? "dataset" : s;
  }
}
