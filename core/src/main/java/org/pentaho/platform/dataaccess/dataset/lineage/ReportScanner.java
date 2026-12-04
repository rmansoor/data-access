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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads what a report file uses (CWBA-80), without running it:
 * <ul>
 *   <li>.prpt and .prpti (zips): each datasource's metadata domain ({@code pmd-ds}: {@code domain=}, MQL
 *   {@code <domain_id>}, its {@code <model_id>} and selected {@code <column>}s) and Mondrian catalog
 *   ({@code mondrian:/Name}, an olap4j {@code Catalog} property);</li>
 *   <li>.xanalyzer: {@code catalog=}, {@code cube=} and every {@code formula=} it shows or filters on;</li>
 *   <li>.cda: {@code <Catalog>} and metadata {@code <DomainId>};</li>
 *   <li>.xdash: the MQL and catalogs in it, and the reports it shows (a second hop);</li>
 *   <li>Studio .xview, .xtable, .xboard (JSON): every {@code catalog} and {@code domain} key, with {@code cube} or
 *   {@code model} beside it.</li>
 * </ul>
 */
public final class ReportScanner {

  /** The file types read, by extension. */
  public static final Set<String> TYPES = Set.of( "prpt", "prpti", "xanalyzer", "cda", "xdash", "xview", "xtable", "xboard" );

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Pattern DOMAIN_ATTR = Pattern.compile( "\\bdomain=\"([^\"]+)\"" );
  private static final Pattern DOMAIN_ID = Pattern.compile( "<domain_id>([^<]+)</domain_id>" );
  private static final Pattern MODEL_ID = Pattern.compile( "<model_id>([^<]+)</model_id>" );
  private static final Pattern MQL_COLUMN = Pattern.compile( "<column>([^<]+)</column>" );
  private static final Pattern MONDRIAN = Pattern.compile( "mondrian:/+([^<\"'&]+)" );
  private static final Pattern OLAP4J_CATALOG = Pattern.compile( "name=\"Catalog\"[^>]*>([^<]+)<" );
  private static final Pattern CDA_CATALOG = Pattern.compile( "<Catalog>([^<]+)</Catalog>" );
  private static final Pattern CDA_DOMAIN = Pattern.compile( "<DomainId>([^<]+)</DomainId>" );
  private static final Pattern CATALOG_ATTR = Pattern.compile( "\\bcatalog=\"([^\"]+)\"" );
  private static final Pattern CUBE_ATTR = Pattern.compile( "\\bcube=\"([^\"]+)\"" );
  private static final Pattern FORMULA = Pattern.compile( "\\bformula=\"([^\"]+)\"" );
  /** A repository path to another report, as a dashboard names the ones it shows. */
  private static final Pattern REPORT_PATH = Pattern.compile( "(/[^\"<>'&\\n]+\\.(?:prpt|prpti|xanalyzer|xview|xtable))" );
  /** Larger entries aren't datasource definitions: not read. */
  private static final int MAX_ENTRY = 8 * 1024 * 1024;

  private ReportScanner() {
  }

  /** What a report file reads, and the other reports it shows (dashboards). */
  public static final class Found {
    public final List<ReportReference> references;
    public final Set<String> uses;

    Found( List<ReportReference> references, Set<String> uses ) {
      this.references = references;
      this.uses = uses;
    }
  }

  public static String type( String path ) {
    int dot = path.lastIndexOf( '.' );
    return dot < 0 ? "" : path.substring( dot + 1 ).toLowerCase( Locale.ROOT );
  }

  /** Reads a file; one that can't be read uses nothing. */
  public static Found scan( String path, byte[] bytes ) {
    Refs refs = new Refs();
    Set<String> uses = new LinkedHashSet<>();
    try {
      switch ( type( path ) ) {
        case "prpt":
        case "prpti":
          zip( bytes, refs );
          break;
        case "xanalyzer":
          analyzer( text( bytes ), refs );
          break;
        case "cda":
          cda( text( bytes ), refs );
          break;
        case "xdash":
          String x = text( bytes );
          xml( x, refs );
          analyzer( x, refs );
          Matcher m = REPORT_PATH.matcher( x );
          while ( m.find() ) {
            uses.add( m.group( 1 ) );
          }
          break;
        case "xview":
        case "xtable":
        case "xboard":
          json( MAPPER.readTree( bytes ), refs, uses );
          break;
        default:
          break;
      }
    } catch ( IOException | RuntimeException e ) {
      // A file that isn't what its name says reads nothing.
    }
    uses.remove( path );
    return new Found( refs.list(), uses );
  }

  private static void zip( byte[] bytes, Refs refs ) throws IOException {
    try ( ZipInputStream in = new ZipInputStream( new ByteArrayInputStream( bytes ) ) ) {
      for ( ZipEntry e; ( e = in.getNextEntry() ) != null; ) {
        String n = e.getName();
        if ( !e.isDirectory() && n.contains( "datasources/" ) && n.endsWith( ".xml" ) ) {
          xml( new String( in.readNBytes( MAX_ENTRY ), StandardCharsets.UTF_8 ), refs );
        }
      }
    }
  }

