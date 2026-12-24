/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */

package org.pentaho.platform.dataaccess.datasource.modeler;

import org.pentaho.metadata.model.Domain;

/** Generates, serializes and loads metadata domains for the modeler (formerly pentaho-modeler-gwt's IModelerService). */
public interface IModelerService {

  Domain generateDomain( String connectionName, String tableName, String dbType, String query, String datasourceName )
    throws Exception;

  String serializeModels( Domain domain, String name ) throws Exception;

  String serializeModels( Domain domain, String name, boolean doOlap ) throws Exception;

  Domain loadDomain( String id ) throws Exception;
}
