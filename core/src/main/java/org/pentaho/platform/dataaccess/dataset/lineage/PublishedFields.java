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
package org.pentaho.platform.dataaccess.dataset.lineage;

import org.pentaho.metadata.model.Category;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.platform.dataaccess.dataset.model.DatasetModelGenerator;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The names reports use to read a published dataset (CWBA-80): the reporting models' logical column ids (what MQL
 * selects) and the cube's MDX names ({@code [Measures].[Sales]}, {@code [Time].[Years]}, with the hierarchy too when it
 * is named: {@code [Time.Fiscal].[Years]}). An edit that drops one breaks the reports that use it.
 */
public final class PublishedFields {

  private PublishedFields() {
  }

  public static Set<String> of( DatasetModelGenerator.Generated g ) {
    Set<String> out = new TreeSet<>();
    for ( LogicalModel m : g.getDomain().getLogicalModels() ) {
      for ( Category c : m.getCategories() ) {
        for ( LogicalColumn lc : c.getLogicalColumns() ) {
          out.add( lc.getId() );
        }
      }
    }
    if ( g.getMondrianSchema() != null ) {
      out.addAll( mdx( g.getMondrianSchema() ) );
    }
    return out;
  }

  static Set<String> mdx( String schema ) {
    Set<String> out = new TreeSet<>();
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
      f.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
      Document doc = f.newDocumentBuilder().parse( new InputSource( new StringReader( schema ) ) );
      // Shared dimensions, by name, for the cubes that use them under another name.
      Map<String, Element> shared = new HashMap<>();
      NodeList dims = doc.getElementsByTagName( "Dimension" );
      for ( int i = 0; i < dims.getLength(); i++ ) {
        Element d = (Element) dims.item( i );
        if ( "Schema".equals( d.getParentNode().getNodeName() ) ) {
          shared.put( d.getAttribute( "name" ), d );
        } else {
          levels( d.getAttribute( "name" ), d, out );
        }
      }
      NodeList usages = doc.getElementsByTagName( "DimensionUsage" );
      for ( int i = 0; i < usages.getLength(); i++ ) {
        Element u = (Element) usages.item( i );
        Element d = shared.get( u.getAttribute( "source" ) );
        if ( d != null ) {
          levels( u.getAttribute( "name" ), d, out );
        }
      }
      NodeList measures = doc.getElementsByTagName( "Measure" );
      for ( int i = 0; i < measures.getLength(); i++ ) {
        out.add( "[Measures].[" + ( (Element) measures.item( i ) ).getAttribute( "name" ) + "]" );
      }
      NodeList calcs = doc.getElementsByTagName( "CalculatedMember" );
      for ( int i = 0; i < calcs.getLength(); i++ ) {
        Element c = (Element) calcs.item( i );
        if ( "Measures".equalsIgnoreCase( c.getAttribute( "dimension" ) ) ) {
          out.add( "[Measures].[" + c.getAttribute( "name" ) + "]" );
        }
      }
    } catch ( Exception e ) {
      throw new IllegalStateException( "The Mondrian schema couldn't be read", e );
    }
    return out;
  }

  private static void levels( String dimension, Element d, Set<String> out ) {
    NodeList hierarchies = d.getElementsByTagName( "Hierarchy" );
    for ( int h = 0; h < hierarchies.getLength(); h++ ) {
      Element hierarchy = (Element) hierarchies.item( h );
      String hn = hierarchy.getAttribute( "name" );
      NodeList levels = hierarchy.getElementsByTagName( "Level" );
      for ( int l = 0; l < levels.getLength(); l++ ) {
        String level = ( (Element) levels.item( l ) ).getAttribute( "name" );
        if ( hn.isEmpty() || hn.equals( dimension ) ) {
          out.add( "[" + dimension + "].[" + level + "]" );
        } else {
          out.add( "[" + dimension + "." + hn + "].[" + level + "]" );
        }
      }
    }
  }
}
