/*!
 * This program is free software; you can redistribute it and/or modify it under the
 * terms of the GNU Lesser General Public License, version 2.1 as published by the Free Software
 * Foundation.
 *
 * You should have received a copy of the GNU Lesser General Public License along with this
 * program; if not, you can obtain a copy at http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html
 * or from the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * Copyright (c) 2002-2018 Hitachi Vantara..  All rights reserved.
 */

package org.pentaho.platform.dataaccess.datasource.api.resources;

import static java.util.stream.Collectors.toList;
import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static jakarta.ws.rs.core.MediaType.APPLICATION_XML;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

import org.apache.commons.lang.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.codehaus.enunciate.jaxrs.ResponseCode;
import org.codehaus.enunciate.jaxrs.StatusCodes;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.di.core.encryption.Encr;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.dataaccess.datasource.api.DatasourceService;
import org.pentaho.platform.dataaccess.datasource.utils.ConnectionSecretsMask;
import org.pentaho.platform.dataaccess.datasource.utils.SavedPasswords;
import org.pentaho.platform.dataaccess.datasource.wizard.service.ConnectionServiceException;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.ConnectionServiceImpl;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.web.http.api.resources.JaxbList;

import java.util.List;

/**
 * This service provides methods for listing, creating, downloading, uploading, and removal of JDBC data sources.
 */
@Path( "/data-access/api/datasource/jdbc/connection" )
public class JDBCDatasourceResource {

  private ConnectionServiceImpl service;
  private static final Log logger = LogFactory.getLog( JDBCDatasourceResource.class );

  public JDBCDatasourceResource() {
    service = new ConnectionServiceImpl();
  }

  /* visible for testing */
  protected JDBCDatasourceResource( ConnectionServiceImpl service ) {
    this.service = service;
  }

  /**
   * Remove the JDBC data source for a given JDBC ID.
   *
   * <p><b>Example Request:</b><br />
   *    DELETE pentaho/plugin/data-access/api/datasource/jdbc/connection/TestDataSourceResource
   * </p>
   *
   * @param name The name of the JDBC datasource to remove
   *
   * @return A 204 response code representing the successful removal of the JDBC datasource.
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *      This response does not contain data.
   *    </pre>
   */
  @DELETE
  @Path( "/{name : .+}" )
  @StatusCodes( {
    @ResponseCode( code = 204, condition = "JDBC datasource removed successfully." ),
    @ResponseCode( code = 403, condition = "User is not allowed to remove JDBC datasources." ),
    @ResponseCode( code = 304,
      condition = "User is not authorized to remove the JDBC datasource or the connection does not exist." ),
    @ResponseCode( code = 500, condition = "An unexpected error occurred while deleting the JDBC datasource." )
  } )
  public Response deleteConnection( @PathParam( "name" ) String name ) {
    try {
      return service.deleteConnection( name ) ? Response.noContent().build() : Response.notModified().build();
    } catch ( Throwable t ) {
      if ( Refusals.refused( t ) ) {
        return Refusals.forbidden();
      }
      return Response.serverError().build();
    }
  }

