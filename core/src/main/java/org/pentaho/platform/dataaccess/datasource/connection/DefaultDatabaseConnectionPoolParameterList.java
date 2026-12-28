/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;

import org.pentaho.database.model.DatabaseConnectionPoolParameter;
import org.pentaho.database.model.IDatabaseConnectionPoolParameter;

/**
 * @author wseyler
 *
 */
@XmlRootElement
public class DefaultDatabaseConnectionPoolParameterList implements IDatabaseConnectionPoolParameterList {
  private List<IDatabaseConnectionPoolParameter> databaseConnectionPoolParameters;
  
/* (non-Javadoc)
   * @see org.pentaho.platform.dataaccess.datasource.connection.IDatabaseConnectionPoolParameterList#getDatabaseConnectionPoolParameters()
   */
  @Override
  public List<IDatabaseConnectionPoolParameter> getDatabaseConnectionPoolParameters() {
    return databaseConnectionPoolParameters;
  }

  /* (non-Javadoc)
   * @see org.pentaho.platform.dataaccess.datasource.connection.IDatabaseConnectionPoolParameterList#getDatabaseConnectionPoolParameters(java.util.List)
   */
  @Override
  @XmlElement(type=DatabaseConnectionPoolParameter.class)
  public void setDatabaseConnectionPoolParameters(List<IDatabaseConnectionPoolParameter> databaseConnectionPoolParameters) {
    this.databaseConnectionPoolParameters = databaseConnectionPoolParameters;
  }

}
