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

package org.pentaho.platform.dataaccess.dataset.model;

import org.pentaho.metadata.model.Category;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.LogicalTable;
import org.pentaho.metadata.model.SqlPhysicalColumn;
import org.pentaho.metadata.model.SqlPhysicalTable;
import org.pentaho.metadata.model.concept.types.AggregationType;
import org.pentaho.metadata.model.concept.types.DataType;
import org.pentaho.metadata.model.concept.types.LocalizedString;
import org.pentaho.metadata.model.concept.types.TargetColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Measure;
import org.pentaho.platform.dataaccess.dataset.expression.Expression;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Calculated columns and measures (CWBA-74) where the modeler and the exporters don't place them.
 * <ul>
 *   <li>Reports: a calculated measure is a Pentaho Metadata formula field on the fact table, over hidden fields that
 *   total each measure it reads ({@code [LT_ORDERFACT.LC_MEASURE_SALES]} is SUM of the price), so Interactive Reports
 *   and Report Designer show it with its format. Calculated columns are formula columns already (the generator).</li>
 *   <li>Analyzer: the Mondrian exporter writes a calculated column's formula as if it were a column; those become SQL
 *   expressions ({@code <MeasureExpression>}, {@code <KeyExpression>}) over the table's columns, and each calculated
 *   measure a {@code <CalculatedMember>} with its format.</li>
 * </ul>
 */
final class Calculations {

  private Calculations() {
  }

  /** The id of the reporting field of a calculated measure. */
  static String measureColumnId( String measure ) {
    return "LC_CALC_" + id( measure );
  }

  private static String helperId( String measure ) {
    return "LC_MEASURE_" + id( measure );
  }

  private static String id( String name ) {
    return name.toUpperCase( Locale.ROOT ).replaceAll( "[^A-Z0-9_]", "_" );
  }

  // ------------------------------------------------------------------------------------------------
  // Reports

  /** Adds each calculated measure of the model to the reporting model, on the fact table's category. */
  static void addToReporting( LogicalModel reporting, DatasetDefinition d, PhysicalSource source, List<String> tableIds ) {
    DatasetDefinition.Model model = d.getModel();
    if ( reporting == null || model == null || model.getMeasures().stream().noneMatch( Measure::isCalculated ) ) {
      return;
    }
    int factIndex = 0;
    for ( int i = 0; i < source.getTables().size(); i++ ) {
      if ( source.getTables().get( i ).isFact() ) {
        factIndex = i;
      }
    }
    PhysicalSource.Table fact = source.getTables().get( factIndex );
    String factId = tableIds.get( factIndex );
    LogicalTable lt = null;
    for ( LogicalTable t : reporting.getLogicalTables() ) {
      if ( t.getPhysicalTable() != null && factId.equals( t.getPhysicalTable().getId() ) ) {
        lt = t;
      }
    }
    if ( lt == null ) {
      throw new IllegalStateException( "no reporting table for " + factId );
    }
    Map<String, Measure> byName = new HashMap<>();
    model.getMeasures().forEach( m -> byName.put( m.getName(), m ) );
    Map<String, String> helpers = new HashMap<>();
    for ( Measure m : model.getMeasures() ) {
      if ( !m.isCalculated() ) {
        continue;
      }
      Expression e = Expression.parse( m.getExpression() );
      for ( String ref : e.references() ) {
        if ( helpers.containsKey( ref ) ) {
          continue;
        }
        // A hidden field that totals the measure as the model does: the formula reads its total.
        Measure base = byName.get( ref );
        LogicalColumn column = column( lt, fact.getColumns().get( base.getColumn() ) );
        AggregationType agg = DatasetModelGenerator.aggregationType( base.getAggregation() );
        LogicalColumn helper = new LogicalColumn();
        helper.setId( helperId( ref ) );
        helper.setPhysicalColumn( column.getPhysicalColumn() );
        helper.setLogicalTable( lt );
        helper.setName( new LocalizedString( DatasetModelGenerator.LOCALE, ref ) );
        helper.setAggregationType( agg );
        helper.setAggregationList( new ArrayList<>( List.of( agg ) ) );
        lt.addLogicalColumn( helper );
        helpers.put( ref, helper.getId() );
      }
      String tableId = lt.getId();
      SqlPhysicalTable table = (SqlPhysicalTable) lt.getPhysicalTable();
      SqlPhysicalColumn pc = new SqlPhysicalColumn( table );
      pc.setId( "CALC_MEASURE_" + id( m.getName() ) );
      pc.setTargetColumn( e.toOpenFormula( n -> "[" + tableId + "." + helpers.get( n ) + "]" ) );
      pc.setTargetColumnType( TargetColumnType.OPEN_FORMULA );
      pc.setName( new LocalizedString( DatasetModelGenerator.LOCALE, m.getName() ) );
      pc.setDataType( DataType.NUMERIC );
      pc.setAggregationType( AggregationType.NONE );
      if ( m.getFormat() != null && !m.getFormat().trim().isEmpty() ) {
        pc.setProperty( "mask", m.getFormat().trim() );
      }
      DatasetModelGenerator.describe( pc, m.getDescription(), m.getSynonyms() );
      table.getPhysicalColumns().add( pc );
      LogicalColumn lc = new LogicalColumn();
      lc.setId( measureColumnId( m.getName() ) );
      lc.setPhysicalColumn( pc );
      lc.setLogicalTable( lt );
      lt.addLogicalColumn( lc );
      category( reporting, lt ).addLogicalColumn( lc );
    }
  }

