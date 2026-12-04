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

package org.pentaho.platform.dataaccess.dataset.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * What changed between two versions of a dataset (CWBA-76): its name and description, source, fields, model
 * (dimensions, measures), relationships and row security. Each change names what changed, how, and its values
 * before and after.
 */
public final class DatasetDiff {

  public enum Kind { ADDED, REMOVED, CHANGED }

  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "section", "kind", "name", "fields", "before", "after" } )
  public static final class Change {
    private final String section;
    private final Kind kind;
    private final String name;
    private final List<String> fields;
    private final JsonNode before;
    private final JsonNode after;

    Change( String section, Kind kind, String name, List<String> fields, JsonNode before, JsonNode after ) {
      this.section = section;
      this.kind = kind;
      this.name = name;
      this.fields = fields;
      this.before = before;
      this.after = after;
    }

    /** name, description, source, columns, dimensions, measures, relationships or security. */
    public String getSection() {
      return section;
    }

    public Kind getKind() {
      return kind;
    }

    /** Which column, dimension, measure, relationship or rule; null for a section changed as a whole. */
    public String getName() {
      return name;
    }

    /** For a changed item, the properties that differ (label, type, aggregation…). */
    public List<String> getFields() {
      return fields;
    }

    public JsonNode getBefore() {
      return before;
    }

    public JsonNode getAfter() {
      return after;
    }
  }

  private DatasetDiff() {
  }

  /** The changes from {@code before} to {@code after} (definition JSON). */
  public static List<Change> between( JsonNode before, JsonNode after ) {
    List<Change> out = new ArrayList<>();
    for ( String scalar : new String[] { "name", "description" } ) {
      JsonNode a = before.path( scalar );
      JsonNode b = after.path( scalar );
      if ( !a.equals( b ) ) {
        out.add( new Change( scalar, Kind.CHANGED, null, null, value( a ), value( b ) ) );
      }
    }
    if ( !before.path( "source" ).equals( after.path( "source" ) ) ) {
      out.add( new Change( "source", Kind.CHANGED, null, fields( before.path( "source" ), after.path( "source" ) ),
        value( before.path( "source" ) ), value( after.path( "source" ) ) ) );
    }
    items( out, "columns", before.path( "columns" ), after.path( "columns" ), c -> c.path( "name" ).asText() );
    items( out, "dimensions", before.path( "model" ).path( "dimensions" ), after.path( "model" ).path( "dimensions" ),
      c -> c.path( "name" ).asText() );
    items( out, "measures", before.path( "model" ).path( "measures" ), after.path( "model" ).path( "measures" ),
      c -> c.path( "name" ).asText() );
    items( out, "relationships", before.path( "relationships" ), after.path( "relationships" ),
      r -> r.path( "fromTable" ).asText() + "." + r.path( "fromColumn" ).asText() + " → " + r.path( "toTable" ).asText() + "."
        + r.path( "toColumn" ).asText() );
    // A rule is what it says: one changed is one removed and one added.
    items( out, "security", before.path( "security" ).path( "rules" ), after.path( "security" ).path( "rules" ), DatasetDiff::rule );
    return out;
  }

  private static String rule( JsonNode r ) {
    String who = r.hasNonNull( "role" ) ? "role " + r.get( "role" ).asText() : r.hasNonNull( "user" ) ? "user " + r.get( "user" ).asText()
      : "everyone";
    String rows = r.path( "allRows" ).asBoolean() ? "all rows"
      : r.hasNonNull( "attribute" ) ? r.path( "column" ).asText() + " = attribute " + r.get( "attribute" ).asText()
      : r.path( "column" ).asText() + " in " + r.path( "values" ).toString();
    return who + ": " + rows;
  }

  private static void items( List<Change> out, String section, JsonNode before, JsonNode after, Function<JsonNode, String> key ) {
    Map<String, JsonNode> a = byKey( before, key );
    Map<String, JsonNode> b = byKey( after, key );
    for ( Map.Entry<String, JsonNode> e : a.entrySet() ) {
      JsonNode now = b.get( e.getKey() );
      if ( now == null ) {
        out.add( new Change( section, Kind.REMOVED, e.getKey(), null, e.getValue(), null ) );
      } else if ( !now.equals( e.getValue() ) ) {
        out.add( new Change( section, Kind.CHANGED, e.getKey(), fields( e.getValue(), now ), e.getValue(), now ) );
      }
    }
    for ( Map.Entry<String, JsonNode> e : b.entrySet() ) {
      if ( !a.containsKey( e.getKey() ) ) {
        out.add( new Change( section, Kind.ADDED, e.getKey(), null, null, e.getValue() ) );
      }
    }
  }

  private static Map<String, JsonNode> byKey( JsonNode list, Function<JsonNode, String> key ) {
    Map<String, JsonNode> out = new LinkedHashMap<>();
    if ( list != null && list.isArray() ) {
      list.forEach( item -> out.putIfAbsent( key.apply( item ), item ) );
    }
    return out;
  }

  /** The properties of two objects that differ. */
  private static List<String> fields( JsonNode a, JsonNode b ) {
    Set<String> names = new LinkedHashSet<>();
    for ( JsonNode n : new JsonNode[] { a, b } ) {
      for ( Iterator<String> it = n.fieldNames(); it.hasNext(); ) {
        names.add( it.next() );
      }
    }
    List<String> out = new ArrayList<>();
    for ( String name : names ) {
      if ( !a.path( name ).equals( b.path( name ) ) ) {
        out.add( name );
      }
    }
    return out;
  }

  private static JsonNode value( JsonNode n ) {
    return n == null || n.isMissingNode() ? NullNode.getInstance() : n;
  }
}
