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

import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Aggregation;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A wizard source's published Mondrian cube (its catalog's first cube): what each measure and level reads, by name.
 * <p>
 * The catalog is what saved Analyzer reports open. A source's metadata domain can lose track of it: the Data Source
 * Wizard import stores the domain with its analysis model copied again, and the cube's measures and levels then point at
 * no column. The converter reads the domain first and asks the catalog for what it can't place.
 */
final class PublishedCube {

  /** A measure: the fact table's column it totals, how, and its format (null: Mondrian's default). */
  static final class Measure {
    final String column;
    final Aggregation aggregation;
    final String format;

    Measure( String column, Aggregation aggregation, String format ) {
      this.column = column;
      this.aggregation = aggregation;
      this.format = format;
    }
  }

  /** A level: the table (null: the hierarchy's or the fact table) and column it reads. */
  static final class Level {
    final String table;
    final String column;

    Level( String table, String column ) {
      this.table = table;
      this.column = column;
    }
  }

  String cubeName;
  String factTable;
  final Map<String, Measure> measures = new LinkedHashMap<>();
  /** Levels by dimension name, then level name (first hierarchy only, as a dataset's dimension has one). */
  final Map<String, Map<String, Level>> levels = new HashMap<>();

  private PublishedCube() {
  }

  /** The schema's first cube, or null when there is none or the schema can't be read. */
  static PublishedCube parse( String schema ) {
    if ( schema == null || schema.trim().isEmpty() ) {
      return null;
    }
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
      f.setExpandEntityReferences( false );
      Document doc = f.newDocumentBuilder().parse( new ByteArrayInputStream( schema.getBytes( StandardCharsets.UTF_8 ) ) );
      NodeList cubes = doc.getElementsByTagName( "Cube" );
      if ( cubes.getLength() == 0 ) {
        return null;
      }
      Element cube = (Element) cubes.item( 0 );
      PublishedCube p = new PublishedCube();
      p.cubeName = cube.getAttribute( "name" );
      Element fact = child( cube, "Table" );
      p.factTable = fact == null ? null : fact.getAttribute( "name" );
      // Shared dimensions, used by the cube under their usage's name.
      Map<String, Element> shared = new HashMap<>();
      for ( Element e : children( doc.getDocumentElement(), "Dimension" ) ) {
        shared.put( e.getAttribute( "name" ), e );
      }
      for ( Element use : children( cube, "DimensionUsage" ) ) {
        Element dim = shared.get( use.getAttribute( "source" ) );
        if ( dim != null ) {
          p.levels.put( use.getAttribute( "name" ), levels( dim, null ) );
        }
      }
      for ( Element dim : children( cube, "Dimension" ) ) {
        p.levels.put( dim.getAttribute( "name" ), levels( dim, p.factTable ) );
      }
      for ( Element m : children( cube, "Measure" ) ) {
        String format = m.getAttribute( "formatString" );
        p.measures.put( m.getAttribute( "name" ), new Measure( m.getAttribute( "column" ), aggregation( m.getAttribute( "aggregator" ) ),
          format.isEmpty() ? null : format ) );
      }
      return p;
    } catch ( Exception | LinkageError e ) {
      return null;
    }
  }

  private static Map<String, Level> levels( Element dimension, String factTable ) {
    Map<String, Level> out = new LinkedHashMap<>();
    Element h = child( dimension, "Hierarchy" );
    if ( h == null ) {
      return out;
    }
    Element t = child( h, "Table" );
    String table = t != null ? t.getAttribute( "name" ) : factTable;
    for ( Element l : children( h, "Level" ) ) {
      String own = l.getAttribute( "table" );
      out.put( l.getAttribute( "name" ), new Level( own.isEmpty() ? table : own, l.getAttribute( "column" ) ) );
    }
    return out;
  }

  static Aggregation aggregation( String aggregator ) {
    switch ( aggregator == null ? "" : aggregator.toLowerCase( Locale.ROOT ) ) {
      case "count":
        return Aggregation.COUNT;
      case "distinct-count":
        return Aggregation.COUNT_DISTINCT;
      case "avg":
        return Aggregation.AVERAGE;
      case "min":
        return Aggregation.MINIMUM;
      case "max":
        return Aggregation.MAXIMUM;
      default:
        return Aggregation.SUM;
    }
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