  private static LogicalColumn column( LogicalTable lt, String physicalId ) {
    for ( LogicalColumn c : lt.getLogicalColumns() ) {
      if ( c.getPhysicalColumn() != null && c.getPhysicalColumn().getId().equals( physicalId ) ) {
        return c;
      }
    }
    throw new IllegalStateException( "no field for " + physicalId + " in " + lt.getId() );
  }

  /** The category holding the table's fields (the wizard made one per table), else the first. */
  private static Category category( LogicalModel reporting, LogicalTable lt ) {
    for ( Category c : reporting.getCategories() ) {
      for ( LogicalColumn x : c.getLogicalColumns() ) {
        if ( x.getLogicalTable() == lt ) {
          return c;
        }
      }
    }
    return reporting.getCategories().get( 0 );
  }

  // ------------------------------------------------------------------------------------------------
  // Analyzer

  /** The Mondrian schema with calculated columns as SQL expressions and calculated measures as calculated members. */
  static String rewrite( String schema, DatasetDefinition d, PhysicalSource source ) throws Exception {
    boolean columns = source.getTables().stream().anyMatch( t -> !t.getFormulas().isEmpty() );
    boolean measures = d.getModel() != null && d.getModel().getMeasures().stream()
      .anyMatch( m -> m.isCalculated() || m.getDescription() != null || !m.getSynonyms().isEmpty() );
    if ( schema == null || !columns && !measures ) {
      return schema;
    }
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
    f.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
    Document doc = f.newDocumentBuilder().parse( new ByteArrayInputStream( schema.getBytes( StandardCharsets.UTF_8 ) ) );

    // What the exporter wrote for each calculated column: its formula, then the table and expression behind it.
    Map<String, PhysicalSource.Table> tableOf = new HashMap<>();
    Map<String, Expression> expressionOf = new HashMap<>();
    for ( PhysicalSource.Table t : source.getTables() ) {
      t.getFormulas().forEach( ( id, e ) -> {
        String formula = e.toOpenFormula( n -> "[" + t.formulaInput( n ) + "]" );
        tableOf.put( formula, t );
        expressionOf.put( formula, e );
      } );
    }
    for ( Element m : elements( doc, "Measure" ) ) {
      String formula = m.getAttribute( "column" );
      if ( expressionOf.containsKey( formula ) ) {
        Element cube = (Element) m.getParentNode();
        Element factTable = child( cube, "Table" );
        String alias = factTable == null ? null : alias( factTable );
        m.removeAttribute( "column" );
        m.insertBefore( expression( doc, "MeasureExpression", expressionOf.get( formula ), tableOf.get( formula ), alias ), m.getFirstChild() );
      }
    }
    for ( Element level : elements( doc, "Level" ) ) {
      String formula = level.getAttribute( "column" );
      if ( expressionOf.containsKey( formula ) ) {
        String alias = level.hasAttribute( "table" ) ? level.getAttribute( "table" ) : hierarchyAlias( (Element) level.getParentNode() );
        level.removeAttribute( "column" );
        level.insertBefore( expression( doc, "KeyExpression", expressionOf.get( formula ), tableOf.get( formula ), alias ), level.getFirstChild() );
      }
    }
    if ( d.getModel() != null ) {
      measures( doc, d.getModel() );
    }
    Transformer t = TransformerFactory.newDefaultInstance().newTransformer();
    t.setOutputProperty( OutputKeys.OMIT_XML_DECLARATION, "yes" );
    t.setOutputProperty( OutputKeys.INDENT, "yes" );
    t.setOutputProperty( "{http://xml.apache.org/xslt}indent-amount", "2" );
    StringWriter out = new StringWriter();
    t.transform( new DOMSource( doc ), new StreamResult( out ) );
    return out.toString().replaceAll( "(?m)^[ \\t]*\\r?\\n", "" );
  }

