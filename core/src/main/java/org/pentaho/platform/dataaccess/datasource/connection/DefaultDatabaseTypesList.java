/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;

import org.pentaho.database.model.DatabaseType;
import org.pentaho.database.model.IDatabaseType;

/**
 * @author wseyler
 *
 */
@XmlRootElement
public class DefaultDatabaseTypesList implements IDatabaseTypesList {
  
  private List<IDatabaseType> types;

  public DefaultDatabaseTypesList() {
    super();
  }

  /* (non-Javadoc)
   * @see org.pentaho.platform.dataaccess.datasource.connection.IDatabaseTypesList#getTypes()
   */
  @Override
  @XmlElement(type=DatabaseType.class)
  public List<IDatabaseType> getDbTypes() {
    return types;
  }

  /* (non-Javadoc)
   * @see org.pentaho.platform.dataaccess.datasource.connection.IDatabaseTypesList#setTypes(java.util.List)
   */
  @Override
  public void setDbTypes(List<IDatabaseType> types) {
    this.types = types;
  }

}
