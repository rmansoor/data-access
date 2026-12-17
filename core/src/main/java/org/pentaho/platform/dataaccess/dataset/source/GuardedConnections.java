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

package org.pentaho.platform.dataaccess.dataset.source;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * The connections authors choose for table and SQL datasets: the platform's, less its own databases
 * ({@link InternalDatabases}), refused by name before opening and by the database reached after.
 */
public class GuardedConnections implements ConnectionProvider {
  private final ConnectionProvider raw;
  private final InternalDatabases internal;

  public GuardedConnections( ConnectionProvider raw, InternalDatabases internal ) {
    this.raw = raw;
    this.internal = internal;
  }

  @Override
  public Connection open( String name ) throws SQLException {
    if ( internal.internalName( name ) ) {
      throw InternalDatabases.refused( name );
    }
    Connection c = raw.open( name );
    if ( c == null ) {
      return null;
    }
    boolean refuse;
    try {
      refuse = internal.internal( c );
    } catch ( SQLException | RuntimeException e ) {
      c.close();
      throw e;
    }
    if ( refuse ) {
      c.close();
      throw InternalDatabases.refused( name );
    }
    return c;
  }
}