  /** Each measure's description and other names; each calculated measure a calculated member after the measures. */
  private static void measures( Document doc, DatasetDefinition.Model model ) {
    NodeList cubes = doc.getElementsByTagName( "Cube" );
    if ( cubes.getLength() == 0 ) {
      return;
    }
    Element cube = (Element) cubes.item( 0 );
    Map<String, Element> byName = new HashMap<>();
    children( cube, "Measure" ).forEach( m -> byName.put( m.getAttribute( "name" ), m ) );
    Node after = null;
    for ( Element m : children( cube, "Measure" ) ) {
      after = m.getNextSibling();
    }
    for ( Measure m : model.getMeasures() ) {
      Element e;
      if ( m.isCalculated() ) {
        Expression x = Expression.parse( m.getExpression() );
        e = doc.createElement( "CalculatedMember" );
        e.setAttribute( "name", m.getName() );
        e.setAttribute( "dimension", "Measures" );
        e.setAttribute( "formula", x.toMdx( n -> "[Measures].[" + n.replace( "]", "]]" ) + "]" ) );
        if ( m.getFormat() != null && !m.getFormat().trim().isEmpty() ) {
          Element format = doc.createElement( "CalculatedMemberProperty" );
          format.setAttribute( "name", "FORMAT_STRING" );
          format.setAttribute( "value", m.getFormat().trim() );
          e.appendChild( format );
        }
        cube.insertBefore( e, after );
      } else {
        e = byName.get( m.getName() );
        if ( e == null ) {
          continue;
        }
      }
      if ( m.getDescription() != null && !m.getDescription().trim().isEmpty() ) {
        e.setAttribute( "description", m.getDescription().trim() );
      }
      String synonyms = DatasetModelGenerator.synonymList( m.getSynonyms() );
      if ( synonyms != null ) {
        Element annotations = doc.createElement( "Annotations" );
        Element a = doc.createElement( "Annotation" );
        a.setAttribute( "name", DatasetModelGenerator.SYNONYMS );
        a.setTextContent( synonyms );
        annotations.appendChild( a );
        e.insertBefore( annotations, e.getFirstChild() );
      }
    }
  }

  /** A SQL expression for each kind of database: quoted with double quotes, and with backticks for MySQL. */
  private static Element expression( Document doc, String tag, Expression e, PhysicalSource.Table t, String alias ) {
    Element x = doc.createElement( tag );
    x.appendChild( sql( doc, "generic", e.toSql( ref( t, alias, "\"" ) ) ) );
    x.appendChild( sql( doc, "mysql", e.toSql( ref( t, alias, "`" ) ) ) );
    return x;
  }

  private static Function<String, String> ref( PhysicalSource.Table t, String alias, String q ) {
    return n -> ( alias == null ? "" : q + alias.replace( q, q + q ) + q + "." ) + q + t.formulaInput( n ).replace( q, q + q ) + q;
  }

  private static Element sql( Document doc, String dialect, String text ) {
    Element s = doc.createElement( "SQL" );
    s.setAttribute( "dialect", dialect );
    s.setTextContent( text );
    return s;
  }

  /** The alias Mondrian gives a hierarchy's table: its alias, or its name. */
  private static String hierarchyAlias( Element hierarchy ) {
    Element table = child( hierarchy, "Table" );
    if ( table != null ) {
      return alias( table );
    }
    // A degenerate dimension (no table of its own) reads the cube's fact table.
    Node n = hierarchy.getParentNode();
    while ( n instanceof Element && !"Cube".equals( ( (Element) n ).getTagName() ) ) {
      n = n.getParentNode();
    }
    Element fact = n instanceof Element ? child( (Element) n, "Table" ) : null;
    return fact == null ? null : alias( fact );
  }

  private static String alias( Element table ) {
    return table.hasAttribute( "alias" ) ? table.getAttribute( "alias" ) : table.getAttribute( "name" );
  }

  private static List<Element> elements( Document doc, String tag ) {
    List<Element> out = new ArrayList<>();
    NodeList all = doc.getElementsByTagName( tag );
    for ( int i = 0; i < all.getLength(); i++ ) {
      out.add( (Element) all.item( i ) );
    }
    return out;
  }

  private static Element child( Element parent, String tag ) {
    List<Element> all = children( parent, tag );
    return all.isEmpty() ? null : all.get( 0 );
  }

  private static List<Element> children( Element parent, String tag ) {
    List<Element> out = new ArrayList<>();
    for ( Node n = parent.getFirstChild(); n != null; n = n.getNextSibling() ) {
      if ( n instanceof Element && tag.equals( ( (Element) n ).getTagName() ) ) {
        out.add( (Element) n );
      }
    }
    return out;
  }
}
