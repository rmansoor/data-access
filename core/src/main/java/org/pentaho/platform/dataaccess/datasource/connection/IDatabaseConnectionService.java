/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import org.pentaho.database.model.DatabaseConnectionPoolParameter;
import org.pentaho.database.model.IDatabaseConnection;

public interface IDatabaseConnectionService {

  IDatabaseConnection createDatabaseConnection(String driver, String url);
  
  List<String> checkParameters(final IDatabaseConnection connection);

  String testConnection(final IDatabaseConnection connection);

  DatabaseConnectionPoolParameter[] getPoolingParameters();
  
}
