/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.model;

import org.pentaho.agilebi.modeler.BaseModelerWorkspaceHelper;
import org.pentaho.agilebi.modeler.ColumnBackedNode;
import org.pentaho.agilebi.modeler.ModelerException;
import org.pentaho.agilebi.modeler.ModelerPerspective;
import org.pentaho.agilebi.modeler.ModelerWorkspace;
import org.pentaho.agilebi.modeler.nodes.AvailableField;
import org.pentaho.agilebi.modeler.nodes.AvailableTable;
import org.pentaho.agilebi.modeler.nodes.DimensionMetaData;
import org.pentaho.agilebi.modeler.nodes.HierarchyMetaData;
import org.pentaho.agilebi.modeler.nodes.LevelMetaData;
import org.pentaho.agilebi.modeler.nodes.MainModelNode;
import org.pentaho.agilebi.modeler.nodes.MeasureMetaData;
import org.pentaho.agilebi.modeler.nodes.RelationalModelNode;
import org.pentaho.agilebi.modeler.nodes.TimeRole;
import org.pentaho.agilebi.modeler.strategy.StarSchemaAutoModelStrategy;
import org.pentaho.di.core.Props;
import org.pentaho.metadata.automodel.PhysicalTableImporter;
import org.pentaho.metadata.model.Category;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.model.IPhysicalColumn;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.LogicalRelationship;
import org.pentaho.metadata.model.LogicalTable;
import org.pentaho.metadata.model.SqlPhysicalColumn;
import org.pentaho.metadata.model.SqlPhysicalModel;
import org.pentaho.metadata.model.SqlPhysicalTable;
import org.pentaho.metadata.model.concept.types.AggregationType;
import org.pentaho.metadata.model.concept.types.DataType;
import org.pentaho.metadata.model.concept.types.FieldType;
import org.pentaho.metadata.model.concept.types.TargetColumnType;
import org.pentaho.metadata.model.concept.types.LocaleType;
import org.pentaho.metadata.model.concept.types.LocalizedString;
import org.pentaho.metadata.model.concept.types.RelationshipType;
import org.pentaho.metadata.model.concept.types.TargetTableType;
import org.pentaho.metadata.model.olap.OlapDimension;
import org.pentaho.metadata.model.olap.OlapHierarchy;
import org.pentaho.metadata.model.olap.OlapHierarchyLevel;
import org.pentaho.metadata.model.olap.OlapDimensionUsage;
import org.pentaho.metadata.model.olap.OlapCube;
import org.pentaho.metadata.util.MondrianModelExporter;
import org.pentaho.metadata.util.Util;
import org.pentaho.metadata.util.XmiParser;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Aggregation;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Dimension;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.LegacyIds;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Measure;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Model;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns a dataset definition into what Pentaho's report tools read: a metadata domain (XMI) for
 * Interactive Reports and Report Designer, and a Mondrian schema for Analyzer.
 * <p>
 * The domain is built from the definition alone (no database is read), then the Agile BI modeler
 * produces the reporting and analysis models from it, exactly as the Data Source Wizard did, so the
 * report tools see the same shape. The definition's model gives the dimensions and measures; a
 * definition without one gets the modeler's automatic suggestion ({@link #suggest}).
 * <p>
 * The output depends only on the definition, the source and the ids: generating it again gives the
 * same bytes.
 */
public class DatasetModelGenerator {

  static final String LOCALE = "en_US";
  private static final String PHYSICAL_TABLE_ID = "PT_DATASET";
  private static final String INLINE_SQL_TABLE_ID = "INLINE_SQL_1";

  /** What publishing stores: the domain, its XMI, and the Mondrian schema (null when the model has no measures). */
  public static final class Generated {
    private final Domain domain;
    private final String xmi;
    private final String mondrianSchema;
    private final PublishedIds ids;
    private final List<String> warnings;

    Generated( Domain domain, String xmi, String mondrianSchema, PublishedIds ids, List<String> warnings ) {
      this.domain = domain;
      this.xmi = xmi;
      this.mondrianSchema = mondrianSchema;
      this.ids = ids;
      this.warnings = List.copyOf( warnings );
    }

    /** What was published differently from the definition, such as a time dimension published as a plain one. */
    public List<String> getWarnings() {
      return warnings;
    }

    public Domain getDomain() {
      return domain;
    }

    public String getXmi() {
      return xmi;
    }

    /** The Mondrian schema, or null when there is nothing to analyse (no measures). */
    public String getMondrianSchema() {
      return mondrianSchema;
    }

    public PublishedIds getIds() {
      return ids;
    }
  }

  /**
   * Generates the domain and schema.
   *
   * @throws DatasetApiException VALIDATION_FAILED when the model names a column the dataset doesn't keep
   */
  public Generated generate( DatasetDefinition d, PhysicalSource source, PublishedIds ids ) {
    return generate( d, source, ids, null );
  }

  /** Report users' access to a published model when the dataset isn't shared with a list: every signed-in user may read it. */
  public static org.pentaho.metadata.model.concept.security.Security everyone() {
    org.pentaho.metadata.model.concept.security.Security s = new org.pentaho.metadata.model.concept.security.Security();
    s.putOwnerRights( new org.pentaho.metadata.model.concept.security.SecurityOwner(
      org.pentaho.metadata.model.concept.security.SecurityOwner.OwnerType.ROLE, "Authenticated" ), READ_RIGHTS );
    return s;
  }

  /** Read, write, update, delete and manage: for those who may change the dataset. */
  public static final int ALL_RIGHTS = 31;
  /** Read: list and query the model in reports (the platform checks PERM_EXECUTE). */
  public static final int READ_RIGHTS = 1;

