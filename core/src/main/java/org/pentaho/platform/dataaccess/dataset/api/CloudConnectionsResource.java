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
import org.pentaho.platform.dataaccess.dataset.DatasetFormatException;
import org.pentaho.platform.dataaccess.dataset.service.CloudConnectionsService;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Administrators' cloud storage connections (CWBA-367): {@code /data-access/api/v2/settings/cloud-connections}. Secrets
 * are write-only: sent in {@code secrets}, never returned (each shows only whether one is saved); one left out or null
 * keeps the saved value, "" removes it. Everything here is for administrators (Administer Security); dataset authors
 * see the connections shared with them, by name and type, in {@code /connections/files}.
 */
@Path( "/data-access/api/v2/settings/cloud-connections" )
@Produces( MediaType.APPLICATION_JSON )
public class CloudConnectionsResource {

  private final Supplier<DatasetService> service;

  public CloudConnectionsResource( Supplier<DatasetService> service ) {
    this.service = service;
  }

  private CloudConnectionsService cloud() {
    return service.get().cloud();
  }

  /** {@code [{id, name, type, settings, secrets: {field: saved?}, bucket, prefix, roles, users, created…}]}. */
  @GET
  public Response list() {
    return DatasetsResource.respond( () -> ok( cloud().list() ) );
  }

  /**
   * CWBA-376: roles or users for "Shared with", searched on the server: {@code ?kind=roles|users&q=&limit=} answers
   * {@code {names, more}} (at most 100). Administrators only.
   */
  @GET
  @Path( "principals" )
  public Response principals( @QueryParam( "kind" ) String kind, @QueryParam( "q" ) String q, @QueryParam( "limit" ) Integer limit ) {
    return DatasetsResource.respond( () -> ok( cloud().principals( kind, q, limit ) ) );
  }

  /** Every type, each through its own SDK, with its fields and S3's presets: {@code [{key, label, auth, fields, presets?}]}. */
  @GET
  @Path( "types" )
  public Response types() {
    return DatasetsResource.respond( () -> ok( cloud().types() ) );
  }

  @GET
  @Path( "{id}" )
  public Response get( @PathParam( "id" ) String id ) {
    return DatasetsResource.respond( () -> ok( cloud().get( id ) ) );
  }

  /** Creates one: {@code {name, type, settings, secrets, bucket, prefix?, roles, users}}. Answers it as listed (201). */
  @POST
  @Consumes( MediaType.APPLICATION_JSON )
  public Response create( String body ) {
    return DatasetsResource.respond( () -> Response.status( 201 ).entity( DatasetsResource.MAPPER.writeValueAsString( cloud().create(
      read( body ) ) ) ).type( MediaType.APPLICATION_JSON ).build() );
  }

  /** Changes one; fields left out keep their values. A rename is refused (409) while datasets read from it. */
  @PUT
  @Path( "{id}" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response update( @PathParam( "id" ) String id, String body ) {
    return DatasetsResource.respond( () -> ok( cloud().update( id, read( body ) ) ) );
  }

  /** Deletes one. While datasets read from it, answers 409 with them unless {@code confirm=true}. */
  @DELETE
  @Path( "{id}" )
  public Response delete( @PathParam( "id" ) String id, @QueryParam( "confirm" ) @DefaultValue( "false" ) boolean confirm ) {
    return DatasetsResource.respond( () -> {
      cloud().delete( id, confirm );
      return Response.noContent().build();
    } );
  }

  /** The datasets that read from it: {@code [{id, name, owner}]}. */
  @GET
  @Path( "{id}/usage" )
  public Response usage( @PathParam( "id" ) String id ) {
    return DatasetsResource.respond( () -> ok( cloud().usage( cloud().get( id ).name ) ) );
  }

  /**
   * Tests a connection without saving it: the body as for create (with {@code id}, a saved one, whose secrets fill those
   * left out). Answers {@code {ok: true}} or {@code {ok: false, error}}; the error never holds a secret.
   */
  @POST
  @Path( "test" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response test( @QueryParam( "id" ) String id, String body ) {
    return DatasetsResource.respond( () -> {
      CloudConnectionsService.Request r = body == null || body.isBlank() ? null : read( body );
      String error = cloud().test( id == null || id.isBlank() ? null : id, r );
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

  private static CloudConnectionsService.Request read( String body ) {
    if ( body == null || body.isBlank() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Send the connection as JSON" );
    }
    try {
      return DatasetsResource.MAPPER.readValue( body, CloudConnectionsService.Request.class );
    } catch ( JsonProcessingException e ) {
      DatasetFormatException f = DatasetJson.explain( e );
      throw new DatasetApiException( Code.INVALID_REQUEST, f.getPath(), f.getMessage(), null, e );
    }
  }
}
