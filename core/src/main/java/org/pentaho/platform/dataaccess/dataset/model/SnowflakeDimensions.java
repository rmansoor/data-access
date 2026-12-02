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

import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Dimensions of a snowflake (CWBA-73): a hierarchy whose levels are on a table the fact table reaches through another
 * table, such as a sales rep's office through the customer and the rep. The Agile BI modeler and the metadata exporter
 * only know hierarchies over one table joined to the cube directly, so these dimensions are left out of the modeler and
 * added to its analysis model afterwards, over the table the fact table joins (the exporter then finds its foreign
 * key); the schema it writes is then rewritten so that the hierarchy reads its chain of tables through a nested
 * {@code <Join>}, and each level names its table.
 */
final class SnowflakeDimensions {

  /** One dimension of the definition's model whose levels are beyond the tables the fact table joins. */
  static final class Plan {
    /** Its index in the definition's model. */
    final int index;
    final DatasetDefinition.Dimension dimension;
    /** The joins from the fact table to its furthest table. */
    final List<PhysicalSource.Join> path;
    /** The table of each level, in order. */
    final List<PhysicalSource.Table> levelTables;

    Plan( int index, DatasetDefinition.Dimension dimension, List<PhysicalSource.Join> path, List<PhysicalSource.Table> levelTables ) {
      this.index = index;
      this.dimension = dimension;
      this.path = path;
      this.levelTables = levelTables;
    }
  }

  private SnowflakeDimensions() {
  }

  /**
   * The model's dimensions to add after the modeler: those with a level beyond the tables the fact table joins.
   *
   * @throws DatasetApiException VALIDATION_FAILED when a dimension's levels are on tables of different branches
   */
  static List<Plan> plan( PhysicalSource source, DatasetDefinition.Model model ) {
    List<Plan> plans = new ArrayList<>();
    if ( model == null || !source.isSnowflake() ) {
      return plans;
    }
    for ( int i = 0; i < model.getDimensions().size(); i++ ) {
      DatasetDefinition.Dimension dim = model.getDimensions().get( i );
      List<PhysicalSource.Table> levelTables = new ArrayList<>();
      for ( String level : dim.getLevels() ) {
        levelTables.add( source.tableOf( level ) );
      }
      Set<PhysicalSource.Table> tables = new LinkedHashSet<>( levelTables );
      tables.remove( null );
      if ( tables.isEmpty() ) {
        continue;
      }
      PhysicalSource.Table furthest = null;
      for ( PhysicalSource.Table t : tables ) {
        if ( furthest == null || t.pathFromFact().size() > furthest.pathFromFact().size() ) {
          furthest = t;
        }
      }
      List<PhysicalSource.Join> path = furthest.pathFromFact();
      if ( path.size() < 2 ) {
        continue; // on the fact table or a table it joins: the modeler's own
      }
      Set<PhysicalSource.Table> chain = new LinkedHashSet<>();
      path.forEach( j -> chain.add( j.getTo() ) );
      for ( PhysicalSource.Table t : tables ) {
        if ( !chain.contains( t ) ) {
          String where = "model.dimensions[" + i + "]";
          String message = "reads tables on different branches (\"" + t.qualified() + "\" and \"" + furthest.qualified() + "\"): a "
            + "dimension's levels come from one table, or from tables joined one after another";
          throw new DatasetApiException( Code.VALIDATION_FAILED, where, "The model can't be published: " + where + " " + message,
            List.of( new DatasetProblem( where, message ) ), null );
        }
      }
      plans.add( new Plan( i, dim, path, levelTables ) );
    }
    return plans;
  }

  /** The schema with each planned hierarchy reading its chain of tables. */
  static String rewrite( String schema, List<Plan> plans ) throws Exception {
    if ( plans.isEmpty() ) {
      return schema;
    }
    Document doc = parse( schema );
    for ( Plan p : plans ) {
      Element dimension = dimension( doc, p.dimension.getName() );
      Element hierarchy = dimension == null ? null : child( dimension, "Hierarchy" );
      if ( hierarchy == null ) {
        throw new IllegalStateException( "no dimension \"" + p.dimension.getName() + "\" in the schema" );
      }
      PhysicalSource.Table first = p.path.get( 0 ).getTo();
      hierarchy.setAttribute( "primaryKey", p.path.get( 0 ).getToColumn() );
      hierarchy.setAttribute( "primaryKeyTable", alias( first ) );
      Element table = child( hierarchy, "Table" );
      Element join = join( doc, p.path, 0 );
      if ( table != null ) {
        hierarchy.replaceChild( join, table );
      } else {
        hierarchy.insertBefore( join, child( hierarchy, "Level" ) );
      }
      List<Element> levels = children( hierarchy, "Level" );
      for ( int i = 0; i < levels.size() && i < p.levelTables.size(); i++ ) {
        if ( p.levelTables.get( i ) != null ) {
          levels.get( i ).setAttribute( "table", alias( p.levelTables.get( i ) ) );
        }
      }
    }
    return write( doc );
  }