  /**
   * As above, with who may use the published models in reports (the metadata "security" property the platform checks
   * before listing or querying a model); null for {@link #everyone()}, as the Data Source Wizard did.
   */
  public Generated generate( DatasetDefinition d, PhysicalSource source, PublishedIds ids,
                             org.pentaho.metadata.model.concept.security.Security access ) {
    ModelerWorkspace ws = workspace( d, source, ids );
    List<String> warnings = new ArrayList<>();
    Model model = d.getModel();
    boolean empty = model == null || ( model.getDimensions().isEmpty() && model.getMeasures().isEmpty() );
    if ( empty && source.isSnowflake() ) {
      // The modeler's own suggestion can't publish a snowflake's further tables; published as an explicit model, it can.
      model = suggest( d, source );
      empty = false;
    }
    // A snowflake's dimensions beyond the tables the fact table joins are added after the modeler (it can't make them).
    List<SnowflakeDimensions.Plan> snowflake = empty ? List.of() : SnowflakeDimensions.plan( source, model );
    try {
      if ( empty ) {
        helper( ws ).autoModelFlat( ws );
        dropKeys( ws, source );
      } else {
        apply( ws, d, source, model, warnings, snowflake );
      }
      // The reporting model's category of fields (Interactive Reports, Report Designer), as the wizard made it.
      helper( ws ).autoModelRelationalFlat( ws );
      helper( ws ).populateDomain( ws );
    } catch ( ModelerException e ) {
      throw new DatasetApiException( Code.INTERNAL, "", "The model could not be generated: " + e.getMessage(), null, e );
    }
    Domain domain = ws.getDomain();
    domain.setId( ids.getDomainId() ); // the modeler names the domain after the model; the wizard set it back too
    LogicalModel analysis = ws.getLogicalModel( ModelerPerspective.ANALYSIS );
    LogicalModel reporting = ws.getLogicalModel( ModelerPerspective.REPORTING );
    // The modeler names the models MODEL_1 and MODEL_1_OLAP; a dataset keeps the ids it was first published with.
    if ( reporting != null ) {
      reporting.setId( ids.getModelId() );
    }
    if ( analysis != null && analysis != reporting ) {
      analysis.setId( ids.getModelId() + BaseModelerWorkspaceHelper.OLAP_SUFFIX );
    }
    boolean olap = analysis != null && hasMeasures( ws );
    if ( olap && RowSecurity.secured( d ) ) {
      // Row rules are kept in the reporting model only: an Analyzer cube would show every row to everyone.
      olap = false;
      warnings.add( "Not offered to Analyzer: the dataset's row security applies to reports, and Analyzer would show every row" );
    }
    if ( RowSecurity.secured( d ) ) {
      List<String> attributes = new ArrayList<>();
      d.getSecurity().getRules().stream().filter( r -> r.getAttribute() != null && !r.getAttribute().trim().isEmpty() )
        .forEach( r -> attributes.add( r.getAttribute().trim() ) );
      if ( !attributes.isEmpty() ) {
        // The platform makes the whole constraint FALSE() for a session missing an attribute it names.
        warnings.add( "Everyone who uses this dataset needs the user attribute " + String.join( ", ", attributes )
          + " in their session: without it they see no rows, whatever role rules grant them (and for a rule on a number "
          + "column, the attribute must be a number)" );
      }
    }
    if ( olap ) {
      addSnowflakeDimensions( ws.getDomain(), analysis, snowflake, source, d, warnings );
    }
    for ( LogicalModel m : domain.getLogicalModels() ) {
      m.setProperty( "AGILE_BI_GENERATED_SCHEMA", "TRUE" );
      m.setProperty( "WIZARD_GENERATED_SCHEMA", "TRUE" );
      // Without it, only administrators may list or query the model (the platform's hasAccess reads it).
      m.setProperty( org.pentaho.metadata.model.concept.Concept.SECURITY_PROPERTY, access != null ? access : everyone() );
    }
    if ( reporting != null ) {
      dropKeys( reporting, source );
      keepLegacyIds( reporting, d, source );
      // Calculated measures as formula fields, so reports total them as Analyzer does (CWBA-74).
      Calculations.addToReporting( reporting, d, source, tableIds( source ) );
      // Who sees which rows, as a metadata constraint every report query adds (CWBA-75).
      RowSecurity.apply( reporting, d, source, tableIds( source ) );
    }
    if ( reporting != null && d.getDescription() != null && !d.getDescription().trim().isEmpty() ) {
      reporting.setDescription( new LocalizedString( LOCALE, d.getDescription().trim() ) );
    }
    String mondrian = null;
    if ( olap ) {
      analysis.setProperty( "MondrianCatalogRef", ids.getCatalogName() );
      if ( analysis != reporting ) {
        keepUpgradedCube( analysis, d );
      }
      try {
        mondrian = new MondrianModelExporter( analysis, LOCALE ).createMondrianModelXML();
        if ( !source.getJoins().isEmpty() ) {
          mondrian = degenerateFactDimensions( mondrian );
        }
        // A snowflake's hierarchies, written over the table the fact table joins, read their chain of tables.
        mondrian = SnowflakeDimensions.rewrite( mondrian, snowflake );
        // A table used under several names gives each dimension its own alias (CWBA-187).
        mondrian = SnowflakeDimensions.aliases( mondrian, source, model );
        // Calculated columns as SQL expressions, calculated measures as calculated members (CWBA-74).
        mondrian = Calculations.rewrite( mondrian, d, source );
        if ( org.pentaho.platform.dataaccess.dataset.source.DataServices.isLive( d.getSource() ) ) {
          // A data service answers one table, no subqueries (CWBA-197): Mondrian counts a level's members with one
          // unless the level says roughly how many it has.
          mondrian = approximateLevels( mondrian );
        }
      } catch ( Exception e ) {
        throw new DatasetApiException( Code.INTERNAL, "", "The Mondrian schema could not be generated: " + e.getMessage(), null, e );
      }
    } else if ( analysis != null ) {
      domain.getLogicalModels().remove( analysis );
    }
    return new Generated( domain, xmi( domain ), mondrian, ids, warnings );
  }

  /** Rough member counts for a data service's levels; Mondrian then reads their members without counting them first. */
  static final int LIVE_LEVEL_ROWS = 100;

  static String approximateLevels( String schema ) {
    return schema.replaceAll( "<Level (?![^>]*\\bapproxRowCount=)", "<Level approxRowCount=\"" + LIVE_LEVEL_ROWS + "\" " );
  }