  /**
   * Get a list of JDBC datasource IDs.
   *
   * <p><b>Example Request:</b><br />
   *    GET pentaho/plugin/data-access/api/datasource/jdbc/connection
   * </p>
   *
   * @return A list of JDBC datasource IDs.
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *      {
   *        "Item": [
   *          {
   *            "@type": "xs:string",
   *            "$": "AgileBI"
   *          },
   *          {
   *            "@type": "xs:string",
   *            "$": "Audit"
   *          },
   *          {
   *            "@type": "xs:string",
   *            "$": "SampleData"
   *          },
   *          {
   *            "@type": "xs:string",
   *            "$": "TestDataSourceResource"
   *          },
   *          {
   *            "@type": "xs:string",
   *            "$": "baseball connection"
   *          },
   *          {
   *            "@type": "xs:string",
   *            "$": "baseball connection"
   *          },
   *          {
   *            "@type": "xs:string",
   *            "$": "live_logging_info"
   *          },
   *          {
   *            "@type": "xs:string",
   *            "$": "pentaho_operations_mart"
   *          }
   *        ]
   *      }
   *    </pre>
   */
  @GET
  @Path( "/" )
  @Produces( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully retrieved the list of JDBC datasource IDs" ),
    @ResponseCode( code = 403, condition = "User is not allowed to see JDBC datasources" ),
    @ResponseCode( code = 500, condition = "Internal error retrieving JDBC datasource IDs" )
  } )
  public JaxbList<String> getConnectionIDs() {
    List<String> connectionNames;

    try {
      connectionNames = service.getConnections().stream()
        .map( connection -> connection.getName() )
        .collect( toList() );
    } catch ( ConnectionServiceException e ) {
      if ( Refusals.refused( e ) ) {
        throw new WebApplicationException( Refusals.forbidden() );
      }
      logger.error( "Error " + e.getMessage() );
      throw new WebApplicationException( Response.Status.INTERNAL_SERVER_ERROR );
    }
    return new JaxbList<>( connectionNames );
  }

  /**
   * Export a JDBC datasource connection.
   *
   * <p><b>Example Request:</b><br />
   *    GET pentaho/plugin/data-access/api/datasource/jdbc/connection/TestDataSourceResource
   * </p>
   *
   * @param name The name of the JDBC datasource to retrieve
   *
   * @return A Response object containing the JDBC connection in XML or JSON form.
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *      {
   *        "SQLServerInstance": null,
   *        "accessType": "NATIVE",
   *        "accessTypeValue": "NATIVE",
   *        "attributes": {
   *          "PORT_NUMBER": "9001"
   *        },
   *        "changed": false,
   *        "connectSql": "",
   *        "connectionPoolingProperties": {},
   *        "dataTablespace": "",
   *        "databaseName": "SampleData",
   *        "databasePort": "9001",
   *        "databaseType": {
   *          "defaultDatabasePort": 9001,
   *          "extraOptionsHelpUrl": "http://hsqldb.sourceforge.net/doc/guide/ch04.html#N109DA",
   *          "name": "Hypersonic",
   *          "shortName": "HYPERSONIC"
   *        },
   *        "extraOptions": {},
   *        "forcingIdentifiersToLowerCase": false,
   *        "forcingIdentifiersToUpperCase": false,
   *        "hostname": "localhost",
   *        "id": "00ac4db3-7567-4019-8917-1b6f512ee162",
   *        "indexTablespace": "",
   *        "informixServername": "",
   *        "initialPoolSize": 0,
   *        "maximumPoolSize": 0,
   *        "name": "TestDataSourceResource",
   *        "partitioned": false,
   *        "password": "password",
   *        "quoteAllFields": false,
   *        "streamingResults": false,
   *        "username": "pentaho_user",
   *        "usingConnectionPool": true,
   *        "usingDoubleDecimalAsSchemaTableSeparator": false
   *        }
   *    </pre>
   */
  @GET
  @Path( "/{name : .+}" )
  @Produces( { APPLICATION_JSON, APPLICATION_XML } )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "Successfully retrieved the JDBC datasource" ),
    @ResponseCode( code = 403, condition = "User is not allowed to see JDBC datasources" ),
    @ResponseCode( code = 500, condition = "An error occurred retrieving the JDBC datasource" )
  } )
  public Response getConnection( @PathParam( "name" ) String name ) {
    try {
      IDatabaseConnection connection = service.getConnectionByName( name );
      boolean nullifyPassword = Boolean.parseBoolean(
          PentahoSystem.get( IPluginResourceLoader.class, null )
        .getPluginSetting( JDBCDatasourceResource.class, "settings/nullify-password", "true" )
        );

      boolean encryptPassword = Boolean.parseBoolean(
        PentahoSystem.get( IPluginResourceLoader.class, null )
          .getPluginSetting( JDBCDatasourceResource.class, "settings/encrypt-password", "true" )
      );

      if ( nullifyPassword ) {
        connection.setPassword( null ); // don't return the password back to the user
      } else if ( encryptPassword ) {
        connection.setPassword( Encr.PASSWORD_ENCRYPTED_PREFIX + Encr.encryptPassword( connection.getPassword() ) );
      }

      // CWBA-620: a connector connection's secrets are never returned, whatever the settings above say
      return Response.ok( ConnectionSecretsMask.mask( connection ) ).build();
    } catch ( ConnectionServiceException e ) {
      if ( Refusals.refused( e ) ) {
        return Refusals.forbidden();
      }
      logger.error( "Error " + e.getMessage() );
      return Response.serverError().build();
    }
  }

  /**
   * Add or update a JDBC datasource connection
   *
   * <p><b>Example Request:</b><br />
   *    PUT pentaho/plugin/data-access/api/datasource/jdbc/connection/TestDatasource
   * </p>
   * <br /><b>POST data:</b>
   *  <pre function="syntax.xml">
   *    {
   *      "changed": true,
   *      "usingConnectionPool": true,
   *      "connectSql": "",
   *      "databaseName": "SampleData",
   *      "databasePort": "9001",
   *      "hostname": "localhost",
   *      "name": "TestDataSourceResource",
   *      "password": "password",
   *      "username": "pentaho_user",
   *      "attributes": {},
   *      "connectionPoolingProperties": {},
   *      "extraOptions": {},
   *      "accessType": "NATIVE",
   *      "databaseType": {
   *        "defaultDatabasePort": 9001,
   *        "extraOptionsHelpUrl": "http://hsqldb.sourceforge.net/doc/guide/ch04.html#N109DA",
   *        "name": "Hypersonic",
   *        "shortName": "HYPERSONIC",
   *        "supportedAccessTypes": [
   *          "NATIVE",
   *          "ODBC",
   *          "JNDI"
   *        ]
   *      }
   *    }
   *  </pre>
   * </p>
   *
   * @param connection A DatabaseConnection in JSON representation
   *
   * @return A jax-rs Response object with the appropriate status code, header, and body.
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *      This response does not contain data.
   *    </pre>
   */
  @PUT
  @Path( "/{connectionId : .+}" )
  @Consumes( { APPLICATION_JSON } )
  @StatusCodes( {
    @ResponseCode( code = 204, condition = "JDBC datasource added successfully." ),
    @ResponseCode( code = 403, condition = "User is not allowed to add or change JDBC datasources." ),
    @ResponseCode( code = 304, condition = "Datasource was not modified" ),
    @ResponseCode( code = 500, condition = "An unexpected error occurred while adding the JDBC datasource." )
  } )
  public Response addOrUpdate( @PathParam( "connectionId" ) String connectionName, DatabaseConnection connection ) {
    try {
      DatasourceService.validateAccess();
      // Prefer the path name over the one in the DTO object
      connection.setId( connectionName );

      IDatabaseConnection old;
      try {
        old = service.getConnectionByName( connectionName );
      } catch ( ConnectionServiceException | NullPointerException e ) {
        if ( Refusals.refused( e ) ) {
          return Refusals.forbidden();
        }
        // unfortunately getConnectionByName throws an exception not returning null when the connection is not present.
        old = null;
      }

      if ( old != null ) {
        if ( StringUtils.isBlank( connection.getPassword() ) ) {
          try {
            // the saved password is used only while the connection goes to the same place as the same user
            connection.setPassword( SavedPasswords.keep( connection, old ) );
          } catch ( SavedPasswords.Refused refused ) {
            return Response.status( 422 ).entity( refused.getMessage() ).type( "text/plain" ).build();
          }
        }
        connection.setId( old.getId() );
        try {
          return service.updateConnection( connection ) ? Response.noContent().build() : Response.notModified().build();
        } catch ( ConnectionServiceException e ) {
          // the service's own answer, such as a saved password it won't send elsewhere (422), keeps its status; only a
          // connection gone since it was read is added again
          if ( e.getStatusCode() >= 400 && e.getStatusCode() < 500 && e.getStatusCode() != 404 ) {
            return Response.status( e.getStatusCode() ).entity( e.getMessage() ).type( "text/plain" ).build();
          }
          if ( e.getStatusCode() != 404 ) {
            throw e;
          }
        }
      }

      // a new address with a connection whose own name is taken would add a second one of that name, which the
      // repository refuses with an error page: say so instead
      String name = connection.getName();
      if ( StringUtils.isNotBlank( name ) && !name.equals( connectionName ) && exists( name ) ) {
        return Response.status( Response.Status.CONFLICT )
          .entity( "A connection named \"" + name + "\" already exists; change it at its own address" )
          .type( "text/plain" ).build();
      }

      return service.addConnection( connection ) ? Response.noContent().build() : Response.notModified().build();
    } catch ( Throwable t ) {
      // a caller who may not add or change connections gets a 403 with a plain sentence, not an error page
      if ( Refusals.refused( t ) ) {
        return Refusals.forbidden();
      }
      logger.error( "Error " + t.getMessage() );
      return Response.serverError().build();
    }
  }

  /** Whether a connection of that name exists; the service throws rather than answering null when it doesn't. */
  private boolean exists( String name ) {
    try {
      return service.getConnectionByName( name ) != null;
    } catch ( ConnectionServiceException | NullPointerException e ) {
      return false;
    }
  }
}
