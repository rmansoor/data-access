/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;

import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.IDatabaseConnection;

/**
 * @author wseyler
 *
 */
@XmlRootElement
public class DefaultDatabaseConnectionList implements IDatabaseConnectionList {
  private List<IDatabaseConnection> databaseConnections;
  
/* (non-Javadoc)
   * @see org.pentaho.platform.dataaccess.datasource.connection.IDatabaseConnectionPoolParameterList#getDatabaseConnectionPoolParameters()
   */
  @Override
  public List<IDatabaseConnection> getDatabaseConnections() {
    return databaseConnections;
  }

  /* (non-Javadoc)
   * @see org.pentaho.platform.dataaccess.datasource.connection.IDatabaseConnectionPoolParameterList#getDatabaseConnectionPoolParameters(java.util.List)
   */
  @Override
  @XmlElement(type=DatabaseConnection.class)
  public void setDatabaseConnections(List<IDatabaseConnection> databaseConnections) {
    this.databaseConnections = databaseConnections;
  }

}