  /** The Agile BI modeler's suggestion for a definition: every column a dimension, numeric columns also summed. */
  public Model suggest( DatasetDefinition d, PhysicalSource source ) {
    ModelerWorkspace ws = workspace( d, source, PublishedIds.of( d ) );
    try {
      helper( ws ).autoModelFlat( ws );
      dropKeys( ws, source );
    } catch ( ModelerException e ) {
      throw new DatasetApiException( Code.INTERNAL, "", "No model could be suggested: " + e.getMessage(), null, e );
    }
    // A field back to its definition column: by its table and column.
    List<String> tableIds = tableIds( source );
    Map<String, String> byPhysical = new HashMap<>();
    for ( int i = 0; i < source.getTables().size(); i++ ) {
      String tableId = tableIds.get( i );
      source.getTables().get( i ).getColumns().forEach( ( name, column ) -> byPhysical.put( tableId + "\u0000" + column, name ) );
    }
    Model model = new Model();
    for ( DimensionMetaData dm : ws.getModel().getDimensions() ) {
      Dimension dim = new Dimension();
      dim.setName( dm.getName() );
      dim.setTime( dm.isTimeDimension() );
      for ( HierarchyMetaData h : dm ) {
        for ( LevelMetaData level : h ) {
          dim.getLevels().add( byPhysical.get( fieldKey( level.getLogicalColumn() ) ) );
        }
      }
      model.getDimensions().add( dim );
    }
    for ( MeasureMetaData mm : ws.getModel().getMeasures() ) {
      Measure m = new Measure();
      m.setName( mm.getName() );
      m.setColumn( byPhysical.get( fieldKey( mm.getLogicalColumn() ) ) );
      m.setAggregation( aggregation( mm.getDefaultAggregation() ) );
      model.getMeasures().add( m );
    }
    return model;
  }

  // ------------------------------------------------------------------------------------------------
  // The domain the modeler starts from: the physical tables, their logical tables, and the joins.

  private ModelerWorkspace workspace( DatasetDefinition d, PhysicalSource source, PublishedIds ids ) {
    if ( !Props.isInitialized() ) {
      Props.init( Props.TYPE_PROPERTIES_EMPTY ); // the metadata layer reads its id prefixes from Kettle's settings
    }
    Domain domain = new Domain();
    domain.setId( ids.getDomainId() );
    domain.setLocales( new ArrayList<>( List.of( new LocaleType( LOCALE, "English (US)" ) ) ) );

    SqlPhysicalModel physical = new SqlPhysicalModel();
    physical.setId( source.getConnection() );
    physical.setDatasource( source.getDataSource() );
    domain.addPhysicalModel( physical );
    LogicalModel logical = new LogicalModel();
    logical.setId( ids.getModelId() );
    logical.setPhysicalModel( physical );
    domain.addLogicalModel( logical );

    Map<String, Column> byName = new HashMap<>();
    for ( Column c : PhysicalSource.kept( d ) ) {
      byName.put( c.getName(), c );
    }
    boolean single = source.getTables().size() == 1;
    List<String> tableIds = tableIds( source );
    Map<PhysicalSource.Table, LogicalTable> logicalTables = new HashMap<>();
    SqlPhysicalTable factTable = null;
    for ( int i = 0; i < source.getTables().size(); i++ ) {
      PhysicalSource.Table t = source.getTables().get( i );
      SqlPhysicalTable table = new SqlPhysicalTable( physical );
      table.setId( tableIds.get( i ) );
      if ( t.getSql() != null ) {
        table.setTargetTableType( TargetTableType.INLINE_SQL );
        table.setTargetTable( t.getSql() );
      } else {
        if ( t.getSchema() != null ) {
          table.setTargetSchema( t.getSchema() );
        }
        table.setTargetTable( t.getName() );
      }
      String tableLabel = single ? ids.getCatalogName() : PhysicalTableImporter.beautifyName( t.getAlias() != null ? t.getAlias() : t.getName() );
      table.setName( new LocalizedString( LOCALE, tableLabel ) );
      for ( Map.Entry<String, String> e : t.getColumns().entrySet() ) {
        Column c = byName.get( e.getKey() );
        org.pentaho.platform.dataaccess.dataset.expression.Expression formula = t.getFormulas().get( e.getValue() );
        SqlPhysicalColumn pc = column( table, e.getValue(), label( c ), dataType( c.getType() ) );
        if ( formula != null ) {
          // A calculated column (CWBA-74): a Pentaho Metadata formula over the table's columns, worked out on each row.
          pc.setTargetColumn( formula.toOpenFormula( n -> "[" + t.formulaInput( n ) + "]" ) );
          pc.setTargetColumnType( TargetColumnType.OPEN_FORMULA );
          pc.setFieldType( c.getType() == ColumnType.INTEGER || c.getType() == ColumnType.DECIMAL ? FieldType.FACT : FieldType.DIMENSION );
        }
        describe( pc, c.getDescription(), c.getSynonyms() );
        if ( c.getFormat() != null && !c.getFormat().trim().isEmpty() ) {
          pc.setProperty( "mask", c.getFormat().trim() );
        }
      }
      for ( String key : t.getKeys() ) {
        column( table, key, key, DataType.UNKNOWN );
      }
      physical.addPhysicalTable( table );
      if ( t.isFact() ) {
        table.setProperty( "FACT_TABLE", Boolean.TRUE ); // where the modeler puts the cube
        factTable = table;
      }

      LogicalTable lt = new LogicalTable( logical, table );
      lt.setName( new LocalizedString( LOCALE, tableLabel ) );
      lt.setId( Util.proposeSqlBasedLogicalTableId( LOCALE, lt, table ) );
      for ( IPhysicalColumn pc : table.getPhysicalColumns() ) {
        LogicalColumn lc = new LogicalColumn();
        lc.setPhysicalColumn( pc );
        lc.setLogicalTable( lt );
        // A calculated column's target is its formula: its id comes from its own id instead.
        lc.setId( t.getFormulas().containsKey( pc.getId() ) ? "LC_" + table.getId().replaceFirst( "^PT_", "" ) + "_" + pc.getId()
          : Util.proposeSqlBasedLogicalColumnId( LOCALE, lt, (SqlPhysicalColumn) pc ) );
        lt.addLogicalColumn( lc );
      }
      logical.addLogicalTable( lt );
      logicalTables.put( t, lt );
    }
    for ( PhysicalSource.Join j : source.getJoins() ) {
      LogicalTable from = logicalTables.get( j.getFrom() );
      LogicalTable to = logicalTables.get( j.getTo() );
      LogicalRelationship r = new LogicalRelationship( logical, from, to, logicalColumn( from, j.getFromColumn() ),
        logicalColumn( to, j.getToColumn() ) );
      r.setRelationshipType( j.isOuter() ? RelationshipType._0_1 : RelationshipType._N_1 );
      logical.addLogicalRelationship( r );
    }

    Helper helper = new Helper();
    ModelerWorkspace ws = new ModelerWorkspace( helper );
    ws.setDomain( domain );
    ws.setModelName( ids.getCatalogName() );
    ws.setRelationalModelName( ids.getCatalogName() );
    if ( factTable != null ) {
      ws.getAvailableTables().setFactTable( factTable );
      // After setDomain, which picks the multi-table strategy (no analysis model): a star's suggestion is the wizard's.
      helper.setAutoModelStrategy( new StarSchemaAutoModelStrategy( LOCALE ) );
    }
    return ws;
  }

