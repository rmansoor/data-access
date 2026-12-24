/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */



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