  /** A datasource definition: XML whose MQL is escaped inside it. */
  private static void xml( String raw, Refs refs ) {
    String x = unescape( raw );
    // MQL queries: the domain, model and columns of each.
    for ( String query : x.split( "</mql>" ) ) {
      Matcher d = DOMAIN_ID.matcher( query );
      if ( d.find() ) {
        Matcher mo = MODEL_ID.matcher( query );
        ReportReference r = refs.add( ReportReference.Kind.DOMAIN, d.group( 1 ), mo.find() ? mo.group( 1 ).trim() : null );
        Matcher c = MQL_COLUMN.matcher( query );
        while ( c.find() ) {
          r.getFields().add( c.group( 1 ).trim() );
        }
      }
    }
    Matcher d = DOMAIN_ATTR.matcher( x );
    while ( d.find() ) {
      refs.add( ReportReference.Kind.DOMAIN, d.group( 1 ), null );
    }
    for ( Pattern p : List.of( MONDRIAN, OLAP4J_CATALOG ) ) {
      Matcher m = p.matcher( x );
      while ( m.find() ) {
        refs.add( ReportReference.Kind.CATALOG, m.group( 1 ), null );
      }
    }
  }

  private static void analyzer( String x, Refs refs ) {
    Matcher c = CATALOG_ATTR.matcher( x );
    if ( !c.find() ) {
      return;
    }
    Matcher cube = CUBE_ATTR.matcher( x );
    ReportReference r = refs.add( ReportReference.Kind.CATALOG, unescape( c.group( 1 ) ), cube.find() ? unescape( cube.group( 1 ) ) : null );
    Matcher f = FORMULA.matcher( x );
    while ( f.find() ) {
      r.getFields().add( unescape( f.group( 1 ) ) );
    }
  }

  private static void cda( String x, Refs refs ) {
    Matcher c = CDA_CATALOG.matcher( x );
    while ( c.find() ) {
      String v = c.group( 1 ).trim();
      Matcher m = MONDRIAN.matcher( v );
      refs.add( ReportReference.Kind.CATALOG, m.find() ? m.group( 1 ) : v, null );
    }
    Matcher d = CDA_DOMAIN.matcher( x );
    while ( d.find() ) {
      refs.add( ReportReference.Kind.DOMAIN, d.group( 1 ), null );
    }
    xml( x, refs );
  }

  /** Studio files: any object with a catalog (and cube) or a domain (and model); report paths they show. */
  private static void json( JsonNode n, Refs refs, Set<String> uses ) {
    if ( n.isObject() ) {
      if ( n.path( "catalog" ).isTextual() ) {
        refs.add( ReportReference.Kind.CATALOG, n.get( "catalog" ).asText(), n.path( "cube" ).isTextual() ? n.get( "cube" ).asText() : null );
      }
      if ( n.path( "domain" ).isTextual() ) {
        refs.add( ReportReference.Kind.DOMAIN, n.get( "domain" ).asText(), n.path( "model" ).isTextual() ? n.get( "model" ).asText() : null );
      }
      for ( Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext(); ) {
        json( it.next().getValue(), refs, uses );
      }
    } else if ( n.isArray() ) {
      n.forEach( c -> json( c, refs, uses ) );
    } else if ( n.isTextual() ) {
      Matcher m = REPORT_PATH.matcher( n.asText() );
      if ( m.matches() ) {
        uses.add( m.group( 1 ) );
      }
    }
  }

  private static String text( byte[] bytes ) {
    return new String( bytes, StandardCharsets.UTF_8 );
  }

  private static String unescape( String s ) {
    return s.replace( "&lt;", "<" ).replace( "&gt;", ">" ).replace( "&quot;", "\"" ).replace( "&apos;", "'" ).replace( "&amp;", "&" );
  }

  /** References merged by kind, name and model; their fields together. */
  private static final class Refs {
    private final Map<String, ReportReference> byKey = new TreeMap<>();

    ReportReference add( ReportReference.Kind kind, String name, String model ) {
      String n = name.trim().startsWith( "pentaho2://" ) ? name.trim().substring( "pentaho2://".length() ) : name.trim();
      String key = kind + "\u0000" + ReportReference.key( n ) + "\u0000" + ( model == null ? "" : model );
      // A reference without a model is covered by one with: keep one per domain/catalog and model.
      return byKey.computeIfAbsent( key, k -> new ReportReference( kind, n, model ) );
    }

    List<ReportReference> list() {
      // Drop model-less duplicates of a reference that names its model.
      List<ReportReference> out = new ArrayList<>();
      for ( ReportReference r : byKey.values() ) {
        boolean covered = r.getModel() == null && r.getFields().isEmpty() && byKey.values().stream().anyMatch( o -> o != r && o.getKind() == r.getKind()
          && ReportReference.key( o.getName() ).equals( ReportReference.key( r.getName() ) ) );
        if ( !covered ) {
          out.add( r );
        }
      }
      return out;
    }
  }
}
