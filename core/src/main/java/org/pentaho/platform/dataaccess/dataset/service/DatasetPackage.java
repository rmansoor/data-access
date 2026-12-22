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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * A dataset as files (CWBA-81), to review in Git and promote between servers:
 * <pre>
 *   dataset.json          the definition: connections by name, nothing secret or local to one server
 *   versions.json         its published versions (CWBA-76)
 *   &lt;domain&gt;.xmi           the generated metadata domain (reports)
 *   &lt;catalog&gt;.mondrian.xml the generated Mondrian schema (Analyzer), when there is one
 *   README.md             what the files are, and how to import them
 * </pre>
 * Importing reads {@code dataset.json} (and {@code versions.json}); the generated files are for reading and diffing:
 * the server generates them again on publish, identically.
 */
public final class DatasetPackage {

  public static final String DEFINITION = "dataset.json";
  public static final String VERSIONS = "versions.json";
  public static final String README = "README.md";
  /** The most a package may unzip to: a definition and its history are small. */
  static final long MAX_BYTES = 64L * 1024 * 1024;

  private static final ObjectMapper MAPPER = DatasetJson.mapper();

  /** What a package holds, read. */
  public static final class Contents {
    final DatasetDefinition definition;
    final List<DatasetVersion> versions;

    Contents( DatasetDefinition definition, List<DatasetVersion> versions ) {
      this.definition = definition;
      this.versions = versions;
    }
  }

  private DatasetPackage() {
  }

  /**
   * The definition as it is exported: without what belongs to one server (owner, certification, a loaded file's
   * connection, path and table). The published ids ({@code legacy}) stay, so another server publishes the same names.
   */
  static DatasetDefinition portable( DatasetDefinition stored, DatasetJson json ) {
    DatasetDefinition d = json.read( json.write( stored ) );
    d.setOwner( null );
    d.setCertification( null );
    if ( d.getLegacy() != null ) {
      d.getLegacy().setPublishedAt( null );
    }
    if ( d.getSource() != null && d.getSource().getType() == SourceType.FILE ) {
      d.getSource().setConnection( null );
      FileSource f = d.getSource().getFile();
      if ( f != null ) {
        f.setPath( null );
        f.setOriginalName( null );
        f.setStagingTable( null );
        f.setKeptTable( null );
        f.setMovedFrom( null );
        f.setStagedColumns( null );
        f.setAppended( null );
        // Which remote file was last fetched is this server's business; the connection names stay (no secrets in them).
        if ( f.getRemote() != null ) {
          f.getRemote().setLastFile( null );
          f.getRemote().setTransformationVersion( null );
          // A Helix VFS connection's id is this server's; the importing server finds the connection by name (CWBA-393).
          f.getRemote().setConnectionId( null );
          f.getRemote().setConnectionKind( null );
        }
      }
    }
    return d;
  }

