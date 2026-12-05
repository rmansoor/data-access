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

import org.pentaho.metadata.model.Category;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.SqlDataSource;
import org.pentaho.metadata.model.SqlPhysicalModel;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.model.DatasetModelGenerator;
import org.pentaho.platform.dataaccess.dataset.model.PhysicalSource;
import org.pentaho.platform.dataaccess.dataset.model.PublishedIds;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What publishing an upgraded definition would change for saved reports (CWBA-64), found by generating
 * what it would publish, offline, and comparing with what the wizard published:
 * <ul>
 *   <li>Interactive Reports and Report Designer name the domain, the model, and each field by its
 *   category's id and its own id;</li>
 *   <li>Analyzer names the cube, and dimensions, hierarchies, levels and measures by name.</li>
 * </ul>
 * Nothing is published. An empty list means saved reports keep working after the dataset is published.
 */
public final class RepublishCheck {

  /** The outcome: the differences, or why the definition can't be published as it is. */
  public static final class Result {
    private final List<String> differences;
    private final String unpublishable;

    Result( List<String> differences, String unpublishable ) {
      this.differences = List.copyOf( differences );
      this.unpublishable = unpublishable;
    }

    /** What saved reports would no longer find after publishing, in words for an administrator. */
    public List<String> getDifferences() {
      return differences;
    }

    /** Why the definition can't be published until it is edited, or null. */
    public String getUnpublishable() {
      return unpublishable;
    }
  }

  private RepublishCheck() {
  }

  /**
   * @param original         the wizard's domain
   * @param originalMondrian the wizard's Mondrian schema, or null when it published none (or it can't be read)
   */
  public static Result check( Domain original, String originalMondrian, DatasetDefinition d ) {
    SqlDataSource ds = null;
    for ( org.pentaho.metadata.model.IPhysicalModel pm : original.getPhysicalModels() ) {
      if ( pm instanceof SqlPhysicalModel ) {
        ds = ( (SqlPhysicalModel) pm ).getDatasource();
        break;
      }
    }
    DatasetModelGenerator.Generated g;
    try {
      PhysicalSource source = PhysicalSource.of( d, d.getSource().getConnection(), ds );
      g = new DatasetModelGenerator().generate( d, source, PublishedIds.of( d ) );
    } catch ( DatasetApiException e ) {
      return new Result( List.of(), e.getMessage() );
    }
    List<String> out = new ArrayList<>();
    reporting( original, g.getDomain(), d, out );
    analysis( originalMondrian, g.getMondrianSchema(), out );
    return new Result( out, null );
  }

  private static void reporting( Domain original, Domain generated, DatasetDefinition d, List<String> out ) {
    LogicalModel was = WizardSourceConverter.wizardModel( original );
    LogicalModel now = null;
    for ( LogicalModel m : generated.getLogicalModels() ) {
      if ( m.getId().equals( d.getLegacy().getModelId() ) ) {
        now = m;
      }
    }
    if ( was == null ) {
      return;
    }
    if ( now == null ) {
      out.add( "The reporting model \"" + was.getId() + "\" would not be published" );
      return;
    }
    Map<String, Map<String, LogicalColumn>> fields = new LinkedHashMap<>();
    for ( Category c : now.getCategories() ) {
      Map<String, LogicalColumn> ids = fields.computeIfAbsent( c.getId(), k -> new LinkedHashMap<>() );
      c.getLogicalColumns().forEach( lc -> ids.put( lc.getId(), lc ) );
    }
    for ( Category c : was.getCategories() ) {
      Map<String, LogicalColumn> ids = fields.get( c.getId() );
      if ( ids == null ) {
        out.add( "Category \"" + c.getId() + "\" would be gone: reports using its fields would no longer open" );
        continue;
      }
      for ( LogicalColumn lc : c.getLogicalColumns() ) {
        LogicalColumn kept = ids.get( lc.getId() );
        if ( kept == null ) {
          out.add( "Field \"" + WizardSourceConverter.text( lc, "en_US" ) + "\" (" + c.getId() + "." + lc.getId()
            + ") would be gone: reports using it would no longer open" );
        } else if ( !reads( lc ).equalsIgnoreCase( reads( kept ) ) ) {
          // The same id over another column: reports would open, showing other values.
          out.add( "Field \"" + WizardSourceConverter.text( lc, "en_US" ) + "\" (" + c.getId() + "." + lc.getId() + ") would read "
            + reads( kept ) + " instead of " + reads( lc ) + ": reports using it would show other values" );
        }
      }
    }
  }