  /** The tables from {@code path[k].to} on, joined one after another (the right-hand side nests). */
  private static Element join( Document doc, List<PhysicalSource.Join> path, int k ) {
    PhysicalSource.Table t = path.get( k ).getTo();
    if ( k == path.size() - 1 ) {
      return table( doc, t );
    }
    PhysicalSource.Join next = path.get( k + 1 );
    Element j = doc.createElement( "Join" );
    j.setAttribute( "leftKey", next.getFromColumn() );
    j.setAttribute( "rightAlias", alias( next.getTo() ) );
    j.setAttribute( "rightKey", next.getToColumn() );
    j.appendChild( table( doc, t ) );
    j.appendChild( join( doc, path, k + 1 ) );
    return j;
  }

  private static Element table( Document doc, PhysicalSource.Table t ) {
    Element e = doc.createElement( "Table" );
    e.setAttribute( "name", t.getName() );
    if ( t.getSchema() != null ) {
      e.setAttribute( "schema", t.getSchema() );
    }
    if ( t.getAlias() != null ) {
      e.setAttribute( "alias", t.getAlias() );
    }
    return e;
  }

  /** The name Mondrian's SQL uses for a table: its alias when it is used under another name. */
  private static String alias( PhysicalSource.Table t ) {
    return t.getAlias() != null ? t.getAlias() : t.getName();
  }

  /**
   * A table used under several names (CWBA-187, such as ORDER_DATE and SHIP_DATE for one time table): each dimension on
   * it reads the table under its own alias, so a query using two of them joins the table twice. Unchanged when the
   * source has no aliases.
   */
  static String aliases( String schema, PhysicalSource source, DatasetDefinition.Model model ) throws Exception {
    if ( schema == null || model == null || source.getTables().stream().noneMatch( t -> t.getAlias() != null ) ) {
      return schema;
    }
    Document doc = parse( schema );
    for ( DatasetDefinition.Dimension dim : model.getDimensions() ) {
      Element dimension = dimension( doc, dim.getName() );
      Element hierarchy = dimension == null ? null : child( dimension, "Hierarchy" );
      Element table = hierarchy == null ? null : child( hierarchy, "Table" );
      if ( table == null || table.hasAttribute( "alias" ) ) {
        continue; // a degenerate dimension, or a snowflake's join (aliased already)
      }
      for ( String level : dim.getLevels() ) {
        PhysicalSource.Table t = source.tableOf( level );
        if ( t != null && t.getAlias() != null && t.getName().equals( table.getAttribute( "name" ) ) ) {
          table.setAttribute( "alias", t.getAlias() );
          break;
        }
      }
    }
    return write( doc );
  }

  private static Document parse( String schema ) throws Exception {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
    f.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
    return f.newDocumentBuilder().parse( new ByteArrayInputStream( schema.getBytes( StandardCharsets.UTF_8 ) ) );
  }

  private static String write( Document doc ) throws Exception {
    // The JDK's own serializer: attributes in order, on the element's line (another on the classpath may not).
    Transformer t = TransformerFactory.newDefaultInstance().newTransformer();
    t.setOutputProperty( OutputKeys.OMIT_XML_DECLARATION, "yes" );
    t.setOutputProperty( OutputKeys.INDENT, "yes" );
    t.setOutputProperty( "{http://xml.apache.org/xslt}indent-amount", "2" );
    StringWriter out = new StringWriter();
    t.transform( new DOMSource( doc ), new StreamResult( out ) );
    return out.toString().replaceAll( "(?m)^[ \\t]*\\r?\\n", "" );
  }

  private static Element dimension( Document doc, String name ) {
    NodeList all = doc.getElementsByTagName( "Dimension" );
    for ( int i = 0; i < all.getLength(); i++ ) {
      Element e = (Element) all.item( i );
      if ( name.equals( e.getAttribute( "name" ) ) ) {
        return e;
      }
    }
    return null;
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
