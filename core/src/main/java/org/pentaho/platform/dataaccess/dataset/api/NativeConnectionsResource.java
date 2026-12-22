/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Hitachi Vantara, LLC : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2029-07-20
 ******************************************************************************/
package org.pentaho.platform.dataaccess.dataset.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService;
import org.pentaho.platform.dataaccess.dataset.DatasetFormatException;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;

/**
 * Native connector connections (CWBA-717): {@code /data-access/api/v2/connector-connections}. Making, changing,
 * testing and deleting them needs Manage Data Sources and Create Content. Secrets are write-only: sent in
 * {@code secrets}, never answered (each shows only whether one is saved). Dataset authors list the ones shared with
 * them at {@code /shared}.
 */
@Path( "/data-access/api/v2/connector-connections" )
@Produces( MediaType.APPLICATION_JSON )
public class NativeConnectionsResource {

  private final Supplier<DatasetService> service;

  public NativeConnectionsResource( Supplier<DatasetService> service ) {
    this.service = service;
  }

  private NativeConnectionService connections() {
    return service.get().nativeConnections();
  }

  /** {@code [{id, name, connector, installed, settings, secrets: {property: saved?}, shares, created…}]}. */
  @GET
  public Response list() {
    return DatasetsResource.respond( () -> ok( connections().list() ) );
  }

  /** The connections shared with the caller: {@code [{id, name, connector, access}]}. */
  @GET
  @Path( "shared" )
  public Response shared( @QueryParam( "access" ) String access ) {
    return DatasetsResource.respond( () -> {
      NativeConnectionService.Access needs = null;
      if ( access != null && !access.isBlank() ) {
        try {
          needs = NativeConnectionService.Access.valueOf( access.trim().toUpperCase( java.util.Locale.ROOT ) );
        } catch ( IllegalArgumentException e ) {
          throw new DatasetApiException( Code.INVALID_REQUEST, "access must be READ or WRITE" );
        }
      }
      return ok( connections().usable( service.get().currentUser(), needs ) );
    } );
  }

  /** CWBA-627: the tables a connection shared with the caller offers: {@code [{namespace: [...], name}]}. */
  @GET
  @Path( "shared/{name}/tables" )
  public Response tables( @PathParam( "name" ) String name ) {
    return DatasetsResource.respond( () -> ok( service.get().connectorTables( name ) ) );
  }

  /** A table's columns ({@code {namespace, name}}): {@code [{name, type, nullable}]}. */
  @POST
  @Path( "shared/{name}/columns" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response columns( @PathParam( "name" ) String name, String body ) {
    return DatasetsResource.respond( () -> ok( service.get().connectorColumns( name, table( body ) ) ) );
  }

  /** A table's first rows ({@code {namespace, name, columns}}), before a dataset is saved: {@code {columns, rows, truncated}}. */
  @POST
  @Path( "shared/{name}/preview" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response preview( @PathParam( "name" ) String name, @QueryParam( "limit" ) @DefaultValue( "100" ) int limit, String body ) {
    return DatasetsResource.respond( () -> ok( service.get().connectorPreview( name, table( body ), limit ) ) );
  }

  private static org.pentaho.platform.dataaccess.dataset.DatasetDefinition.NativeTable table( String body ) {
    if ( body == null || body.isBlank() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Send the table as JSON: {namespace, name}" );
    }
    try {
      return DatasetsResource.MAPPER.readValue( body, org.pentaho.platform.dataaccess.dataset.DatasetDefinition.NativeTable.class );
    } catch ( JsonProcessingException e ) {
      DatasetFormatException f = DatasetJson.explain( e );
      throw new DatasetApiException( Code.INVALID_REQUEST, f.getPath(), f.getMessage(), null, e );
    }
  }

  @GET
  @Path( "{id}" )
  public Response get( @PathParam( "id" ) String id ) {
    return DatasetsResource.respond( () -> ok( connections().get( id ) ) );
  }

  /** {@code {name, connector, settings, secrets, shares: [{kind: role|user, name, access: [READ, WRITE]}]}}; 201. */
  @POST
  @Consumes( MediaType.APPLICATION_JSON )
  public Response create( String body ) {
    return DatasetsResource.respond( () -> Response.status( 201 ).entity( DatasetsResource.MAPPER.writeValueAsString(
      connections().create( read( body ) ) ) ).type( MediaType.APPLICATION_JSON ).build() );
  }

  @PUT
  @Path( "{id}" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response update( @PathParam( "id" ) String id, String body ) {
    return DatasetsResource.respond( () -> ok( connections().update( id, read( body ) ) ) );
  }

  /** While datasets read from it, answers 409 with them unless {@code confirm=true}. */
  @DELETE
  @Path( "{id}" )
  public Response delete( @PathParam( "id" ) String id, @QueryParam( "confirm" ) @DefaultValue( "false" ) boolean confirm ) {
    return DatasetsResource.respond( () -> {
      connections().delete( id, confirm );
      return Response.noContent().build();
    } );
  }

  /** Tests without saving: {@code {ok: true}} or {@code {ok: false, error}}; the error never holds a secret. */
  @POST
  @Path( "test" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response test( @QueryParam( "id" ) String id, String body ) {
    return DatasetsResource.respond( () -> {
      NativeConnectionService.Request r = body == null || body.isBlank() ? null : read( body );
      String error = connections().test( id == null || id.isBlank() ? null : id, r );
      Map<String, Object> out = new LinkedHashMap<>();
      out.put( "ok", error == null );
      if ( error != null ) {
        out.put( "error", error );
      }
      return ok( out );
    } );
  }

  private static Response ok( Object entity ) throws JsonProcessingException {
    return Response.ok( DatasetsResource.MAPPER.writeValueAsString( entity ) ).build();
  }

  private static NativeConnectionService.Request read( String body ) {
    if ( body == null || body.isBlank() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Send the connection as JSON" );
    }
    try {
      return DatasetsResource.MAPPER.readValue( body, NativeConnectionService.Request.class );
    } catch ( JsonProcessingException e ) {
      DatasetFormatException f = DatasetJson.explain( e );
      throw new DatasetApiException( Code.INVALID_REQUEST, f.getPath(), f.getMessage(), null, e );
    }
  }
}