  /** The physical tables' ids: as the wizard named a single table or query; PT_<table> with several. */
  static List<String> tableIds( PhysicalSource source ) {
    List<String> ids = new ArrayList<>();
    for ( PhysicalSource.Table t : source.getTables() ) {
      String id = t.getSql() != null ? INLINE_SQL_TABLE_ID
        : source.getTables().size() == 1 ? PHYSICAL_TABLE_ID : Util.getPhysicalTableIdPrefix() + Util.toId( t.getAlias() != null ? t.getAlias() : t.getName() );
      String unique = id;
      for ( int n = 2; ids.contains( unique ); n++ ) {
        unique = id + "_" + n;
      }
      ids.add( unique );
    }
    return ids;
  }

  private static SqlPhysicalColumn column( SqlPhysicalTable table, String name, String label, DataType type ) {
    SqlPhysicalColumn pc = new SqlPhysicalColumn( table );
    pc.setId( name );
    pc.setTargetColumn( name );
    pc.setFieldType( FieldType.guessFieldType( name ) );
    pc.setAggregationType( AggregationType.NONE );
    pc.setName( new LocalizedString( LOCALE, label ) );
    pc.setDataType( type );
    table.getPhysicalColumns().add( pc );
    return pc;
  }

  /** A column's description and synonyms (CWBA-74), which the metadata layer and the tools reading it show. */
  static void describe( org.pentaho.metadata.model.concept.IConcept c, String description, List<String> synonyms ) {
    if ( description != null && !description.trim().isEmpty() ) {
      c.setDescription( new LocalizedString( LOCALE, description.trim() ) );
    }
    String joined = synonymList( synonyms );
    if ( joined != null ) {
      c.setProperty( SYNONYMS, joined );
    }
  }

  /** The property, and Mondrian annotation, that hold a field's other names (comma separated). */
  static final String SYNONYMS = "synonyms";

  static String synonymList( List<String> synonyms ) {
    if ( synonyms == null ) {
      return null;
    }
    List<String> kept = new ArrayList<>();
    synonyms.stream().filter( x -> x != null && !x.trim().isEmpty() ).forEach( x -> kept.add( x.trim() ) );
    return kept.isEmpty() ? null : String.join( ", ", kept );
  }

  private static LogicalColumn logicalColumn( LogicalTable t, String physical ) {
    for ( LogicalColumn c : t.getLogicalColumns() ) {
      if ( c.getPhysicalColumn().getId().equals( physical ) ) {
        return c;
      }
    }
    throw new IllegalStateException( "No column " + physical + " in " + t.getId() );
  }

  /** Whether a modeler field reads a column only joins use. */
  private static boolean isKey( PhysicalSource source, List<String> tableIds, LogicalColumn c ) {
    if ( c == null ) {
      return false;
    }
    IPhysicalColumn pc = c.getPhysicalColumn();
    for ( int i = 0; i < source.getTables().size(); i++ ) {
      if ( tableIds.get( i ).equals( pc.getPhysicalTable().getId() ) && source.getTables().get( i ).getKeys().contains( pc.getId() ) ) {
        return true;
      }
    }
    return false;
  }

  /** Takes join-only columns out of what the modeler suggested: they are there for the joins, not for people. */
  private static void dropKeys( ModelerWorkspace ws, PhysicalSource source ) {
    List<String> ids = tableIds( source );
    ws.getModel().getMeasures().removeIf( m -> isKey( source, ids, m.getLogicalColumn() ) );
    ws.getModel().getDimensions().removeIf( dm -> {
      for ( HierarchyMetaData h : dm ) {
        h.removeIf( level -> isKey( source, ids, level.getLogicalColumn() ) );
      }
      dm.removeIf( h -> h.isEmpty() );
      return dm.isEmpty();
    } );
  }

  /** Takes join-only columns out of the reporting model's categories (what Interactive Reports lists). */
  private static void dropKeys( LogicalModel reporting, PhysicalSource source ) {
    List<String> ids = tableIds( source );
    for ( Category c : reporting.getCategories() ) {
      c.getLogicalColumns().removeIf( lc -> isKey( source, ids, lc ) );
    }
  }

