/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * CWDI-473: the DuckDB driver jars under the server's system folder, by version. DuckDB's native library loads once
 * per JVM, so two versions (say, this plugin's and a Kettle plugin's) make one of them fail. Folders whose name starts
 * with a dot (package caches) are not looked in.
 */
public final class DuckDbVersions {

  private static final Pattern JAR = Pattern.compile( "duckdb_jdbc-([0-9][0-9A-Za-z.\\-]*)\\.jar" );
  private static final int MAX_DEPTH = 8;

  private DuckDbVersions() {
  }

  /** Version to the folders (relative to {@code root}, with /) that have that version's jar. */
  public static Map<String, TreeSet<String>> find( Path root ) {
    Map<String, TreeSet<String>> found = new TreeMap<>();
    if ( root == null || !Files.isDirectory( root ) ) {
      return found;
    }
    try {
      Files.walkFileTree( root, java.util.EnumSet.noneOf( java.nio.file.FileVisitOption.class ), MAX_DEPTH,
        new SimpleFileVisitor<Path>() {
          @Override
          public FileVisitResult preVisitDirectory( Path dir, BasicFileAttributes attrs ) {
            Path name = dir.getFileName();
            return !dir.equals( root ) && name != null && name.toString().startsWith( "." )
              ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile( Path file, BasicFileAttributes attrs ) {
            Matcher m = JAR.matcher( file.getFileName().toString() );
            if ( m.matches() ) {
              String folder = root.relativize( file.getParent() ).toString().replace( '\\', '/' );
              found.computeIfAbsent( m.group( 1 ), v -> new TreeSet<>() ).add( folder );
            }
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFileFailed( Path file, IOException e ) {
            return FileVisitResult.CONTINUE;
          }
        } );
    } catch ( IOException e ) {
      // what was found so far
    }
    return found;
  }

  /** The message to log when there is more than one version, else null. */
  public static String problem( Path root ) {
    Map<String, TreeSet<String>> found = find( root );
    if ( found.size() < 2 ) {
      return null;
    }
    List<String> each = new ArrayList<>();
    found.forEach( ( version, folders ) -> each.add( version + " (" + String.join( ", ", folders ) + ")" ) );
    return "There are " + found.size() + " versions of the DuckDB driver in the server: "
      + each.stream().collect( Collectors.joining( "; " ) )
      + ". DuckDB loads its native library once, so parts using another version fail. Keep one version.";
  }
}