  /** The package: definition, versions, generated files (name to text) and a README. */
  static byte[] write( DatasetDefinition portable, List<DatasetVersion> versions, Map<String, String> generated, DatasetJson json )
    throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try ( ZipOutputStream zip = new ZipOutputStream( out ) ) {
      put( zip, DEFINITION, json.write( portable ) );
      put( zip, VERSIONS, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString( versions ) + "\n" );
      for ( Map.Entry<String, String> g : generated.entrySet() ) {
        put( zip, g.getKey(), g.getValue() );
      }
      put( zip, README, readme( portable, generated ) );
    }
    return out.toByteArray();
  }

  private static void put( ZipOutputStream zip, String name, String text ) throws IOException {
    ZipEntry e = new ZipEntry( name );
    e.setTime( 0 ); // the same dataset gives the same bytes: nothing for Git to see
    zip.putNextEntry( e );
    zip.write( text.getBytes( StandardCharsets.UTF_8 ) );
    zip.closeEntry();
  }

  private static String readme( DatasetDefinition d, Map<String, String> generated ) {
    StringBuilder b = new StringBuilder();
    b.append( "# " ).append( d.getName() ).append( "\n\n" );
    if ( d.getDescription() != null && !d.getDescription().trim().isEmpty() ) {
      b.append( d.getDescription().trim() ).append( "\n\n" );
    }
    b.append( "Dataset `" ).append( d.getId() ).append( "`, exported from Pentaho as files to review and promote.\n\n" );
    b.append( "| File | What it is |\n|---|---|\n" );
    b.append( "| `" ).append( DEFINITION ).append( "` | The dataset: source, columns, model, joins and row rules. What is imported. |\n" );
    b.append( "| `" ).append( VERSIONS ).append( "` | Its published versions: who, when, why, and each definition. |\n" );
    for ( String name : generated.keySet() ) {
      b.append( "| `" ).append( name ).append( "` | " ).append( name.endsWith( ".xmi" )
        ? "The metadata domain reports use (generated; for reading and diffs)." : "The Mondrian schema Analyzer uses (generated)." )
        .append( " |\n" );
    }
    b.append( "\n## Importing\n\n" );
    b.append( "`POST /pentaho/plugin/data-access/api/v2/datasets/import` with this zip (or `dataset.json`) as the body. " );
    b.append( "Without `?apply=true` it only checks: problems, and what would change on that server. " );
    b.append( "With `?apply=true&publish=true` it saves and publishes; the generated files come out the same.\n\n" );
    b.append( "Connections are named, never exported with their passwords: " );
    String connection = d.getSource() == null ? null : d.getSource().getConnection();
    b.append( connection != null ? "the target server needs a connection named `" + connection + "`.\n" : "a file dataset loads its "
      + "file on the target server after importing (the data isn't exported).\n" );
    return b.toString();
  }

  /** Reads a package, or a bare {@code dataset.json}. */
  static Contents read( byte[] body, DatasetJson json ) {
    if ( body == null || body.length == 0 ) {
      throw new DatasetApiException( DatasetApiException.Code.INVALID_REQUEST, "", "Send an exported zip, or a dataset.json", null, null );
    }
    if ( body.length < 2 || body[ 0 ] != 'P' || body[ 1 ] != 'K' ) {
      return new Contents( definition( json, new String( body, StandardCharsets.UTF_8 ) ), List.of() );
    }
    Map<String, String> files = new LinkedHashMap<>();
    long total = 0;
    try ( ZipInputStream zip = new ZipInputStream( new ByteArrayInputStream( body ) ) ) {
      for ( ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry() ) {
        String name = e.getName();
        // Only the files at the top it reads; anything else in the zip is left alone.
        if ( !DEFINITION.equals( name ) && !VERSIONS.equals( name ) ) {
          continue;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[ 8192 ];
        for ( int n; ( n = zip.read( buf ) ) > 0; ) {
          total += n;
          if ( total > MAX_BYTES ) {
            throw new DatasetApiException( DatasetApiException.Code.TOO_LARGE, "", "The package is too large", null, null );
          }
          out.write( buf, 0, n );
        }
        files.put( name, out.toString( StandardCharsets.UTF_8 ) );
      }
    } catch ( IOException e ) {
      throw new DatasetApiException( DatasetApiException.Code.INVALID_REQUEST, "", "The zip can't be read: " + e.getMessage(), null, e );
    }
    if ( !files.containsKey( DEFINITION ) ) {
      throw new DatasetApiException( DatasetApiException.Code.INVALID_REQUEST, DEFINITION, "The zip has no " + DEFINITION, null, null );
    }
    List<DatasetVersion> versions = new ArrayList<>();
    if ( files.containsKey( VERSIONS ) ) {
      try {
        versions = MAPPER.readValue( files.get( VERSIONS ), new TypeReference<List<DatasetVersion>>() { } );
      } catch ( IOException e ) {
        throw new DatasetApiException( DatasetApiException.Code.INVALID_REQUEST, VERSIONS, VERSIONS + " can't be read: "
          + e.getMessage(), null, e );
      }
    }
    return new Contents( definition( json, files.get( DEFINITION ) ), versions );
  }

  private static DatasetDefinition definition( DatasetJson json, String text ) {
    try {
      return json.read( text );
    } catch ( org.pentaho.platform.dataaccess.dataset.DatasetFormatException e ) {
      throw new DatasetApiException( DatasetApiException.Code.INVALID_DEFINITION, e.getPath(), DEFINITION + ": " + e.getMessage(), null, e );
    }
  }
}
