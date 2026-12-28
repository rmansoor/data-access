/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import org.pentaho.database.IDatabaseDialect;

/**
 * @author wseyler
 *
 */
public interface IDatabaseDialectList {
  public List<IDatabaseDialect> getDialects();
  public void setDialects(List<IDatabaseDialect> dialects);
}
