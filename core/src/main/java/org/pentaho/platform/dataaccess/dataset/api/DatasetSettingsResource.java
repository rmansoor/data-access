/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.pentaho.platform.dataaccess.dataset.DatasetFormatException;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;

import java.util.function.Supplier;

/** Server-wide dataset settings: for now, where uploaded files are loaded. */
@Path( "/data-access/api/v2/settings" )
@Produces( MediaType.APPLICATION_JSON )
public class DatasetSettingsResource {

  private final Supplier<DatasetService> service;

  public DatasetSettingsResource( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /** {@code {"connection", "schema", "saved": {connection, schema}, "defaults": {connection, schema}}}. */
  @GET
  @Path( "staging" )
  public Response getStaging() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().getStaging() ) ).build() );
  }

  /** Administrators only. {@code {"connection", "schema"}}; empty values go back to settings.xml. */
  @PUT
  @Path( "staging" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response setStaging( String body ) {
    return DatasetsResource.respond( () -> {
      StagingSettings settings;
      if ( body == null || body.trim().isEmpty() ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "Send the staging settings as JSON in the request body" );
      }
      try {
        settings = DatasetsResource.MAPPER.readValue( body, StagingSettings.class );
      } catch ( JsonProcessingException e ) {
        DatasetFormatException f = DatasetJson.explain( e );
        throw new DatasetApiException( Code.INVALID_REQUEST, f.getPath(), f.getMessage(), null, e );
      }
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().setStaging( settings ) ) ).build();
    } );
  }

  /**
   * Administrators only (CWBA-413). What moving the data of datasets loaded from files to the connection {@code to}
   * would do, with {@code dryRun=true} (the default); with {@code dryRun=false}, starts the move in the background
   * (202) and from then on loads uploaded files there. Moves between different database products are refused for now.
   */
  @POST
  @Path( "staging/move" )
  public Response moveStaging( @jakarta.ws.rs.QueryParam( "to" ) String to, @jakarta.ws.rs.QueryParam( "schema" ) String schema,
                               @jakarta.ws.rs.QueryParam( "dryRun" ) @jakarta.ws.rs.DefaultValue( "true" ) boolean dryRun ) {
    return DatasetsResource.respond( () -> dryRun
      ? Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().planStagingMove( to, schema ) ) ).build()
      : Response.status( Response.Status.ACCEPTED )
        .entity( DatasetsResource.MAPPER.writeValueAsString( service.get().startStagingMove( to, schema ) ) ).build() );
  }

  /**
   * Administrators only (CWBA-413): moves back each moved dataset still reading the copy the move made, and drops the
   * copy; {@code [{id, name, state: MOVED|SKIPPED|FAILED, reason, warning}]}.
   */
  @POST
  @Path( "staging/move/undo" )
  public Response undoStagingMove() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().undoStagingMove() ) ).build() );
  }

  /**
   * Administrators only (CWBA-413): drops the tables moved datasets were moved from, where they have the shape this
   * server gives a dataset's tables and no dataset reads them; undo is no longer possible afterwards.
   */
  @POST
  @Path( "staging/move/finish" )
  public Response finishStagingMove() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().finishStagingMove() ) ).build() );
  }

  /** Administrators only (CWBA-413): the move running now, or the last one, with each dataset's state. */
  @GET
  @Path( "staging/move" )
  public Response stagingMove() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().stagingMoveStatus() ) ).build() );
  }

  /**
   * Administrators only (CWBA-1055): what moving the API connections to the REST connector would do: each connection
   * with how it would sign in (never a value) or why it can't move, each dataset on one, and {@code calls}, how many
   * outside calls a check makes. Calls nothing outside.
   */
  @GET
  @Path( "api-connections/move/plan" )
  public Response planApiConnectionMove() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      service.get().planApiConnectionMove() ) ).build() );
  }

  /**
   * Administrators only (CWBA-1055): with {@code dryRun=true} (the default), starts a check in the background (202),
   * reading each dataset through its API connection and through the REST connection it would get, one read at a time,
   * changing nothing; with {@code dryRun=false}, checks again and moves the datasets whose rows are the same. The report
   * has counts, column names and where rows differ, never a value.
   */
  @POST
  @Path( "api-connections/move" )
  public Response moveApiConnections( @jakarta.ws.rs.QueryParam( "dryRun" ) @jakarta.ws.rs.DefaultValue( "true" )
                                      boolean dryRun ) {
    return DatasetsResource.respond( () -> Response.status( Response.Status.ACCEPTED ).entity(
      DatasetsResource.MAPPER.writeValueAsString( dryRun ? service.get().startApiConnectionCheck()
        : service.get().startApiConnectionMove() ) ).build() );
  }

  /** Administrators only (CWBA-1055): the check or move running now, or the last one. */
  @GET
  @Path( "api-connections/move" )
  public Response apiConnectionMove() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      service.get().apiConnectionMoveStatus() ) ).build() );
  }

  /**
   * Administrators only (CWBA-1055): switches every moved dataset back to its API connection and deletes the REST
   * connections the move made that no dataset reads; {@code {datasets}}.
   */
  @POST
  @Path( "api-connections/move/undo" )
  public Response undoApiConnectionMove() {
    return DatasetsResource.respond( () -> Response.ok( "{\"datasets\":" + service.get().undoApiConnectionMove() + "}" )
      .build() );
  }

  /**
   * Administrators only (CWBA-1055): ends the move; the API connections no dataset reads any more are removed, and undo
   * is no longer possible; {@code {datasets}}.
   */
  @POST
  @Path( "api-connections/move/finish" )
  public Response finishApiConnectionMove() {
    return DatasetsResource.respond( () -> Response.ok( "{\"datasets\":" + service.get().finishApiConnectionMove() + "}" )
      .build() );
  }

  /**
   * The modeling assistant (CWBA-79): {@code {enabled, provider: NONE|CLAUDE|OPENAI|AZURE_OPENAI|GEMINI|BEDROCK|ON_PREM,
   * providerLabel, model, apiKeySet, sendsData}}. Since CWBA-968 the provider is the one shared by all assistants;
   * anyone who may see datasets reads it (the console shows or hides the assistant). No address and no key.
   */
  @GET
  @Path( "assistant" )
  public Response getAssistant() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().assistantSettings() ) ).build() );
  }

  /**
   * Administrators only. {@code {enabled}} turns the modeling assistant on or off. A provider, model or key is refused:
   * they are set for all assistants under {@code ai-providers}.
   */
  @PUT
  @Path( "assistant" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response setAssistant( String body ) {
    return DatasetsResource.respond( () -> {
      JsonNode n = object( body, "Send {\"enabled\": true or false} as JSON in the request body" );
      for ( java.util.Iterator<String> f = n.fieldNames(); f.hasNext(); ) {
        String name = f.next();
        if ( !"enabled".equals( name ) ) {
          throw new DatasetApiException( Code.VALIDATION_FAILED, name, DatasetService.SHARED_PROVIDER,
            java.util.List.of( new DatasetProblem( name, "set under Administration, AI providers" ) ), null );
        }
      }
      if ( !n.path( "enabled" ).isBoolean() ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "Send {\"enabled\": true or false} as JSON in the request body" );
      }
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().setAssistantEnabled( n.get( "enabled" ).asBoolean() ) ) ).build();
    } );
  }

  /**
   * Administrators only (CWBA-969): the AI provider of all assistants (Datasets, Studio Pipelines, Studio Dashboards).
   * {@code {provider, model, endpoint, deployment, apiVersion, keySaved, region, accessKeyId, sessionTokenSaved, ready,
   * missing, updatedBy, updatedAt, providers, problem?}}; keys and secrets are never returned.
   */
  @GET
  @Path( "ai-providers" )
  public Response getAiProviders() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().aiProviders() ) ).build() );
  }

  /**
   * Administrators only: changes the AI provider. Any of {@code provider, model, endpoint, deployment, apiVersion, apiKey,
   * clearApiKey, region, accessKeyId, secretAccessKey, sessionToken, clearSessionToken}; a key left out is kept while the
   * provider stays the same.
   */
  @PUT
  @Path( "ai-providers" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response setAiProviders( String body ) {
    return DatasetsResource.respond( () -> {
      JsonNode n = object( body, "Send the AI provider setting as JSON in the request body" );
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().setAiProviders( n ) ) ).build();
    } );
  }

  /**
   * Administrators only: tries the AI provider in the body (as for a change, not saved) with one small call. {@code {ok,
   * error}}: the provider's words when it fails, never a key.
   */
  @POST
  @Path( "ai-providers/test" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response testAiProviders( String body ) {
    return DatasetsResource.respond( () -> {
      JsonNode n = body == null || body.isBlank() ? DatasetsResource.MAPPER.createObjectNode() : object( body, "Send the AI provider setting as JSON" );
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().testAiProviders( n ) ) ).build();
    } );
  }

  private static JsonNode object( String body, String message ) {
    if ( body == null || body.trim().isEmpty() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, message );
    }
    JsonNode n;
    try {
      n = DatasetsResource.MAPPER.readTree( body );
    } catch ( JsonProcessingException e ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, message );
    }
    if ( n == null || !n.isObject() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, message );
    }
    return n;
  }

  /**
   * Named API connections for REST sources (CWBA-77): {@code [{name, baseUrl, headers: [names]}]}. Header values are
   * never returned. Anyone who manages datasets reads them.
   */
  @GET
  @Path( "api-connections" )
  public Response getApiConnections() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().apiConnections() ) ).build() );
  }

  /**
   * Administrators: {@code [{name, baseUrl, headers: {name: value}}]} replaces them. A header whose value is null keeps
   * the value saved for that connection and header.
   */
  @PUT
  @Path( "api-connections" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response setApiConnections( String body ) {
    return DatasetsResource.respond( () -> {
      if ( body == null || body.trim().isEmpty() ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "Send the API connections as a JSON array" );
      }
      java.util.List<org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection> list;
      try {
        list = DatasetsResource.MAPPER.readValue( body, new com.fasterxml.jackson.core.type.TypeReference<
          java.util.List<org.pentaho.platform.dataaccess.dataset.source.ApiConnections.ApiConnection>>() { } );
      } catch ( JsonProcessingException e ) {
        DatasetFormatException f = DatasetJson.explain( e );
        throw new DatasetApiException( Code.INVALID_REQUEST, f.getPath(), f.getMessage(), null, e );
      }
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().setApiConnections( list ) ) ).build();
    } );
  }

  /**
   * Administrators: every VFS connection, whether datasets may use it and under which folder:
   * {@code [{name, type, allowed, root?}]}.
   */
  @GET
  @Path( "file-connections" )
  public Response getFileConnectionAccess() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().fileConnectionAccess() ) )
      .build() );
  }

  /** Administrators: {@code [{name, root?}]}, the VFS connections datasets may use; any other is refused. */
  @PUT
  @Path( "file-connections" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response setFileConnectionAccess( String body ) {
    return DatasetsResource.respond( () -> {
      if ( body == null || body.trim().isEmpty() ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "Send the allowed file connections as a JSON array" );
      }
      java.util.List<org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed> list;
      try {
        list = DatasetsResource.MAPPER.readValue( body, new com.fasterxml.jackson.core.type.TypeReference<
          java.util.List<org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess.Allowed>>() { } );
      } catch ( JsonProcessingException e ) {
        DatasetFormatException f = DatasetJson.explain( e );
        throw new DatasetApiException( Code.INVALID_REQUEST, f.getPath(), f.getMessage(), null, e );
      }
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().setFileConnectionAccess( list ) ) ).build();
    } );
  }

  /**
   * Administrators (CWBA-542): the former cloud connections file left by the upgrade to VFS connections:
   * {@code {present, changed, connections: [{name, type, stillThere}], versions, removable, refusal}}. No secret.
   */
  @GET
  @Path( "former-cloud-connections" )
  public Response getFormerCloudConnections() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      service.get().formerCloudConnections() ) ).build() );
  }

  /** Administrators: deletes it permanently; 409 with the reason while it may not go yet. Answers the new status. */
  @DELETE
  @Path( "former-cloud-connections" )
  public Response removeFormerCloudConnections() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      service.get().removeFormerCloudConnections() ) ).build() );
  }

  /**
   * Administrators: where datasets' transformations come from, and whether steps that run code are allowed:
   * {@code {folder, allowCodeSteps}}.
   */
  @GET
  @Path( "transformations" )
  public Response getTransformationSettings() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().transformationSettings() ) )
      .build() );
  }

  /** Administrators: {@code {folder, allowCodeSteps}}. The folder must be writable by administrators only; each run checks. */
  @PUT
  @Path( "transformations" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response setTransformationSettings( String body ) {
    return DatasetsResource.respond( () -> {
      org.pentaho.platform.dataaccess.dataset.source.TransformationSettings settings;
      try {
        settings = DatasetsResource.MAPPER.readValue( body == null || body.isBlank() ? "{}" : body,
          org.pentaho.platform.dataaccess.dataset.source.TransformationSettings.class );
      } catch ( JsonProcessingException e ) {
        DatasetFormatException f = DatasetJson.explain( e );
        throw new DatasetApiException( Code.INVALID_REQUEST, f.getPath(), f.getMessage(), null, e );
      }
      return Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().setTransformationSettings( settings ) ) ).build();
    } );
  }
}
