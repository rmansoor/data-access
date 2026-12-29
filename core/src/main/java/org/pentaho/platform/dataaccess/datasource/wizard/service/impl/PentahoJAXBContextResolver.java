/*
* Copyright 2002 - 2017 Hitachi Vantara.  All rights reserved.
* 
* This software was developed by Hitachi Vantara and is provided under the terms
* of the Mozilla Public License, Version 1.1, or any later version. You may not use
* this file except in compliance with the license. If you need a copy of the license,
* please go to http://www.mozilla.org/MPL/MPL-1.1.txt. TThe Initial Developer is Pentaho Corporation.
*
* Software distributed under the Mozilla Public License is distributed on an "AS IS"
* basis, WITHOUT WARRANTY OF ANY KIND, either express or  implied. Please refer to
* the license for the specific language governing your rights and limitations.
*/

package org.pentaho.platform.dataaccess.datasource.wizard.service.impl;

import jakarta.ws.rs.ext.ContextResolver;
import jakarta.ws.rs.ext.Provider;

import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.DatabaseConnectionPoolParameter;
import org.pentaho.database.model.DatabaseType;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.database.model.IDatabaseConnectionPoolParameter;
import org.pentaho.database.model.IDatabaseType;
import org.pentaho.platform.dataaccess.datasource.connection.DefaultDatabaseConnectionList;
import org.pentaho.platform.dataaccess.datasource.connection.DefaultDatabaseConnectionPoolParameterList;
import org.pentaho.platform.dataaccess.datasource.connection.DefaultDatabaseDialectList;
import org.pentaho.platform.dataaccess.datasource.connection.DefaultDatabaseTypesList;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * helix-10.1: on Jersey 3 this provider resolves a Jackson {@link ObjectMapper} (it resolved a Jersey 1
 * JSONJAXBContext before). The mapper reproduces the former "natural" JSON notation: numbers and booleans stay
 * JSON numbers and booleans, lists are always arrays, the root element is not wrapped, and null values are omitted.
 * Property names follow the java.beans naming that the former JAXB context and the GWT autobeans use.
 *
 * @author wseyler
 */
@Provider
public class PentahoJAXBContextResolver implements ContextResolver<ObjectMapper> {
  private final ObjectMapper mapper;
  private final Class<?>[] types = { DatabaseConnection.class,
    DefaultDatabaseConnectionList.class,
    DefaultDatabaseDialectList.class,
    DatabaseType.class,
    DefaultDatabaseTypesList.class,
    DefaultDatabaseConnectionPoolParameterList.class };

  public PentahoJAXBContextResolver() {
    // The model types declare their concrete element types with javax @XmlElement(type=...) annotations, which
    // Jackson's Jakarta module does not read, so the interface-to-class mappings are declared here.
    SimpleModule module = new SimpleModule( "pentaho-data-access-types" );
    module.addAbstractTypeMapping( IDatabaseConnection.class, DatabaseConnection.class );
    module.addAbstractTypeMapping( IDatabaseType.class, DatabaseType.class );
    module.addAbstractTypeMapping( IDatabaseConnectionPoolParameter.class, DatabaseConnectionPoolParameter.class );
    this.mapper = JsonMapper.builder()
      .enable( MapperFeature.USE_STD_BEAN_NAMING )
      .disable( DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES )
      .serializationInclusion( JsonInclude.Include.NON_NULL )
      .addModule( module )
      .build();
  }

  /* (non-Javadoc)
   * @see jakarta.ws.rs.ext.ContextResolver#getContext(java.lang.Class)
   */
  @Override
  public ObjectMapper getContext( Class<?> objectType ) {
    for ( Class<?> c : types ) {
      if ( c.equals( objectType ) ) {
        return mapper;
      }
    }
    return null;
  }
}
