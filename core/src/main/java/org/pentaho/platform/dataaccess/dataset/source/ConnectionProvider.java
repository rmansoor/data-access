/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */

package org.pentaho.platform.dataaccess.dataset.source;

import java.sql.Connection;
import java.sql.SQLException;

/** Opens a JDBC connection by the name it has in Pentaho's connection list. */
@FunctionalInterface
public interface ConnectionProvider {

  /**
   * @return an open connection the caller closes
   * @throws java.util.NoSuchElementException when there is no connection by that name
   */
  Connection open( String name ) throws SQLException;
}
