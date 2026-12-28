/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import jakarta.xml.bind.annotation.XmlAnyElement;
import jakarta.xml.bind.annotation.XmlRootElement;

import org.pentaho.database.IDatabaseDialect;

/**
 * @author wseyler
 *
 */
@XmlRootElement
public class DefaultDatabaseDialectList implements IDatabaseDialectList {
 
  private List<IDatabaseDialect> dialects;
  
  public DefaultDatabaseDialectList() {
    super();
  }
  
  /* (non-Javadoc)
   * @see org.pentaho.platform.dataaccess.datasource.connection.IDatabaseDialectList#getDialects()
   */
  @Override
  @XmlAnyElement
  public List<IDatabaseDialect> getDialects() {
    return dialects;
  }

  /* (non-Javadoc)
   * @see org.pentaho.platform.dataaccess.datasource.connection.IDatabaseDialectList#setDialects(java.util.List)
   */
  @Override
  public void setDialects(List<IDatabaseDialect> dialects) {
    this.dialects = dialects;
  }

}