  /**
   * A dataset upgraded from a Data Source Wizard source (CWBA-64) keeps the wizard's ids of the reporting
   * categories and fields, which saved reports name: each field by the table and source column it reads.
   */
  static void keepLegacyIds( LogicalModel reporting, DatasetDefinition d, PhysicalSource source ) {
    LegacyIds legacy = d.getLegacy();
    if ( legacy == null || ( legacy.getColumnIds().isEmpty() && legacy.getCategoryIds().isEmpty() ) ) {
      return;
    }
    Map<String, String> columnIds = new HashMap<>();
    legacy.getColumnIds().forEach( c -> columnIds.put( legacyKey( c.getTable(), c.getSourceName() ), c.getId() ) );
    Map<String, String> categoryIds = new HashMap<>();
    legacy.getCategoryIds().forEach( c -> categoryIds.put( c.getTable() == null ? "" : c.getTable(), c.getId() ) );
    // A field's physical column -> the definition column, as suggest() maps them; then the definition column's key.
    Map<String, Column> byName = new HashMap<>();
    d.getColumns().forEach( c -> byName.put( c.getName(), c ) );
    List<String> tableIds = tableIds( source );
    Map<String, String> keyByPhysical = new HashMap<>();
    Map<String, String> tableByPhysicalTable = new HashMap<>();
    boolean single = source.getTables().size() == 1;
    for ( int i = 0; i < source.getTables().size(); i++ ) {
      String tableId = tableIds.get( i );
      source.getTables().get( i ).getColumns().forEach( ( name, column ) -> {
        Column c = byName.get( name );
        if ( c != null ) {
          keyByPhysical.put( tableId + "\u0000" + column, legacyKey( single ? null : c.getTable(),
            c.getSourceName() != null ? c.getSourceName() : c.getName() ) );
          tableByPhysicalTable.putIfAbsent( tableId, single || c.getTable() == null ? "" : c.getTable() );
        }
      } );
    }
    java.util.function.Consumer<LogicalColumn> rename = lc -> {
      String id = columnIds.get( keyByPhysical.get( fieldKey( lc ) ) );
      if ( id != null ) {
        lc.setId( id );
      }
    };
    reporting.getLogicalTables().forEach( t -> t.getLogicalColumns().forEach( rename ) );
    for ( Category c : reporting.getCategories() ) {
      c.getLogicalColumns().forEach( rename );
      String table = c.getLogicalColumns().isEmpty() ? null
        : tableByPhysicalTable.get( c.getLogicalColumns().get( 0 ).getPhysicalColumn().getPhysicalTable().getId() );
      String id = table == null ? null : categoryIds.get( table );
      if ( id != null ) {
        c.setId( id );
      }
    }
  }

  private static String legacyKey( String table, String sourceName ) {
    return ( table == null ? "" : table ) + "\u0000" + sourceName;
  }

  // ------------------------------------------------------------------------------------------------
  // The definition's model, as modeler dimensions and measures.

