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
package org.pentaho.platform.dataaccess.vfs;

import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.vfs.VfsConnectionException;

import java.util.function.Consumer;

/**
 * The audit lines of the uses of a VFS connection that data-access itself refuses (a dataset's folder outside the root,
 * a connection the caller or the dataset's owner may not read), before anything reaches {@code IVfsConnectionService}.
 * The service (the helix-cloud-storage plugin, CWBA-573) writes the lines of what it does; both go to the same logger,
 * in the same shape. Never a secret, a setting or content: only who, which connection (id and name), what and why.
 */
public final class VfsAudit {
  /** The logger the service writes its lines to as well. */
  public static final String AUDIT_LOGGER = "org.pentaho.platform.vfs.audit";
  public static final Consumer<String> AUDIT_LINES = line -> LogFactory.getLog( AUDIT_LOGGER ).info( line );

  private VfsAudit() {
  }

  /**
   * The line of a refused use. The connection is looked up by id in {@code store} (whoever may use it) for its name; a
   * connection that isn't there shows the id, or the name the caller gave.
   */
  public static void refused( VfsConnectionStore store, Consumer<String> audit, String user, String id, String name, String op, String path,
                              VfsConnectionException.Kind kind ) {
    VfsConnectionRecord c = blank( id ) ? null : store.byId( id ).orElse( null );
    String shownId = c != null ? quote( c.getId() ) : blank( id ) ? "-" : quote( id );
    String shownName = c != null ? quote( c.getName() ) : blank( name ) ? "-" : quote( name );
    audit.accept( "vfs " + op + " by=" + quote( user ) + " id=" + shownId + " name=" + shownName + " path=" + quote( path == null ? "" : path )
      + " result=refused " + kind );
  }

  private static boolean blank( String s ) {
    return s == null || s.isBlank();
  }

  /** A value for a log line: quoted, with control characters and quotes replaced, so a name can't forge another line. */
  public static String quote( String s ) {
    return "\"" + clean( s ) + "\"";
  }

  /** At most 300 characters, control characters and quotes replaced. */
  public static String clean( String s ) {
    if ( s == null ) {
      return "";
    }
    String t = s.length() > 300 ? s.substring( 0, 300 ) + "…" : s;
    StringBuilder b = new StringBuilder();
    for ( char ch : t.toCharArray() ) {
      b.append( Character.isISOControl( ch ) || ch == '"' ? '?' : ch );
    }
    return b.toString();
  }
}
