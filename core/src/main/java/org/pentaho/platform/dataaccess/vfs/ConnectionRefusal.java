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

/**
 * The one answer for a connection someone may not use, whether it doesn't exist or isn't shared with them (CWBA-422):
 * the same words, code and status for both, so nobody learns which connection names or ids exist. Administrators
 * find the real reason in the log (the audit line, or the log line of the caller that refused).
 */
public final class ConnectionRefusal {

  private static final String ADMIN = "; an administrator can create or share one (Administration › VFS connections)";

  private ConnectionRefusal() {
  }

  /** A name for a log line: control characters and quotes replaced, so a name can't forge another line. */
  public static String forLog( String name ) {
    return VfsConnectionServiceImpl.clean( name );
  }

  /** For a connection named by the caller (or by a dataset). */
  public static String named( String name ) {
    return "There is no connection named \"" + VfsConnectionServiceImpl.clean( name ) + "\" that you may use" + ADMIN;
  }

  /** For a connection given by its id. */
  public static String byId() {
    return "There is no VFS connection with this id that you may use" + ADMIN;
  }

  /** For scheduled output, checked for the schedule's owner. */
  public static String forOutput( String user ) {
    return "There is no VFS connection with this id that " + VfsConnectionServiceImpl.clean( user ) + " may use" + ADMIN;
  }
}
