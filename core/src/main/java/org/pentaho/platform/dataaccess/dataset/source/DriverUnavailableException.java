/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import java.sql.SQLException;

/**
 * The connection exists, but its JDBC driver isn't installed on the server or doesn't start (CWBA-1054). The message is
 * the server's own (such as "The connection [ Sales ] needs the JDBC driver ..., which isn't installed on this server"),
 * shown as it is.
 */
public class DriverUnavailableException extends SQLException {

  private static final long serialVersionUID = 1L;

  public DriverUnavailableException( String message, Throwable cause ) {
    super( message, cause );
  }
}
