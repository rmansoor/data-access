/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import org.pentaho.database.model.IDatabaseConnection;


/**
 * @author wseyler
 *
 */
public interface IDatabaseConnectionList {
  List<IDatabaseConnection> getDatabaseConnections();
  void setDatabaseConnections(List<IDatabaseConnection> databaseConnections);
}
