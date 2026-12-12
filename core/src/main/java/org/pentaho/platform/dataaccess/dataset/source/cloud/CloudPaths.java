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
package org.pentaho.platform.dataaccess.dataset.source.cloud;

/**
 * Folders and file names under a cloud connection's root (CWBA-367). A path a user gives is relative to the root and is
 * checked before it reaches PDI, which parses it as part of a URI and substitutes {@code ${variables}} in it: so besides
 * {@code ..} and absolute paths, characters that change how a URI or a variable is read are refused (an encoded
 * {@code %2e%2e}, {@code ?}, {@code #}, {@code @}, {@code :}, {@code $}, backslashes and control characters).
 * Object names with those characters can't be read through a connection; that is the price of a path that can't
 * escape.
 */
public final class CloudPaths {

  private CloudPaths() {
  }

  /** The longest path accepted. */
  public static final int MAX_PATH = 1024;

  /** Why {@code path} (a folder under the root, slashes between its parts) isn't safe, or null when it is. */
  public static String problem( String path ) {
    if ( path == null || path.isEmpty() ) {
      return null;
    }
    if ( path.length() > MAX_PATH ) {
      return "is longer than " + MAX_PATH + " characters";
    }
    if ( path.startsWith( "/" ) ) {
      return "must be a folder under the connection's root, not an absolute path";
    }
    for ( int i = 0; i < path.length(); i++ ) {
      char ch = path.charAt( i );
      if ( ch < 0x20 || ch == 0x7f ) {
        return "contains a control character";
      }
      if ( "\\%?#@:$*\"<>|".indexOf( ch ) >= 0 ) {
        return "contains '" + ch + "', which isn't allowed in a path";
      }
    }
    String trimmed = path.endsWith( "/" ) ? path.substring( 0, path.length() - 1 ) : path;
    for ( String part : trimmed.split( "/", -1 ) ) {
      if ( part.isEmpty() ) {
        return "contains an empty folder name (//)";
      }
      if ( part.equals( "." ) || part.equals( ".." ) ) {
        return "may not contain . or .. folders";
      }
      if ( !part.equals( part.trim() ) ) {
        return "has a folder name that starts or ends with a space";
      }
    }
    return null;
  }

  /** Why {@code name} (one file's name, no folders) isn't safe, or null when it is. */
  public static String nameProblem( String name ) {
    if ( name == null || name.isEmpty() ) {
      return "is required";
    }
    if ( name.contains( "/" ) ) {
      return "must be a file name, without folders";
    }
    return problem( name );
  }

  /** {@code path} without a trailing slash; "" for none. */
  public static String clean( String path ) {
    if ( path == null ) {
      return "";
    }
    return path.endsWith( "/" ) ? path.substring( 0, path.length() - 1 ) : path;
  }

  /**
   * The path in the bucket that a folder under the connection's root names: the root's prefix, then the folder.
   *
   * @throws IllegalArgumentException when the folder isn't safe
   */
  public static String underRoot( CloudConnection c, String folder ) {
    String p = problem( folder );
    if ( p != null ) {
      throw new IllegalArgumentException( "The folder " + p );
    }
    String prefix = clean( c.getPrefix() );
    String f = clean( folder );
    return prefix.isEmpty() ? f : f.isEmpty() ? prefix : prefix + "/" + f;
  }
}
