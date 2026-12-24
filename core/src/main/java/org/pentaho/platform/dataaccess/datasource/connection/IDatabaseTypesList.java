/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */



package org.pentaho.platform.dataaccess.datasource.connection;

import java.util.List;

import org.pentaho.database.model.IDatabaseType;

/**
 * @author wseyler
 *
 */
public interface IDatabaseTypesList {
  public List<IDatabaseType> getDbTypes();
  public void setDbTypes(List<IDatabaseType> types);
}
