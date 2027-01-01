/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.api;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.platform.dataaccess.dataset.service.ConnectionTests;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;
import org.pentaho.platform.dataaccess.datasource.wizard.service.impl.DatabaseConnectionReaderWriter;

import java.util.function.Supplier;

/** What dataset authors need to know about connections: a database's tables; the file connections and their folders. */
@Path( "/data-access/api/v2/connections" )
@Produces( MediaType.APPLICATION_JSON )
public class ConnectionsResource {

  private final Supplier<DatasetService> service;

  private final ConnectionTests tests;

  public ConnectionsResource( Supplier<DatasetService> service ) {
    this( service, new ConnectionTests() );
  }

  ConnectionsResource( Supplier<DatasetService> service, ConnectionTests tests ) {
    this.service = service;
    this.tests = tests;
  }

  /**
   * Tries a database connection without saving it (CWBA-438). The body is the connection as the JDBC data source API
   * takes it. Answers {@code {"connected": true}}, or {@code {"connected": false, "reason": "sign-in"}} with one of
   * {@link ConnectionTests.Reason}. 422 at {@code password} when a saved connection's address or options were changed
   * and no password was sent.
   */
  @POST
  @Path( "test" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response test( String body ) {
    return DatasetsResource.respond( () -> {
      DatabaseConnection connection;
      try {
        connection = new DatabaseConnectionReaderWriter().readFrom( DatabaseConnection.class, null, null, null, null,
          new java.io.ByteArrayInputStream( ( body == null ? "" : body ).getBytes( java.nio.charset.StandardCharsets.UTF_8 ) ) );
      } catch ( java.io.IOException e ) {
        // the parser's message can repeat the body, and so the password
        throw new DatasetApiException( DatasetApiException.Code.INVALID_REQUEST, "The connection isn't readable JSON" );
      }
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( tests.test( connection ) ) ).build();
    } );
  }

  /**
   * CWBA-1441: tries the saved connection {@code name} as it is stored, with its stored password or secrets; saves
   * nothing. Answers as {@link #test}; 404 when there is no such connection.
   */
  @POST
  @Path( "{name}/test" )
  public Response testSaved( @PathParam( "name" ) String name ) {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( tests.testSaved( name ) ) ).build() );
  }

  /** {@code {"tables": [{schema, name, type, qualifiedName}], "truncated": bool}}, by schema and name. */
  @GET
  @Path( "{name}/tables" )
  public Response tables( @PathParam( "name" ) String name ) {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().connectionTables( name ) ) ).build() );
  }

  /**
   * The file connections the caller may use (CWBA-77, CWBA-367): cloud connections shared with them, then PDI's VFS
   * connections an administrator allowed: {@code {"connections": [{name, type}]}}. No settings, never secrets.
   */
  @GET
  @Path( "files" )
  public Response fileConnections() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      java.util.Map.of( "connections", service.get().fileConnections() ) ) ).build() );
  }

  /**
   * The API connections a REST dataset may read from, by name only (CWBA-785): {@code {"connections": [{name}]}}.
   * For those who manage datasets, as the full list in the settings; never a base URL or a header.
   */
  @GET
  @Path( "apis" )
  public Response apiConnectionNames() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( java.util.Map.of( "connections",
      service.get().apiConnectionNames().stream().map( n -> java.util.Map.of( "name", n ) ).collect( java.util.stream.Collectors.toList() ) ) ) ).build() );
  }

  /**
   * The files in a folder of a VFS connection matching a pattern, newest first: {@code {"files": [{name, modified,
   * size}]}}. The first is the one a remote file dataset reads.
   */
  @GET
  @Path( "files/{name}" )
  public Response files( @PathParam( "name" ) String name, @QueryParam( "folder" ) String folder, @QueryParam( "pattern" ) String pattern ) {
    return DatasetsResource.respond( () -> {
      java.util.List<java.util.Map<String, Object>> files = new java.util.ArrayList<>();
      for ( org.pentaho.platform.dataaccess.dataset.source.RemoteFiles.Found f : service.get().remoteFiles( name, folder == null ? "" : folder,
        pattern ) ) {
        files.add( java.util.Map.of( "name", f.name, "modified", f.modified.toString(), "size", f.size ) );
      }
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( java.util.Map.of( "files", files ) ) ).build();
    } );
  }

  /** The subfolders of a folder of a file connection, to browse under its root (CWBA-367): {@code {"folders": [names]}}. */
  @GET
  @Path( "files/{name}/folders" )
  public Response folders( @PathParam( "name" ) String name, @QueryParam( "folder" ) String folder ) {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      java.util.Map.of( "folders", service.get().remoteFolders( name, folder == null ? "" : folder ) ) ) ).build() );
  }

  /** The connection types this server can create: {@code {"types": [{name: key, type: label}]}}. */
  @GET
  @Path( "file-types" )
  public Response fileConnectionTypes() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      java.util.Map.of( "types", service.get().fileConnectionTypes() ) ) ).build() );
  }

  /**
   * Administrators: creates or replaces a VFS connection, {@code {"type": "s3", "properties": {endpoint, accessKey,
   * secretKey, pathStyleAccess, …}}}, tested first unless {@code test=false}. Answers 204; settings are never returned.
   */
  @PUT
  @Path( "files/{name}" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response saveFileConnection( @PathParam( "name" ) String name, @QueryParam( "test" ) @jakarta.ws.rs.DefaultValue( "true" ) boolean test,
                                      String body ) {
    return DatasetsResource.respond( () -> {
      com.fasterxml.jackson.databind.JsonNode req = DatasetsResource.MAPPER.readTree( body == null || body.isBlank() ? "{}" : body );
      java.util.Map<String, String> props = new java.util.LinkedHashMap<>();
      req.path( "properties" ).fields().forEachRemaining( e -> props.put( e.getKey(), e.getValue().isNull() ? null : e.getValue().asText() ) );
      service.get().saveFileConnection( req.path( "type" ).asText( null ), name, props, test );
      return Response.noContent().build();
    } );
  }

  /** Administrators: deletes a VFS connection. */
  @DELETE
  @Path( "files/{name}" )
  public Response deleteFileConnection( @PathParam( "name" ) String name ) {
    return DatasetsResource.respond( () -> {
      service.get().deleteFileConnection( name );
      return Response.noContent().build();
    } );
  }

  /**
   * A PDI transformation in the repository (CWBA-78): {@code {"steps": [names], "parameters": {name: default}}}, to choose
   * the step a dataset reads and the parameters to pass.
   */
  @GET
  @Path( "transformation" )
  public Response transformation( @QueryParam( "path" ) String path ) {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().describeTransformation( path ) ) )
      .build() );
  }
}