  /** The table and column a field reads, as the database names them ("TABLE.COLUMN"; a query's columns by name). */
  private static String reads( LogicalColumn lc ) {
    if ( lc.getPhysicalColumn() == null ) {
      return "?";
    }
    Object column = lc.getPhysicalColumn().getProperty( org.pentaho.metadata.model.SqlPhysicalColumn.TARGET_COLUMN );
    org.pentaho.metadata.model.IPhysicalTable t = lc.getPhysicalColumn().getPhysicalTable();
    Object table = t == null ? null : t.getProperty( org.pentaho.metadata.model.SqlPhysicalTable.TARGET_TABLE );
    Object type = t == null ? null : t.getProperty( org.pentaho.metadata.model.SqlPhysicalTable.TARGET_TABLE_TYPE );
    String tableName = type == org.pentaho.metadata.model.concept.types.TargetTableType.INLINE_SQL || table == null ? "" : table + ".";
    return tableName + ( column == null ? lc.getPhysicalColumn().getId() : column );
  }

  private static void analysis( String was, String now, List<String> out ) {
    if ( was == null ) {
      return;
    }
    if ( now == null ) {
      out.add( "The Mondrian cube would be removed: the dataset's model has no measures" );
      return;
    }
    Names a = names( was );
    Names b = names( now );
    if ( a == null || b == null ) {
      out.add( "The Mondrian schema couldn't be compared" );
      return;
    }
    missing( a.cubes, b.cubes, "Cube", out );
    missing( a.dimensions, b.dimensions, "Dimension", out );
    missing( a.levels, b.levels, "Level", out );
    missing( a.measures, b.measures, "Measure", out );
  }

  private static void missing( Set<String> was, Set<String> now, String what, List<String> out ) {
    for ( String n : was ) {
      if ( !now.contains( n ) ) {
        out.add( what + " \"" + n.replace( "\u0000", " > " ) + "\" would be gone: Analyzer reports using it would lose it" );
      }
    }
  }

  private static final class Names {
    final Set<String> cubes = new LinkedHashSet<>();
    final Set<String> dimensions = new LinkedHashSet<>();
    final Set<String> levels = new LinkedHashSet<>();
    final Set<String> measures = new LinkedHashSet<>();
  }

  /** The names Analyzer reports use; null when the schema isn't readable XML. */
  private static Names names( String schema ) {
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
      f.setExpandEntityReferences( false );
      DocumentBuilder b = f.newDocumentBuilder();
      Document doc = b.parse( new ByteArrayInputStream( schema.getBytes( StandardCharsets.UTF_8 ) ) );
      Names n = new Names();
      each( doc, "Cube", e -> n.cubes.add( e.getAttribute( "name" ) ) );
      // Shared dimensions are used under their usage's name; levels by dimension and level name.
      each( doc, "DimensionUsage", e -> n.dimensions.add( e.getAttribute( "name" ) ) );
      each( doc, "Dimension", e -> {
        n.dimensions.add( e.getAttribute( "name" ) );
        NodeList levels = e.getElementsByTagName( "Level" );
        for ( int i = 0; i < levels.getLength(); i++ ) {
          n.levels.add( e.getAttribute( "name" ) + "\u0000" + ( (Element) levels.item( i ) ).getAttribute( "name" ) );
        }
      } );
      each( doc, "Measure", e -> n.measures.add( e.getAttribute( "name" ) ) );
      return n;
    } catch ( Exception e ) {
      return null;
    }
  }

  private static void each( Document doc, String tag, java.util.function.Consumer<Element> f ) {
    NodeList list = doc.getElementsByTagName( tag );
    for ( int i = 0; i < list.getLength(); i++ ) {
      f.accept( (Element) list.item( i ) );
    }
  }
}