  private static void apply( ModelerWorkspace ws, DatasetDefinition d, PhysicalSource source, Model model,
                             List<String> warnings, List<SnowflakeDimensions.Plan> later ) {
    java.util.Set<Integer> skip = new java.util.HashSet<>();
    later.forEach( p -> skip.add( p.index ) );
    Map<String, AvailableField> fields = new HashMap<>();
    for ( AvailableTable table : ws.getAvailableTables().getAsAvailableTablesList() ) {
      for ( AvailableField f : table.getAvailableFields() ) {
        fields.put( f.getPhysicalColumn().getPhysicalTable().getId() + "\u0000" + f.getPhysicalColumn().getId(), f );
      }
    }
    // A definition column's field: its table's id, then its column in that table.
    List<String> tableIds = tableIds( source );
    Map<String, String> physical = new HashMap<>();
    for ( int i = 0; i < source.getTables().size(); i++ ) {
      String tableId = tableIds.get( i );
      source.getTables().get( i ).getColumns().forEach( ( name, column ) -> physical.put( name, tableId + "\u0000" + column ) );
    }
    List<DatasetProblem> problems = new ArrayList<>();
    MainModelNode main = ws.getModel();
    for ( int i = 0; i < model.getDimensions().size(); i++ ) {
      Dimension dim = model.getDimensions().get( i );
      if ( skip.contains( i ) ) {
        // Added after the modeler; its levels must still be columns the dataset keeps.
        for ( int j = 0; j < dim.getLevels().size(); j++ ) {
          field( fields, physical, dim.getLevels().get( j ), "model.dimensions[" + i + "].levels[" + j + "]", problems );
        }
        continue;
      }
      DimensionMetaData dm = new DimensionMetaData( dim.getName() );
      HierarchyMetaData h = new HierarchyMetaData( dim.getName() );
      h.setParent( dm );
      dm.add( h );
      List<TimeRole> roles = dim.isTime() ? timeRoles( d, dim ) : null;
      if ( dim.isTime() && roles == null ) {
        warnings.add( "Dimension \"" + dim.getName() + "\" was published as a plain dimension: name its levels' columns "
          + "after years, quarters, months, weeks or days (or end with a date column) to make it a time dimension" );
      }
      dm.setTimeDimension( roles != null );
      for ( int j = 0; j < dim.getLevels().size(); j++ ) {
        AvailableField f = field( fields, physical, dim.getLevels().get( j ), "model.dimensions[" + i + "].levels[" + j + "]", problems );
        if ( f != null ) {
          ColumnBackedNode node = ws.createColumnBackedNode( f, ModelerPerspective.ANALYSIS );
          LevelMetaData level = ws.createLevelForParentWithNode( h, node );
          level.setName( columnLabel( d, dim.getLevels().get( j ) ) );
          if ( roles != null ) {
            level.setDataRole( roles.get( j ) );
          }
          h.add( level );
        }
      }
      main.getDimensions().add( dm );
    }
    for ( int i = 0; i < model.getMeasures().size(); i++ ) {
      Measure m = model.getMeasures().get( i );
      if ( m.isCalculated() ) {
        continue; // worked out from the other measures, after the modeler (Calculations)
      }
      AvailableField f = field( fields, physical, m.getColumn(), "model.measures[" + i + "].column", problems );
      if ( f != null ) {
        MeasureMetaData mm = ws.createMeasureForNode( f );
        mm.setName( m.getName() );
        mm.setDefaultAggregation( aggregationType( m.getAggregation() ) );
        if ( m.getFormat() != null && !m.getFormat().trim().isEmpty() ) {
          mm.setFormat( m.getFormat().trim() );
        }
        main.getMeasures().add( mm );
      }
    }
    if ( !problems.isEmpty() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, problems.get( 0 ).getPath(),
        "The model can't be published: " + problems.get( 0 ), problems, null );
    }
  }

  /**
   * The modeler field of a definition column. Fields are keyed by table column (the physical column's
   * id); {@code physical} maps the definition's column names to those.
   */
  private static AvailableField field( Map<String, AvailableField> fields, Map<String, String> physical, String column,
                                       String path, List<DatasetProblem> problems ) {
    String target = column == null ? null : physical.get( column );
    AvailableField f = target == null ? null : fields.get( target );
    if ( f == null ) {
      problems.add( new DatasetProblem( path, "names \"" + column + "\", which isn't a kept column of the dataset" ) );
    }
    return f;
  }

  /** CWBA-1051: the format that shows a whole number as it is, without thousands separators. */
  public static final String AS_IS = "0";

  /**
   * CWBA-1051: gives whole-number join keys and Year levels without a format the format "0", so reports, dashboards and
   * analyses show 25722 and 2024 rather than 25,722 and 2,024. A join key is a column a relationship joins on; a Year
   * level is a time dimension's level of type Year. A column with a format of its own keeps it. Returns the columns
   * given the format.
   */
  public static List<String> showKeysAndYearsAsIs( DatasetDefinition d ) {
    java.util.Set<String> joined = new java.util.HashSet<>();
    java.util.Set<String> joinedNames = new java.util.HashSet<>();
    for ( DatasetDefinition.Relationship r : d.getRelationships() ) {
      joined.add( joinColumn( r.getFromTable(), r.getFromColumn() ) );
      joined.add( joinColumn( r.getToTable(), r.getToColumn() ) );
      joinedNames.add( joinColumn( null, r.getFromColumn() ) );
      joinedNames.add( joinColumn( null, r.getToColumn() ) );
    }
    java.util.Set<String> years = new java.util.HashSet<>();
    if ( d.getModel() != null ) {
      for ( Dimension dim : d.getModel().getDimensions() ) {
        List<TimeRole> roles = dim.isTime() ? timeRoles( d, dim ) : null;
        for ( int j = 0; roles != null && j < roles.size(); j++ ) {
          if ( roles.get( j ) == TimeRole.YEARS ) {
            years.add( dim.getLevels().get( j ) );
          }
        }
      }
    }
    List<String> given = new ArrayList<>();
    for ( Column c : d.getColumns() ) {
      boolean noFormat = c.getFormat() == null || c.getFormat().trim().isEmpty();
      String source = c.getSourceName() != null ? c.getSourceName() : c.getName();
      // a column without a table belongs to the source's only table
      boolean key = c.getTable() != null ? joined.contains( joinColumn( c.getTable(), source ) ) : joinedNames.contains( joinColumn( null, source ) );
      if ( noFormat && c.getType() == ColumnType.INTEGER && !c.isCalculated() && ( key || years.contains( c.getName() ) ) ) {
        c.setFormat( AS_IS );
        given.add( c.getName() );
      }
    }
    return given;
  }

  private static String joinColumn( String table, String column ) {
    return ( table == null ? "" : table ).toLowerCase( java.util.Locale.ROOT ) + "." + ( column == null ? "" : column ).toLowerCase( java.util.Locale.ROOT );
  }

  /**
   * The time type of each level of a time dimension, from its column's name (year, quarter, month…),
   * or days for a date column at the bottom; null when a level can't be told, since Mondrian
   * refuses a time dimension with an untyped level.
   */
  static List<TimeRole> timeRoles( DatasetDefinition d, Dimension dim ) {
    List<TimeRole> roles = new ArrayList<>();
    for ( int j = 0; j < dim.getLevels().size(); j++ ) {
      String name = dim.getLevels().get( j );
      TimeRole role = timeRole( name == null ? "" : name.toLowerCase( java.util.Locale.ROOT ) );
      if ( role == null && j == dim.getLevels().size() - 1 ) {
        ColumnType type = columnType( d, name );
        role = type == ColumnType.DATE || type == ColumnType.TIMESTAMP ? TimeRole.DAYS : null;
      }
      if ( role == null ) {
        return null;
      }
      roles.add( role );
    }
    return roles.isEmpty() ? null : roles;
  }

  private static TimeRole timeRole( String n ) {
    if ( n.contains( "half" ) ) {
      return TimeRole.HALFYEARS;
    } else if ( n.contains( "year" ) ) {
      return TimeRole.YEARS;
    } else if ( n.contains( "quarter" ) || n.contains( "qtr" ) ) {
      return TimeRole.QUARTERS;
    } else if ( n.contains( "month" ) ) {
      return TimeRole.MONTHS;
    } else if ( n.contains( "week" ) ) {
      return TimeRole.WEEKS;
    } else if ( n.contains( "day" ) || n.contains( "date" ) ) {
      return TimeRole.DAYS;
    } else if ( n.contains( "hour" ) ) {
      return TimeRole.HOURS;
    } else if ( n.contains( "minute" ) ) {
      return TimeRole.MINUTES;
    } else if ( n.contains( "second" ) ) {
      return TimeRole.SECONDS;
    }
    return null;
  }

  private static ColumnType columnType( DatasetDefinition d, String name ) {
    for ( Column c : d.getColumns() ) {
      if ( c.getName().equals( name ) ) {
        return c.getType();
      }
    }
    return null;
  }

  private static String columnLabel( DatasetDefinition d, String name ) {
    for ( Column c : d.getColumns() ) {
      if ( c.getName().equals( name ) ) {
        return label( c );
      }
    }
    return name;
  }

  /**
   * Adds a snowflake's further dimensions to the analysis model the modeler made: each hierarchy over the table the fact
   * table joins (keyed by that join), its levels on the tables beyond, and used by the cube. Their schema is rewritten
   * after export to read the chain of tables ({@link SnowflakeDimensions#rewrite}).
   */
  @SuppressWarnings( "unchecked" )
  private static void addSnowflakeDimensions( Domain domain, LogicalModel analysis, List<SnowflakeDimensions.Plan> plans,
                                              PhysicalSource source, DatasetDefinition d, List<String> warnings ) {
    if ( plans.isEmpty() ) {
      return;
    }
    List<String> ids = tableIds( source );
    List<OlapDimension> dims = (List<OlapDimension>) analysis.getProperty( "olap_dimensions" );
    if ( dims == null ) {
      dims = new ArrayList<>();
      analysis.setProperty( "olap_dimensions", dims );
    }
    List<OlapCube> cubes = (List<OlapCube>) analysis.getProperty( "olap_cubes" );
    for ( SnowflakeDimensions.Plan p : plans ) {
      Dimension dim = p.dimension;
      List<TimeRole> roles = dim.isTime() ? timeRoles( d, dim ) : null;
      if ( dim.isTime() && roles == null ) {
        warnings.add( "Dimension \"" + dim.getName() + "\" was published as a plain dimension: name its levels' columns "
          + "after years, quarters, months, weeks or days (or end with a date column) to make it a time dimension" );
      }
      OlapDimension od = new OlapDimension();
      od.setName( dim.getName() );
      od.setTimeDimension( roles != null );
      OlapHierarchy h = new OlapHierarchy( od );
      h.setName( dim.getName() );
      h.setHavingAll( true );
      PhysicalSource.Join first = p.path.get( 0 );
      LogicalTable firstTable = olapTable( domain, analysis, ids, source, first.getTo() );
      h.setLogicalTable( firstTable );
      h.setPrimaryKey( olapColumn( firstTable, first.getToColumn() ) );
      List<OlapHierarchyLevel> levels = new ArrayList<>();
      for ( int j = 0; j < dim.getLevels().size(); j++ ) {
        PhysicalSource.Table t = p.levelTables.get( j );
        LogicalTable lt = olapTable( domain, analysis, ids, source, t );
        OlapHierarchyLevel level = new OlapHierarchyLevel( h );
        level.setName( columnLabel( d, dim.getLevels().get( j ) ) );
        level.setReferenceColumn( olapColumn( lt, t.getColumns().get( dim.getLevels().get( j ) ) ) );
        level.setLogicalColumns( new ArrayList<>() );
        level.setHavingUniqueMembers( false );
        if ( roles != null ) {
          level.setLevelType( roles.get( j ).getMondrianAttributeValue() );
        }
        levels.add( level );
      }
      h.setHierarchyLevels( levels );
      od.setHierarchies( new ArrayList<>( List.of( h ) ) );
      dims.add( od );
      cubes.get( 0 ).getOlapDimensionUsages().add( new OlapDimensionUsage( dim.getName(), od ) );
    }
  }

  /** The analysis model's table over a physical table, made when the modeler didn't make one. */
  private static LogicalTable olapTable( Domain domain, LogicalModel analysis, List<String> ids, PhysicalSource source, PhysicalSource.Table t ) {
    String id = ids.get( source.getTables().indexOf( t ) );
    for ( LogicalTable lt : analysis.getLogicalTables() ) {
      if ( lt.getPhysicalTable() != null && id.equals( lt.getPhysicalTable().getId() ) ) {
        return lt;
      }
    }
    for ( org.pentaho.metadata.model.IPhysicalModel pm : domain.getPhysicalModels() ) {
      for ( org.pentaho.metadata.model.IPhysicalTable pt : pm.getPhysicalTables() ) {
        if ( id.equals( pt.getId() ) ) {
          LogicalTable lt = new LogicalTable( analysis, pt );
          lt.setId( "BT_" + id + BaseModelerWorkspaceHelper.OLAP_SUFFIX );
          analysis.addLogicalTable( lt );
          return lt;
        }
      }
    }
    throw new DatasetApiException( Code.INTERNAL, "", "The Mondrian schema could not be generated: no table " + t.qualified(), null, null );
  }

  /** The analysis table's column reading a table column, made when the table has none. */
  private static LogicalColumn olapColumn( LogicalTable lt, String column ) {
    for ( LogicalColumn lc : lt.getLogicalColumns() ) {
      if ( lc.getPhysicalColumn() != null && column.equals( lc.getPhysicalColumn().getProperty( SqlPhysicalColumn.TARGET_COLUMN ) ) ) {
        return lc;
      }
    }
    for ( IPhysicalColumn pc : lt.getPhysicalTable().getPhysicalColumns() ) {
      if ( column.equals( pc.getProperty( SqlPhysicalColumn.TARGET_COLUMN ) ) || column.equals( pc.getId() ) ) {
        LogicalColumn lc = new LogicalColumn();
        lc.setId( "LC_" + lt.getId() + "_" + pc.getId() );
        lc.setPhysicalColumn( pc );
        lc.setLogicalTable( lt );
        lt.addLogicalColumn( lc );
        return lc;
      }
    }
    throw new DatasetApiException( Code.INTERNAL, "", "The Mondrian schema could not be generated: no column " + column, null, null );
  }

  /**
   * An upgraded wizard source's cube reads as it did. It keeps its name (Analyzer reports name it; the modeler
   * names it after the catalog), and a measure that names no format gets none, so Mondrian formats it as it did,
   * rather than with its field's report format (often "#": no grouping, rounded). Only the analysis model's
   * copies of the columns change; reports keep the fields' formats.
   */
  @SuppressWarnings( "unchecked" )
  private static void keepUpgradedCube( LogicalModel analysis, DatasetDefinition d ) {
    if ( d.getLegacy() == null || d.getLegacy().getUpgradedFrom() == null ) {
      return;
    }
    List<org.pentaho.metadata.model.olap.OlapCube> cubes =
      (List<org.pentaho.metadata.model.olap.OlapCube>) analysis.getProperty( "olap_cubes" );
    if ( cubes == null || cubes.isEmpty() ) {
      return;
    }
    String name = d.getLegacy().getCubeName();
    if ( name != null && !name.trim().isEmpty() ) {
      cubes.get( 0 ).setName( name.trim() );
    }
    java.util.Set<String> formatted = new java.util.HashSet<>();
    if ( d.getModel() != null ) {
      d.getModel().getMeasures().stream().filter( m -> m.getFormat() != null && !m.getFormat().trim().isEmpty() )
        .forEach( m -> formatted.add( m.getName() ) );
    }
    for ( org.pentaho.metadata.model.olap.OlapMeasure om : cubes.get( 0 ).getOlapMeasures() ) {
      if ( !formatted.contains( om.getName() ) && om.getLogicalColumn() != null ) {
        om.getLogicalColumn().setProperty( "mask", "" );
      }
    }
  }

  private static boolean hasMeasures( ModelerWorkspace ws ) {
    return !ws.getModel().getMeasures().isEmpty();
  }

  /** A field's table id and column, as {@link #suggest} keys definition columns. */
  static String fieldKey( LogicalColumn c ) {
    return c == null ? null : c.getPhysicalColumn().getPhysicalTable().getId() + "\u0000" + c.getPhysicalColumn().getId();
  }

  // ------------------------------------------------------------------------------------------------

  private static String label( Column c ) {
    return c.getLabel() != null && !c.getLabel().trim().isEmpty() ? c.getLabel().trim() : c.getName();
  }

  static DataType dataType( ColumnType type ) {
    if ( type == null ) {
      return DataType.STRING;
    }
    switch ( type ) {
      case INTEGER:
      case DECIMAL:
        return DataType.NUMERIC;
      case BOOLEAN:
        return DataType.BOOLEAN;
      case DATE:
      case TIMESTAMP:
        return DataType.DATE;
      default:
        return DataType.STRING;
    }
  }

  static AggregationType aggregationType( Aggregation a ) {
    if ( a == null ) {
      return AggregationType.SUM;
    }
    switch ( a ) {
      case COUNT:
        return AggregationType.COUNT;
      case COUNT_DISTINCT:
        return AggregationType.COUNT_DISTINCT;
      case AVERAGE:
        return AggregationType.AVERAGE;
      case MINIMUM:
        return AggregationType.MINIMUM;
      case MAXIMUM:
        return AggregationType.MAXIMUM;
      default:
        return AggregationType.SUM;
    }
  }

  static Aggregation aggregation( AggregationType t ) {
    if ( t == null ) {
      return Aggregation.SUM;
    }
    switch ( t ) {
      case COUNT:
        return Aggregation.COUNT;
      case COUNT_DISTINCT:
        return Aggregation.COUNT_DISTINCT;
      case AVERAGE:
        return Aggregation.AVERAGE;
      case MINIMUM:
        return Aggregation.MINIMUM;
      case MAXIMUM:
        return Aggregation.MAXIMUM;
      default:
        return Aggregation.SUM;
    }
  }

  /**
   * With several tables the exporter writes a dimension on the fact table's own columns as a shared
   * dimension over the fact table, joined back to it by the first relationship's key: Mondrian would
   * join each fact row to every row sharing that key and inflate every total. Such a dimension is
   * moved into the cube as a degenerate dimension (no table, no join), which reads the fact row itself.
   */
  static String degenerateFactDimensions( String schema ) {
    java.util.regex.Matcher cube = java.util.regex.Pattern.compile( "  <Cube [^\n]*\n    (<Table [^\n]*/>)\n" ).matcher( schema );
    if ( !cube.find() ) {
      return schema;
    }
    String factTable = cube.group( 1 );
    java.util.regex.Matcher dim = java.util.regex.Pattern.compile(
      "  <Dimension name=\"([^\"]*)\"([^>]*)>\n((?:    [^\n]*\n)*?)  </Dimension>\n" ).matcher( schema );
    StringBuilder shared = new StringBuilder();
    Map<String, String> degenerate = new HashMap<>();
    int last = 0;
    while ( dim.find() ) {
      String body = dim.group( 3 );
      if ( body.contains( "\n      " + factTable + "\n" ) ) {
        String inline = "    <Dimension name=\"" + dim.group( 1 ) + "\"" + dim.group( 2 ) + ">\n"
          + body.replace( "      " + factTable + "\n", "" ).replaceAll( " primaryKey=\"[^\"]*\"", "" ).replaceAll( "(?m)^", "  " )
          .replaceAll( "  $", "" )
          + "    </Dimension>\n";
        degenerate.put( dim.group( 1 ), inline );
        shared.append( schema, last, dim.start() );
        last = dim.end();
      }
    }
    if ( degenerate.isEmpty() ) {
      return schema;
    }
    shared.append( schema.substring( last ) );
    String out = shared.toString();
    for ( Map.Entry<String, String> e : degenerate.entrySet() ) {
      String usage = "    <DimensionUsage name=\"" + e.getKey() + "\" source=\"" + e.getKey() + "\"[^\n]*/>\n";
      out = out.replaceFirst( usage.replace( "(", "\\(" ).replace( ")", "\\)" ), java.util.regex.Matcher.quoteReplacement( e.getValue() ) );
    }
    return out;
  }

  /**
   * The XMI without its export time, so the same domain always gives the same bytes. The modeler
   * collects each column's allowed aggregations in a hash set, whose order changes from one JVM to
   * the next; they are put in declaration order first.
   */
  static String xmi( Domain domain ) {
    for ( LogicalModel m : domain.getLogicalModels() ) {
      for ( LogicalTable t : m.getLogicalTables() ) {
        t.getLogicalColumns().forEach( DatasetModelGenerator::sortAggregations );
      }
      m.getCategories().forEach( c -> c.getLogicalColumns().forEach( DatasetModelGenerator::sortAggregations ) );
    }
    String xmi = new XmiParser().generateXmi( domain );
    return xmi.replaceFirst( " timestamp=\"[^\"]*\"", "" );
  }

  private static void sortAggregations( LogicalColumn c ) {
    List<AggregationType> list = c.getAggregationList();
    if ( list != null && list.size() > 1 ) {
      List<AggregationType> sorted = new ArrayList<>( list );
      sorted.sort( java.util.Comparator.comparingInt( Enum::ordinal ) );
      c.setAggregationList( sorted );
    }
  }

  private static BaseModelerWorkspaceHelper helper( ModelerWorkspace ws ) {
    return (BaseModelerWorkspaceHelper) ws.getWorkspaceHelper();
  }

  /** The modeler's server-side helper: no UI, just the model nodes. */
  static final class Helper extends BaseModelerWorkspaceHelper {
    Helper() {
      super( LOCALE );
    }

    @Override
    protected MainModelNode getMainModelNode( ModelerWorkspace ws ) {
      MainModelNode m = ws.getModel();
      if ( m == null ) {
        m = new MainModelNode();
        m.setWorkspace( ws );
        return m;
      }
      m.getMeasures().clear();
      m.getDimensions().clear();
      return m;
    }

    @Override
    protected RelationalModelNode getRelationalModelNode( ModelerWorkspace ws ) {
      RelationalModelNode m = ws.getRelationalModel();
      if ( m == null ) {
        m = new RelationalModelNode();
        m.setWorkspace( ws );
        return m;
      }
      m.getCategories().clear();
      return m;
    }
  }
}
