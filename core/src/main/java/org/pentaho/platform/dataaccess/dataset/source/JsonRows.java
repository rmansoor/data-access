/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A JSON file read as rows (CWBA-77), for the file pipeline: the header line, then each row's values as text, so
 * column types are detected as for CSV. {@code jsonPath} says where the rows are:
 * <ul>
 *   <li>none (or {@code $}): the document, an array of records or one record;</li>
 *   <li>{@code data.items} or {@code data.items[*]}: each element of that array;</li>
 *   <li>{@code orders[*].lines[*]}: a row per line, with its order's own fields as {@code orders.<field>}.</li>
 * </ul>
 * Nested objects become {@code a.b} columns; arrays of values one {@code ", "}-separated text; arrays of records JSON.
 */
public final class JsonRows {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Pattern SEGMENT = Pattern.compile( "([^.\\[\\]]*)(\\[\\*?\\])?" );

  private JsonRows() {
  }

  private static final class Segment {
    final String key;
    final boolean each;

    Segment( String key, boolean each ) {
      this.key = key;
      this.each = each;
    }
  }

  /** Refuses a path that isn't one (IllegalArgumentException, saying why). */
  public static void check( String jsonPath ) {
    parse( jsonPath );
  }

  /** The selector's segments; refused when it isn't one. */
  static List<Segment> parse( String jsonPath ) {
    List<Segment> out = new ArrayList<>();
    String p = jsonPath == null ? "" : jsonPath.trim();
    if ( p.startsWith( "$" ) ) {
      p = p.substring( 1 );
    }
    if ( p.startsWith( "." ) ) {
      p = p.substring( 1 );
    }
    if ( p.isEmpty() ) {
      return out;
    }
    for ( String part : p.split( "\\.", -1 ) ) {
      Matcher m = SEGMENT.matcher( part );
      if ( part.isEmpty() || !m.matches() ) {
        throw new IllegalArgumentException( "\"" + jsonPath + "\" isn't a path such as data.items[*] or orders[*].lines[*]" );
      }
      out.add( new Segment( m.group( 1 ), m.group( 2 ) != null ) );
    }
    return out;
  }

  /** The rows, header first: {@code handler} gets each line until it returns false. */
  static void each( Path path, String jsonPath, CsvSourceAdapter.LineHandler handler ) throws IOException {
    JsonNode root;
    try ( InputStream in = Files.newInputStream( path ) ) {
      root = MAPPER.readTree( in );
    }
    List<Map<String, String>> rows = rows( root, parse( jsonPath ) );
    Set<String> header = new LinkedHashSet<>();
    rows.forEach( r -> header.addAll( r.keySet() ) );
    List<String> names = new ArrayList<>( header );
    if ( !handler.line( names, 1 ) ) {
      return;
    }
    long n = 1;
    for ( Map<String, String> r : rows ) {
      List<String> values = new ArrayList<>( names.size() );
      for ( String name : names ) {
        String v = r.get( name );
        values.add( v == null ? "" : v );
      }
      if ( !handler.line( values, ++n ) ) {
        return;
      }
    }
  }

  /**
   * CWBA-1055: the rows of a JSON file as the file pipeline reads them, keeping the first {@code keep}; for comparing
   * with another way of reading the same source.
   */
  public static RowsSample sample( Path path, String jsonPath, int keep ) throws IOException {
    List<String> columns = new ArrayList<>();
    List<List<String>> rows = new ArrayList<>();
    long[] total = { 0 };
    each( path, jsonPath, ( values, line ) -> {
      if ( line == 1 ) {
        columns.addAll( values );
      } else {
        total[ 0 ]++;
        if ( rows.size() < keep ) {
          rows.add( values );
        }
      }
      return true;
    } );
    return new RowsSample( columns, rows, total[ 0 ] );
  }

  static List<Map<String, String>> rows( JsonNode root, List<Segment> path ) {
    List<Map<String, String>> out = new ArrayList<>();
    walk( root, path, 0, new LinkedHashMap<>(), out );
    return out;
  }

  private static void walk( JsonNode node, List<Segment> path, int i, Map<String, String> parent, List<Map<String, String>> out ) {
    if ( node == null || node.isMissingNode() || node.isNull() ) {
      return;
    }
    if ( i == path.size() ) {
      if ( node.isArray() ) {
        node.forEach( e -> out.add( record( e, parent ) ) );
      } else {
        out.add( record( node, parent ) );
      }
      return;
    }
    Segment s = path.get( i );
    JsonNode child = s.key.isEmpty() ? node : node.get( s.key );
    if ( child == null ) {
      return;
    }
    boolean last = i == path.size() - 1;
    if ( s.each && child.isArray() ) {
      for ( JsonNode e : child ) {
        if ( last ) {
          out.add( record( e, parent ) );
        } else {
          // Its own fields go along to each row below it.
          Map<String, String> next = new LinkedHashMap<>( parent );
          if ( e.isObject() ) {
            for ( Iterator<Map.Entry<String, JsonNode>> it = e.fields(); it.hasNext(); ) {
              Map.Entry<String, JsonNode> f = it.next();
              if ( !f.getValue().isContainerNode() ) {
                next.put( ( s.key.isEmpty() ? "" : s.key + "." ) + f.getKey(), text( f.getValue() ) );
              }
            }
          }
          walk( e, path, i + 1, next, out );
        }
      }
    } else {
      walk( child, path, i + 1, parent, out );
    }
  }

  private static Map<String, String> record( JsonNode e, Map<String, String> parent ) {
    Map<String, String> r = new LinkedHashMap<>( parent );
    if ( e.isObject() ) {
      flatten( e, "", r );
    } else {
      r.put( "value", text( e ) );
    }
    return r;
  }

  private static void flatten( JsonNode o, String prefix, Map<String, String> out ) {
    for ( Iterator<Map.Entry<String, JsonNode>> it = o.fields(); it.hasNext(); ) {
      Map.Entry<String, JsonNode> f = it.next();
      String name = prefix + f.getKey();
      JsonNode v = f.getValue();
      if ( v.isObject() ) {
        flatten( v, name + ".", out );
      } else if ( v.isArray() ) {
        boolean values = true;
        for ( JsonNode e : v ) {
          values &= !e.isContainerNode();
        }
        if ( values ) {
          List<String> parts = new ArrayList<>();
          v.forEach( e -> parts.add( text( e ) ) );
          out.put( name, String.join( ", ", parts ) );
        } else {
          out.put( name, v.toString() );
        }
      } else {
        out.put( name, text( v ) );
      }
    }
  }

  private static String text( JsonNode v ) {
    return v == null || v.isNull() ? null : v.asText();
  }
}
