/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Hitachi Vantara, LLC : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2029-07-20
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset.migration;

import com.thoughtworks.xstream.XStream;
import org.pentaho.agilebi.modeler.models.JoinFieldModel;
import org.pentaho.agilebi.modeler.models.JoinRelationshipModel;
import org.pentaho.agilebi.modeler.models.JoinTableModel;
import org.pentaho.agilebi.modeler.models.SchemaModel;
import org.pentaho.database.model.DatabaseType;
import org.pentaho.metadata.model.Category;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.model.IPhysicalColumn;
import org.pentaho.metadata.model.IPhysicalModel;
import org.pentaho.metadata.model.IPhysicalTable;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.LogicalRelationship;
import org.pentaho.metadata.model.LogicalTable;
import org.pentaho.metadata.model.SqlPhysicalColumn;
import org.pentaho.metadata.model.SqlPhysicalModel;
import org.pentaho.metadata.model.SqlPhysicalTable;
import org.pentaho.metadata.model.concept.IConcept;
import org.pentaho.metadata.model.concept.types.AggregationType;
import org.pentaho.metadata.model.concept.types.DataType;
import org.pentaho.metadata.model.concept.types.LocaleType;
import org.pentaho.metadata.model.concept.types.LocalizedString;
import org.pentaho.metadata.model.concept.types.RelationshipType;
import org.pentaho.metadata.model.concept.types.TargetColumnType;
import org.pentaho.metadata.model.concept.types.TargetTableType;
import org.pentaho.metadata.model.olap.OlapCube;
import org.pentaho.metadata.model.olap.OlapDimension;
import org.pentaho.metadata.model.olap.OlapHierarchy;
import org.pentaho.metadata.model.olap.OlapHierarchyLevel;
import org.pentaho.metadata.model.olap.OlapMeasure;
import org.pentaho.metadata.util.SerializationService;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Dimension;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileFormat;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.LegacyCategoryId;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.LegacyColumnId;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.LegacyIds;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Measure;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Model;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Relationship;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.StagedColumn;
import org.pentaho.platform.dataaccess.datasource.wizard.models.ColumnInfo;
import org.pentaho.platform.dataaccess.datasource.wizard.models.CsvFileInfo;
import org.pentaho.platform.dataaccess.datasource.wizard.models.DatasourceDTO;
import org.pentaho.platform.dataaccess.datasource.wizard.models.ModelInfo;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.MultiTableDatasourceDTO;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.utils.LegacyDatasourceConverter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Turns a Data Source Wizard source (a metadata domain the wizard published, with its state in the
 * reporting model's {@code datasourceModel} property) into a dataset definition (CWBA-64).
 * <p>
 * The wizard's state is read once, with the same allow-listed XStream the wizard used, for what only
 * it records (the CSV file and how it was read; the SQL source's connection; the joined tables'
 * connection). Everything else comes from the published domain, which includes what was changed in
 * the modeler afterwards: field names, formats, hidden fields, dimensions, levels and measures.
 * <p>
 * The definition keeps the domain id, the reporting model id and the Mondrian catalog name, and the
 * wizard's ids of the reporting categories and fields, which saved reports name, so publishing the
 * dataset later replaces the same domain and catalog with the same names. What a definition can't
 * express is listed in {@link Conversion#getNotes()}. Nothing is changed on the server.
 */
public class WizardSourceConverter {

  /** The kinds of wizard source, by the reporting model's {@code DatasourceType} property. */
  public enum Kind { CSV, SQL, MULTI_TABLE }

  static final String PROP_TYPE = "DatasourceType";
  static final String PROP_STATE = "datasourceModel";
  static final String PROP_CATALOG = "MondrianCatalogRef";
  static final String OLAP_SUFFIX = "_OLAP";
  private static final String DEFAULT_LOCALE = "en_US";

  /** The outcome: a definition (null when the source can't be read), what isn't carried over, or why it can't be read. */
  public static final class Conversion {
    private final String domainId;
    private final Kind kind;
    private final String name;
    private final DatasetDefinition definition;
    private final List<String> notes;
    private final String unreadable;

    Conversion( String domainId, Kind kind, String name, DatasetDefinition definition, List<String> notes, String unreadable ) {
      this.domainId = domainId;
      this.kind = kind;
      this.name = name;
      this.definition = definition;
      this.notes = new ArrayList<>( notes );
      this.unreadable = unreadable;
    }

    public String getDomainId() {
      return domainId;
    }

    public Kind getKind() {
      return kind;
    }

    /** The source's name in the wizard. */
    public String getName() {
      return name;
    }

    /** The definition, or null when the source can't be read. */
    public DatasetDefinition getDefinition() {
      return definition;
    }

    /** What the definition doesn't carry over, or how it was read, in words for an administrator. */
    public List<String> getNotes() {
      return java.util.Collections.unmodifiableList( notes );
    }

    /** Adds what a later step (one that can see the database) found. */
    public void note( String note ) {
      notes.add( note );
    }

    /** Why the source can't be read, or null. */
    public String getUnreadable() {
      return unreadable;
    }

    public boolean isReadable() {
      return definition != null;
    }
  }

  /** The kind of wizard source this domain is, or null when the wizard didn't make it. */
  public static Kind kind( Domain domain ) {
    LogicalModel m = wizardModel( domain );
    if ( m == null ) {
      return null;
    }
    Object type = m.getProperty( PROP_TYPE );
    switch ( String.valueOf( type ) ) {
      case "CSV":
        return Kind.CSV;
      case "SQL-DS":
        return Kind.SQL;
      case "MULTI-TABLE-DS":
        return Kind.MULTI_TABLE;
      default:
        return null;
    }
  }

  /** The reporting model holding the wizard's state, or null. */
  public static LogicalModel wizardModel( Domain domain ) {
    if ( domain == null || domain.getLogicalModels() == null ) {
      return null;
    }
    for ( LogicalModel m : domain.getLogicalModels() ) {
      if ( m.getProperty( PROP_TYPE ) != null ) {
        return m;
      }
    }
    return null;
  }

  /**
   * Converts a domain. Never throws for a wizard source: a state that can't be read gives a
   * conversion with a reason and no definition.
   *
   * @throws IllegalArgumentException when the domain isn't a wizard source
   */
  public Conversion convert( String domainId, Domain domain ) {
    return convert( domainId, domain, null );
  }

  /**
   * As {@link #convert(String, Domain)}, also reading the source's published Mondrian schema (null when there is
   * none): what saved Analyzer reports open, consulted for the cube's measures and levels the domain can't place.
   */
  public Conversion convert( String domainId, Domain domain, String mondrianSchema ) {
    Kind kind = kind( domain );
    if ( kind == null ) {
      throw new IllegalArgumentException( domainId + " wasn't made by the Data Source Wizard" );
    }
    LogicalModel reporting = wizardModel( domain );
    String locale = locale( domain );
    String name = text( reporting, locale );
    List<String> notes = new ArrayList<>();
    try {
      Object state = reporting.getProperty( PROP_STATE );
      if ( !( state instanceof String ) || ( (String) state ).trim().isEmpty() ) {
        return unreadable( domainId, kind, name, "the wizard's saved state is missing from the model" );
      }
      SqlPhysicalModel physical = physicalModel( domain );
      if ( physical == null ) {
        return unreadable( domainId, kind, name, "the domain has no SQL physical model" );
      }
      List<LogicalTable> tables = reportingTables( reporting );
      if ( tables.isEmpty() ) {
        return unreadable( domainId, kind, name, "the reporting model has no tables" );
      }
      DatasetDefinition d = new DatasetDefinition();
      Source source = new Source();
      d.setSource( source );
      // The definition column read from each physical column (table id + column id).
      Map<String, String> byPhysical = new HashMap<>();
      Map<String, String> tableName = new LinkedHashMap<>(); // physical table id -> definition table (null with one table)
      Map<String, Integer> precision = new HashMap<>(); // CSV: staged column -> the wizard's decimal places
      switch ( kind ) {
        case CSV: {
          DatasourceDTO dto = csvState( (String) state );
          name = notBlank( dto.getDatasourceName() ) ? dto.getDatasourceName() : name;
          csvSource( d, dto, physical, tables, precision, notes );
          tableName.put( tables.get( 0 ).getPhysicalTable().getId(), null );
          break;
        }
        case SQL: {
          DatasourceDTO dto = csvState( (String) state );
          name = notBlank( dto.getDatasourceName() ) ? dto.getDatasourceName() : name;
          source.setType( SourceType.SQL );
          source.setConnection( notBlank( dto.getConnectionName() ) ? dto.getConnectionName() : connectionName( physical ) );
          SqlPhysicalTable t = (SqlPhysicalTable) tables.get( 0 ).getPhysicalTable();
          source.setSql( t.getTargetTableType() == TargetTableType.INLINE_SQL ? t.getTargetTable() : dto.getQuery() );
          tableName.put( t.getId(), null );
          break;
        }
        case MULTI_TABLE:
        default: {
          MultiTableDatasourceDTO dto = multiTableState( (String) state );
          name = notBlank( dto.getDatasourceName() ) ? dto.getDatasourceName() : name;
          source.setType( SourceType.TABLES );
          String conn = dto.getSelectedConnection() != null && notBlank( dto.getSelectedConnection().getName() )
            ? dto.getSelectedConnection().getName() : connectionName( physical );
          source.setConnection( conn );
          for ( LogicalTable lt : tables ) {
            SqlPhysicalTable t = (SqlPhysicalTable) lt.getPhysicalTable();
            String qualified = notBlank( t.getTargetSchema() ) ? t.getTargetSchema() + "." + t.getTargetTable() : t.getTargetTable();
            source.getTables().add( qualified );
            tableName.put( t.getId(), tables.size() == 1 ? null : qualified );
          }
        }
      }
      d.setName( name );
      if ( reporting.getDescription() != null && notBlank( reporting.getDescription().getString( locale ) ) ) {
        d.setDescription( reporting.getDescription().getString( locale ) );
      }
      columns( d, kind, reporting, tables, tableName, byPhysical, precision, locale, notes );
      relationships( d, reporting, tables, tableName, notes );
      model( d, domain, reporting, byPhysical, byTarget( physical, byPhysical ), PublishedCube.parse( mondrianSchema ), locale, notes );
      legacy( d, domainId, kind, reporting, tables, tableName, byPhysical, catalogNames( domain, reporting, name ).get( 0 ) );
      return new Conversion( domainId, kind, name, d, notes, null );
    } catch ( RuntimeException e ) {
      return unreadable( domainId, kind, name, "the wizard's saved state can't be read (" + e.getClass().getSimpleName()
        + ( e.getMessage() == null ? "" : ": " + firstLine( e.getMessage() ) ) + ")" );
    }
  }

  private static Conversion unreadable( String domainId, Kind kind, String name, String why ) {
    return new Conversion( domainId, kind, name, null, List.of(), why );
  }

  // ------------------------------------------------------------------------------------------------
  // The wizard's state, read as the wizard reads it.

  /** A CSV or SQL source's state, with the allow-list DSWDatasourceServiceImpl.deSerializeModelState uses. */
  static DatasourceDTO csvState( String xml ) {
    String s = xml.trim();
    String root = DatasourceDTO.class.getName();
    if ( !s.startsWith( "<" + root + ">" ) || !s.endsWith( "</" + root + ">" ) ) {
      throw new IllegalStateException( "not a wizard CSV or SQL state" );
    }
    XStream xs = SerializationService.createXStreamWithAllowedTypes( null, DatasourceDTO.class, ColumnInfo.class, CsvFileInfo.class );
    xs.setClassLoader( DatasourceDTO.class.getClassLoader() );
    return (DatasourceDTO) xs.fromXML( s );
  }

  /** A joined-tables source's state, with the allow-list MultitableDatasourceService.deSerializeModelState uses. */
  static MultiTableDatasourceDTO multiTableState( String xml ) {
    XStream xs = SerializationService.createXStreamWithAllowedTypes( null, MultiTableDatasourceDTO.class, SchemaModel.class,
      DatabaseType.class, JoinFieldModel.class, JoinRelationshipModel.class, JoinTableModel.class );
    xs.registerConverter( new LegacyDatasourceConverter() );
    // in a plugin the default (web app) class loader can't see the wizard's classes
    xs.setClassLoader( MultiTableDatasourceDTO.class.getClassLoader() );
    return (MultiTableDatasourceDTO) xs.fromXML( xml );
  }

  // ------------------------------------------------------------------------------------------------
  // Source

  private static void csvSource( DatasetDefinition d, DatasourceDTO dto, SqlPhysicalModel physical, List<LogicalTable> tables,
                                 Map<String, Integer> precision, List<String> notes ) {
    ModelInfo info = dto.getCsvModelInfo();
    CsvFileInfo file = info == null ? null : info.getFileInfo();
    Source source = d.getSource();
    source.setType( SourceType.FILE );
    source.setConnection( connectionName( physical ) ); // the staging connection the wizard loaded into
    FileSource f = new FileSource();
    f.setFormat( FileFormat.CSV );
    SqlPhysicalTable staged = (SqlPhysicalTable) tables.get( 0 ).getPhysicalTable();
    f.setStagingTable( staged.getTargetTable() );
    if ( file != null ) {
      f.setPath( notBlank( file.getFilename() ) ? file.getFilename() : file.getTmpFilename() );
      f.setOriginalName( file.getFriendlyFilename() );
      f.setEncoding( notBlank( file.getEncoding() ) ? file.getEncoding() : null );
      f.setDelimiter( file.getDelimiter() );
      f.setEnclosure( file.getEnclosure() );
      f.setHeaderRow( file.getHeaderRows() > 0 );
    }
    if ( f.getPath() == null ) {
      notes.add( "The wizard didn't record the CSV file's name: the dataset keeps the loaded table, but can't reload the file" );
    }
    // Each staged column and the file column it was loaded from (the wizard's column title is the header).
    if ( info != null && info.getColumns() != null ) {
      for ( ColumnInfo c : info.getColumns() ) {
        if ( !c.isIgnore() && notBlank( c.getId() ) ) {
          f.getStagedColumns().add( new StagedColumn( notBlank( c.getTitle() ) ? c.getTitle() : c.getId(), c.getId() ) );
          precision.put( c.getId().toUpperCase( Locale.ROOT ), c.getPrecision() );
        }
      }
    }
    source.setFile( f );
  }

  // ------------------------------------------------------------------------------------------------
  // Columns: every column of the reporting tables; hidden when no category offers it.

  private static void columns( DatasetDefinition d, Kind kind, LogicalModel reporting, List<LogicalTable> tables,
                               Map<String, String> tableName, Map<String, String> byPhysical, Map<String, Integer> precision,
                               String locale, List<String> notes ) {
    Set<LogicalColumn> offered = new HashSet<>();
    for ( Category c : reporting.getCategories() ) {
      offered.addAll( c.getLogicalColumns() );
    }
    // CSV: the staged column -> the file column it was loaded from
    Map<String, String> fileColumn = new HashMap<>();
    if ( kind == Kind.CSV ) {
      for ( StagedColumn s : d.getSource().getFile().getStagedColumns() ) {
        fileColumn.put( s.getName().toUpperCase( Locale.ROOT ), s.getSourceName() );
      }
    }
    // Column names: the table column's name, prefixed with its table where two tables share one.
    Map<String, Integer> uses = new HashMap<>();
    for ( LogicalTable lt : tables ) {
      for ( IPhysicalColumn pc : lt.getPhysicalTable().getPhysicalColumns() ) {
        uses.merge( target( pc ).toLowerCase( Locale.ROOT ), 1, Integer::sum );
      }
    }
    Set<String> seen = new HashSet<>();
    for ( LogicalTable lt : tables ) {
      IPhysicalTable pt = lt.getPhysicalTable();
      String table = tableName.get( pt.getId() );
      for ( LogicalColumn lc : lt.getLogicalColumns() ) {
        IPhysicalColumn pc = lc.getPhysicalColumn();
        String label = text( lc, locale );
        if ( pc == null || ( pc instanceof SqlPhysicalColumn
          && ( (SqlPhysicalColumn) pc ).getTargetColumnType() == TargetColumnType.OPEN_FORMULA ) ) {
          notes.add( "Calculated field \"" + label + "\" isn't carried over: a dataset has no calculated fields yet" );
          continue;
        }
        String key = pt.getId() + "\u0000" + pc.getId();
        if ( byPhysical.containsKey( key ) ) {
          continue; // a second field over the same column
        }
        String target = target( pc );
        String name = table != null && uses.getOrDefault( target.toLowerCase( Locale.ROOT ), 0 ) > 1
          ? lastPart( table ) + "." + target : target;
        if ( !seen.add( name.toLowerCase( Locale.ROOT ) ) ) {
          continue;
        }
        Column c = new Column();
        c.setName( name );
        c.setTable( table );
        String source = kind == Kind.CSV ? fileColumn.getOrDefault( target.toUpperCase( Locale.ROOT ), target ) : target;
        if ( !source.equals( name ) ) {
          c.setSourceName( source );
        }
        c.setType( columnType( pc.getDataType(), precision.get( target.toUpperCase( Locale.ROOT ) ) ) );
        if ( label != null && !label.equals( name ) ) {
          c.setLabel( label );
        }
        if ( lc.getDescription() != null && notBlank( lc.getDescription().getString( locale ) ) ) {
          c.setDescription( lc.getDescription().getString( locale ) );
        }
        Object mask = lc.getProperty( "mask" );
        if ( mask instanceof String && notBlank( (String) mask ) ) {
          c.setFormat( (String) mask );
        }
        c.setHidden( !offered.contains( lc ) );
        d.getColumns().add( c );
        byPhysical.put( key, name );
      }
    }
  }

  static ColumnType columnType( DataType t, Integer precision ) {
    if ( t == null ) {
      return ColumnType.STRING;
    }
    switch ( t ) {
      case NUMERIC:
        return precision != null && precision == 0 ? ColumnType.INTEGER : ColumnType.DECIMAL;
      case BOOLEAN:
        return ColumnType.BOOLEAN;
      case DATE:
        return ColumnType.TIMESTAMP;
      default:
        return ColumnType.STRING;
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Relationships, as the reporting model joins its tables.

  private static void relationships( DatasetDefinition d, LogicalModel reporting, List<LogicalTable> tables,
                                     Map<String, String> tableName, List<String> notes ) {
    for ( LogicalRelationship r : reporting.getLogicalRelationships() ) {
      if ( r.getFromTable() == null || r.getToTable() == null || !tables.contains( r.getFromTable() ) || !tables.contains( r.getToTable() ) ) {
        continue; // the analysis model's copy of a join (older domains keep it in the same model, over the same tables)
      }
      if ( r.isComplex() || r.getFromColumn() == null || r.getToColumn() == null ) {
        notes.add( "A join written as an expression (" + r.getFromTable().getId() + " to " + r.getToTable().getId()
          + ") isn't carried over: a dataset joins on one column each" );
        continue;
      }
      Relationship rel = new Relationship();
      rel.setFromTable( tableName.get( r.getFromTable().getPhysicalTable().getId() ) );
      rel.setFromColumn( target( r.getFromColumn().getPhysicalColumn() ) );
      rel.setToTable( tableName.get( r.getToTable().getPhysicalTable().getId() ) );
      rel.setToColumn( target( r.getToColumn().getPhysicalColumn() ) );
      RelationshipType t = r.getRelationshipType();
      boolean outer = t == RelationshipType._0_1 || t == RelationshipType._0_N || t == RelationshipType._1_0 || t == RelationshipType._N_0;
      rel.setJoinType( outer ? DatasetDefinition.JoinType.LEFT_OUTER : DatasetDefinition.JoinType.INNER );
      // The wizard wrote every join as 1:1 (its default); read from the side it starts at, as the wizard joined it.
      rel.setCardinality( t == RelationshipType._1_N || t == RelationshipType._0_N ? DatasetDefinition.Cardinality.ONE_TO_MANY
        : DatasetDefinition.Cardinality.MANY_TO_ONE );
      d.getRelationships().add( rel );
    }
  }

  // ------------------------------------------------------------------------------------------------
  // The analysis model: its dimensions, levels and measures, as the modeler left them.

  @SuppressWarnings( "unchecked" )
  private static void model( DatasetDefinition d, Domain domain, LogicalModel reporting, Map<String, String> byPhysical,
                             Map<String, String> byTarget, PublishedCube published, String locale, List<String> notes ) {
    LogicalModel olap = analysisModel( domain, reporting );
    List<OlapCube> cubes = olap == null ? null : (List<OlapCube>) olap.getProperty( "olap_cubes" );
    List<OlapDimension> dims = olap == null ? null : (List<OlapDimension>) olap.getProperty( "olap_dimensions" );
    boolean analysis = olap != null && olap.getProperty( PROP_CATALOG ) != null && cubes != null && !cubes.isEmpty();
    if ( !analysis ) {
      notes.add( "The source had no analysis model: publishing the dataset adds the suggested one (a Mondrian catalog)" );
      return;
    }
    Model model = new Model();
    String cubeName = published != null && notBlank( published.cubeName ) ? published.cubeName : cubes.get( 0 ).getName();
    if ( notBlank( cubeName ) ) {
      if ( d.getLegacy() == null ) {
        d.setLegacy( new LegacyIds() );
      }
      d.getLegacy().setCubeName( cubeName );
    }
    Map<String, String> labels = new HashMap<>();
    d.getColumns().forEach( c -> labels.put( c.getName(), c.getLabel() != null ? c.getLabel() : c.getName() ) );
    Set<String> used = new HashSet<>();
    OlapCube cube = cubes.get( 0 );
    if ( cubes.size() > 1 ) {
      notes.add( "Only the first cube (\"" + cube.getName() + "\") is carried over" );
    }
    for ( OlapDimension od : dims == null ? List.<OlapDimension>of() : dims ) {
      if ( od.getHierarchies() == null || od.getHierarchies().isEmpty() ) {
        continue;
      }
      if ( od.getHierarchies().size() > 1 ) {
        notes.add( "Dimension \"" + od.getName() + "\" keeps only its first hierarchy (\"" + od.getHierarchies().get( 0 ).getName()
          + "\"): a dataset's dimension has one" );
      }
      OlapHierarchy h = od.getHierarchies().get( 0 );
      Dimension dim = new Dimension();
      dim.setName( od.getName() );
      dim.setTime( od.isTimeDimension() );
      for ( OlapHierarchyLevel l : h.getHierarchyLevels() ) {
        String col = definitionColumn( l.getReferenceColumn(), byPhysical );
        if ( col == null && published != null ) {
          PublishedCube.Level pl = published.levels.getOrDefault( od.getName(), Map.of() ).get( l.getName() );
          col = pl == null ? null : byTarget( byTarget, pl.table, pl.column );
        }
        if ( col == null ) {
          notes.add( "Level \"" + l.getName() + "\" of \"" + od.getName() + "\" reads a field that isn't carried over; it's left out" );
          continue;
        }
        if ( l.getName() != null && !l.getName().equals( labels.get( col ) ) ) {
          notes.add( "Level \"" + l.getName() + "\" of \"" + od.getName() + "\" will be named after its field (\"" + labels.get( col )
            + "\") when the dataset is published" );
        }
        dim.getLevels().add( col );
      }
      if ( !dim.getLevels().isEmpty() && used.add( "d:" + dim.getName() ) ) {
        model.getDimensions().add( dim );
      }
    }
    for ( OlapMeasure om : cube.getOlapMeasures() ) {
      LogicalColumn lc = om.getLogicalColumn();
      String col = definitionColumn( lc, byPhysical );
      String name = notBlank( om.getName() ) ? om.getName() : lc == null ? null : text( lc, locale );
      // Where the domain lost track of the column, the published cube still says what the measure totals.
      PublishedCube.Measure pm = published == null || name == null ? null : published.measures.get( name );
      if ( col == null && pm != null ) {
        col = byTarget( byTarget, published.factTable, pm.column );
      }
      if ( col == null ) {
        notes.add( "Measure \"" + name + "\" reads a field that isn't carried over; it's left out" );
        continue;
      }
      Measure m = new Measure();
      m.setName( name );
      m.setColumn( col );
      m.setAggregation( lc != null ? aggregation( lc.getAggregationType() ) : pm.aggregation );
      Object mask = lc != null ? lc.getProperty( "mask" ) : pm.format;
      if ( mask instanceof String && notBlank( (String) mask ) ) {
        m.setFormat( (String) mask );
      }
      if ( used.add( "m:" + name ) ) {
        model.getMeasures().add( m );
      }
    }
    d.setModel( model );
    // "hidden" leaves a column out of what is published, analysis included; the wizard's modeler only took the field
    // out of the reporting model. A field the analysis model uses stays, and reports list it again.
    Set<String> analysed = new HashSet<>();
    model.getDimensions().forEach( x -> analysed.addAll( x.getLevels() ) );
    model.getMeasures().forEach( x -> analysed.add( x.getColumn() ) );
    for ( Column c : d.getColumns() ) {
      if ( c.isHidden() && analysed.contains( c.getName() ) ) {
        c.setHidden( false );
        notes.add( "Field \"" + labels.get( c.getName() ) + "\" was taken out of the reporting model, but the analysis model uses it: "
          + "the dataset keeps it, so reports list it again" );
      }
    }
  }

  /** The analysis model: its own ("MODEL_1_OLAP"), or the reporting model itself in older domains. */
  /**
   * The names the source's Mondrian catalog may have, most likely first: the analysis model's reference
   * (what publishing the source wrote), the reporting model's (the wizard can leave a stale one there) and
   * the source's name. The definition takes the first; a caller that can see the server picks the first
   * one it has a catalog for.
   */
  public static List<String> catalogNames( Domain domain, LogicalModel reporting, String name ) {
    Set<String> out = new java.util.LinkedHashSet<>();
    LogicalModel olap = reporting == null ? null : analysisModel( domain, reporting );
    for ( LogicalModel m : new LogicalModel[] { olap, reporting } ) {
      Object ref = m == null ? null : m.getProperty( PROP_CATALOG );
      if ( ref instanceof String && notBlank( (String) ref ) ) {
        out.add( ( (String) ref ).trim() );
      }
    }
    if ( notBlank( name ) ) {
      out.add( name.trim() );
    }
    return new ArrayList<>( out );
  }

  static LogicalModel analysisModel( Domain domain, LogicalModel reporting ) {
    for ( LogicalModel m : domain.getLogicalModels() ) {
      if ( m != reporting && m.getId() != null && m.getId().equals( reporting.getId() + OLAP_SUFFIX ) ) {
        return m;
      }
    }
    return reporting.getProperty( "olap_cubes" ) != null ? reporting : null;
  }

  private static String definitionColumn( LogicalColumn lc, Map<String, String> byPhysical ) {
    if ( lc == null || lc.getPhysicalColumn() == null || lc.getPhysicalColumn().getPhysicalTable() == null ) {
      return null;
    }
    return byPhysical.get( lc.getPhysicalColumn().getPhysicalTable().getId() + "\u0000" + lc.getPhysicalColumn().getId() );
  }

  static DatasetDefinition.Aggregation aggregation( AggregationType t ) {
    if ( t == null ) {
      return DatasetDefinition.Aggregation.SUM;
    }
    switch ( t ) {
      case COUNT:
        return DatasetDefinition.Aggregation.COUNT;
      case COUNT_DISTINCT:
        return DatasetDefinition.Aggregation.COUNT_DISTINCT;
      case AVERAGE:
        return DatasetDefinition.Aggregation.AVERAGE;
      case MINIMUM:
        return DatasetDefinition.Aggregation.MINIMUM;
      case MAXIMUM:
        return DatasetDefinition.Aggregation.MAXIMUM;
      default:
        return DatasetDefinition.Aggregation.SUM;
    }
  }

  // ------------------------------------------------------------------------------------------------
  // The ids reports use.

  private static void legacy( DatasetDefinition d, String domainId, Kind kind, LogicalModel reporting, List<LogicalTable> tables,
                              Map<String, String> tableName, Map<String, String> byPhysical, String catalogName ) {
    LegacyIds l = d.getLegacy() == null ? new LegacyIds() : d.getLegacy();
    l.setDomainId( domainId );
    l.setModelId( reporting.getId() );
    l.setCatalogName( catalogName );
    l.setUpgradedFrom( kind.name() );
    Map<String, Column> columns = new HashMap<>();
    d.getColumns().forEach( c -> columns.put( c.getName(), c ) );
    for ( Category c : reporting.getCategories() ) {
      String table = null;
      boolean found = false;
      for ( LogicalColumn lc : c.getLogicalColumns() ) {
        if ( lc.getPhysicalColumn() != null && tableName.containsKey( lc.getPhysicalColumn().getPhysicalTable().getId() ) ) {
          table = tableName.get( lc.getPhysicalColumn().getPhysicalTable().getId() );
          found = true;
          break;
        }
      }
      String t = table;
      if ( found && l.getCategoryIds().stream().noneMatch( x -> java.util.Objects.equals( x.getTable(), t ) ) ) {
        l.getCategoryIds().add( new LegacyCategoryId( table, c.getId() ) );
      }
    }
    Set<String> done = new HashSet<>();
    for ( LogicalTable lt : tables ) {
      for ( LogicalColumn lc : lt.getLogicalColumns() ) {
        String col = definitionColumn( lc, byPhysical );
        if ( col != null && done.add( col ) ) {
          Column c = columns.get( col );
          l.getColumnIds().add( new LegacyColumnId( c.getTable(), c.getSourceName() != null ? c.getSourceName() : c.getName(), lc.getId() ) );
        }
      }
    }
    d.setLegacy( l );
  }

  // ------------------------------------------------------------------------------------------------

  /** The reporting model's tables: those its categories show, else those that aren't the analysis model's copies. */
  static List<LogicalTable> reportingTables( LogicalModel reporting ) {
    List<LogicalTable> out = new ArrayList<>();
    for ( LogicalTable t : reporting.getLogicalTables() ) {
      if ( t.getId() == null || !t.getId().endsWith( OLAP_SUFFIX ) ) {
        out.add( t );
      }
    }
    return out;
  }

  private static SqlPhysicalModel physicalModel( Domain domain ) {
    for ( IPhysicalModel m : domain.getPhysicalModels() ) {
      if ( m instanceof SqlPhysicalModel ) {
        return (SqlPhysicalModel) m;
      }
    }
    return null;
  }

  private static String connectionName( SqlPhysicalModel physical ) {
    if ( physical.getDatasource() != null && notBlank( physical.getDatasource().getDatabaseName() ) ) {
      return physical.getDatasource().getDatabaseName();
    }
    return physical.getId();
  }

  /** The definition column read from each physical table's column, by their names in the database ("table.column", lower case). */
  private static Map<String, String> byTarget( SqlPhysicalModel physical, Map<String, String> byPhysical ) {
    Map<String, String> out = new HashMap<>();
    for ( SqlPhysicalTable t : physical.getPhysicalTables() ) {
      for ( IPhysicalColumn pc : t.getPhysicalColumns() ) {
        String col = byPhysical.get( t.getId() + "\u0000" + pc.getId() );
        if ( col != null ) {
          String table = t.getTargetTableType() == TargetTableType.INLINE_SQL ? "" : String.valueOf( t.getTargetTable() );
          out.put( table.toLowerCase( Locale.ROOT ) + "." + target( pc ).toLowerCase( Locale.ROOT ), col );
        }
      }
    }
    return out;
  }

  /** The definition column a published cube's table and column name, or the column alone when only one table has it. */
  private static String byTarget( Map<String, String> byTarget, String table, String column ) {
    if ( !notBlank( column ) ) {
      return null;
    }
    String c = "." + column.toLowerCase( Locale.ROOT );
    if ( notBlank( table ) ) {
      String exact = byTarget.get( table.toLowerCase( Locale.ROOT ) + c );
      if ( exact != null ) {
        return exact;
      }
    }
    String found = null;
    for ( Map.Entry<String, String> e : byTarget.entrySet() ) {
      if ( e.getKey().endsWith( c ) ) {
        if ( found != null && !found.equals( e.getValue() ) ) {
          return null;
        }
        found = e.getValue();
      }
    }
    return found;
  }

  private static String target( IPhysicalColumn pc ) {
    if ( pc instanceof SqlPhysicalColumn && notBlank( ( (SqlPhysicalColumn) pc ).getTargetColumn() ) ) {
      return ( (SqlPhysicalColumn) pc ).getTargetColumn();
    }
    return pc.getId();
  }

  private static String locale( Domain domain ) {
    List<LocaleType> locales = domain.getLocales();
    return locales != null && !locales.isEmpty() && locales.get( 0 ).getCode() != null ? locales.get( 0 ).getCode() : DEFAULT_LOCALE;
  }

  /** A concept's name in the domain's locale, else in any. */
  static String text( IConcept c, String locale ) {
    LocalizedString n = c.getName();
    if ( n == null ) {
      return c.getId();
    }
    String s = n.getString( locale );
    if ( s == null && !n.getLocales().isEmpty() ) {
      s = n.getString( n.getLocales().iterator().next() );
    }
    return s == null ? c.getId() : s;
  }

  private static String lastPart( String qualified ) {
    int dot = qualified.lastIndexOf( '.' );
    return dot < 0 ? qualified : qualified.substring( dot + 1 );
  }

  private static String firstLine( String s ) {
    int nl = s.indexOf( '\n' );
    String line = nl < 0 ? s : s.substring( 0, nl );
    return line.length() > 200 ? line.substring( 0, 200 ) + "…" : line;
  }

  private static boolean notBlank( String s ) {
    return s != null && !s.trim().isEmpty();
  }
}
