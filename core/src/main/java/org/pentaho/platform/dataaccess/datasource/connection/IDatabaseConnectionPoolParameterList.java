/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */



package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import org.pentaho.database.model.IDatabaseConnectionPoolParameter;

/**
 * @author wseyler
 *
 */
public interface IDatabaseConnectionPoolParameterList {
  List<IDatabaseConnectionPoolParameter> getDatabaseConnectionPoolParameters();
  void setDatabaseConnectionPoolParameters(List<IDatabaseConnectionPoolParameter> databaseConnectionPoolParameters);
}
