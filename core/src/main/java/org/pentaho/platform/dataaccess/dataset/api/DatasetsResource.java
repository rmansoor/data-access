/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetFormatException;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.RunLogs;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.service.DatasetRefresh;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;
import org.pentaho.platform.dataaccess.dataset.service.DatasetShare;
import org.pentaho.platform.dataaccess.dataset.service.StoredDataset;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.util.List;
import java.util.function.Supplier;

/**
 * Datasets REST API, version 2: {@code /pentaho/plugin/data-access/api/v2/datasets}.
 * <p>
 * JSON in and out. Every read returns the dataset's version as an {@code ETag}; every update and
 * delete must send it back as {@code If-Match}, and is refused with 412 if the dataset changed in
 * between (428 if the header is missing). Errors are always JSON:
 * {@code {"code": "stale-version", "message": "…", "path": "columns[1].name", "problems": [...]}},
 * never an HTML error page. The v1 data source endpoints are unchanged.
 */
@Path( "/data-access/api/v2/datasets" )
@Produces( MediaType.APPLICATION_JSON )
public class DatasetsResource {

  private static final Log LOG = LogFactory.getLog( DatasetsResource.class );
  private static final String BASE = "data-access/api/v2/datasets/";

  private final Supplier<DatasetService> service;
  private final DatasetJson json = new DatasetJson();
  static final ObjectMapper MAPPER = DatasetJson.mapper();
  private final ObjectMapper mapper = MAPPER;

  /** @param service built per request, so it sees the caller's session (see the Spring wiring) */
  public DatasetsResource( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /**
   * {@code {"canCertify": bool, "datasets": [{id, name, description, owner, sourceType, version, updated, published?,
   * certification?, warning?}]}}, certified first, then by name. {@code published} ({domainId, catalogName}) once the
   * dataset has been published; {@code certification} ({by, at, note}) while it is certified; {@code warning}
   * ({kind: "REFRESH_FAILED", at, trigger, message}) while its latest load has failed.
   */
  @GET
  public Response list() {
    return handle( () -> {
      DatasetService datasets = service.get();
      ObjectNode body = mapper.createObjectNode();
      body.put( "canCertify", datasets.canCertify() );
      ArrayNode items = body.putArray( "datasets" );
      for ( StoredDataset s : datasets.list() ) {
        DatasetDefinition d = s.getDefinition();
        ObjectNode item = items.addObject();
        item.put( "id", d.getId() );
        item.put( "name", d.getName() );
        putIfPresent( item, "description", d.getDescription() );
        putIfPresent( item, "owner", d.getOwner() );
        if ( d.getSource() != null && d.getSource().getType() != null ) {
          item.put( "sourceType", d.getSource().getType().name() );
        }
        item.put( "version", s.getVersion() );
        item.put( "updated", s.getUpdated().toString() );
        if ( org.pentaho.platform.dataaccess.dataset.model.PublishedIds.published( d ) ) {
          ObjectNode published = item.putObject( "published" ).put( "domainId", d.getLegacy().getDomainId() )
            .put( "catalogName", d.getLegacy().getCatalogName() );
          // made independent of the dataset (CWBA-348): no longer replaced when it publishes
          if ( d.getLegacy().getDomainDetached() != null ) {
            published.set( "domainDetached", mapper.valueToTree( d.getLegacy().getDomainDetached() ) );
          }
          if ( d.getLegacy().getCatalogDetached() != null ) {
            published.set( "catalogDetached", mapper.valueToTree( d.getLegacy().getCatalogDetached() ) );
          }
          // CWBA-1271: whether it is offered for analysis, and the kind of reason when not (never the rule itself)
          org.pentaho.platform.dataaccess.dataset.model.AnalysisOffer offer = org.pentaho.platform.dataaccess.dataset.model.AnalysisOffer.of( d );
          if ( offer != null ) {
            ObjectNode analysis = published.putObject( "analysis" ).put( "available", offer.available );
            putIfPresent( analysis, "reason", offer.reason );
          }
        }
        if ( d.getLegacy() != null && d.getLegacy().getUpgradedFrom() != null ) {
          // CWBA-64: upgraded from a Data Source Wizard source
          item.putObject( "upgraded" ).put( "from", d.getLegacy().getUpgradedFrom() ).put( "domainId", d.getLegacy().getDomainId() );
          putIfPresent( (ObjectNode) item.get( "upgraded" ), "at", d.getLegacy().getUpgradedAt() );
        }
        if ( d.getCertification() != null ) {
          item.set( "certification", mapper.valueToTree( d.getCertification() ) );
        }
        datasets.failedRefresh( d.getId() ).ifPresent( failed -> {
          ObjectNode warning = item.putObject( "warning" ).put( "kind", "REFRESH_FAILED" );
          putIfPresent( warning, "at", failed.getFinished() );
          if ( failed.getTrigger() != null ) {
            warning.put( "trigger", failed.getTrigger().name() );
          }
          putIfPresent( warning, "message", failed.getError() );
        } );
      }
      return Response.ok( mapper.writeValueAsString( body ) ).build();
    } );
  }

  /** Creates a draft; 201 with its location and version. Without an id, one is made from the name. */
  @POST
  @Consumes( MediaType.APPLICATION_JSON )
  public Response create( String body ) {
    return handle( () -> {
      StoredDataset created = service.get().create( parse( body ) );
      URI location = URI.create( BASE + URLEncoder.encode( created.getDefinition().getId(), StandardCharsets.UTF_8 ) );
      return definition( Response.created( location ), created );
    } );
  }

  // ------------------------------------------------------------------------------------------------
  // Data Source Wizard sources (CWBA-64)

  /**
   * {@code {"sources": [{domainId, name, kind: CSV|SQL|MULTI_TABLE, status: READY|UPGRADED|UNREADABLE, reason?,
   * datasetId?}]}}: the server's Data Source Wizard sources. Needs the permission to manage datasets.
   */
  @GET
  @Path( "wizard-sources" )
  public Response wizardSources() {
    return handle( () -> {
      ObjectNode body = mapper.createObjectNode();
      ArrayNode items = body.putArray( "sources" );
      for ( DatasetService.WizardSource w : service.get().wizardSources() ) {
        ObjectNode item = items.addObject();
        item.put( "domainId", w.getDomainId() );
        putIfPresent( item, "name", w.getName() );
        item.put( "kind", w.getKind().name() );
        item.put( "status", w.getStatus().name() );
        putIfPresent( item, "reason", w.getReason() );
        putIfPresent( item, "datasetId", w.getDatasetId() );
      }
      return Response.ok( mapper.writeValueAsString( body ) ).build();
    } );
  }

  /**
   * A wizard source opened read-only: {@code {domainId, name, kind, datasetId?, unreadable?, definition?, notes: [..],
   * publish?: {unpublishable?, differences: [..]}}}. {@code definition} is what upgrading would store; {@code notes} what
   * it doesn't carry over; {@code publish} what publishing the upgraded dataset would change for saved reports.
   */
  @GET
  @Path( "wizard-sources/{domainId}" )
  public Response wizardSource( @PathParam( "domainId" ) String domainId ) {
    return handle( () -> {
      DatasetService.WizardPreview p = service.get().wizardSource( domainId );
      org.pentaho.platform.dataaccess.dataset.migration.WizardSourceConverter.Conversion c = p.getConversion();
      ObjectNode body = mapper.createObjectNode();
      body.put( "domainId", c.getDomainId() );
      putIfPresent( body, "name", c.getName() );
      body.put( "kind", c.getKind().name() );
      putIfPresent( body, "datasetId", p.getDatasetId() );
      putIfPresent( body, "unreadable", c.getUnreadable() );
      if ( c.getDefinition() != null ) {
        body.set( "definition", mapper.readTree( json.write( c.getDefinition() ) ) );
      }
      ArrayNode notes = body.putArray( "notes" );
      c.getNotes().forEach( notes::add );
      if ( p.getCheck() != null ) {
        ObjectNode publish = body.putObject( "publish" );
        putIfPresent( publish, "unpublishable", p.getCheck().getUnpublishable() );
        ArrayNode diffs = publish.putArray( "differences" );
        p.getCheck().getDifferences().forEach( diffs::add );
      }
      return Response.ok( mapper.writeValueAsString( body ) ).build();
    } );
  }

  /**
   * Upgrades a wizard source to a dataset (201 with its definition and version), or returns the dataset it was
   * upgraded to (200). The source is left as it is; 422 when its saved state can't be read.
   */
  @POST
  @Path( "wizard-sources/{domainId}/upgrade" )
  public Response upgradeWizardSource( @PathParam( "domainId" ) String domainId, @QueryParam( "keepTable" ) String keepTable ) {
    return handle( () -> {
      DatasetService.Upgrade u = service.get().upgrade( domainId, keepTable );
      StoredDataset s = u.getDataset();
      URI location = URI.create( BASE + URLEncoder.encode( s.getDefinition().getId(), StandardCharsets.UTF_8 ) );
      return definition( u.isCreated() ? Response.created( location ) : Response.ok().location( location ), s );
    } );
  }

  /** The original files (XMI, Mondrian schema) of the wizard source a dataset was upgraded from, as a zip; for those who may change the dataset. */
  @GET
  @Path( "{id}/wizard-original" )
  @Produces( "application/zip" )
  public Response wizardOriginal( @PathParam( "id" ) String id ) {
    return handle( () -> Response.ok( service.get().wizardOriginal( id ), "application/zip" )
      .header( "Content-Disposition", "attachment; filename=\"" + id + "-wizard-original.zip\"" ).build() );
  }

  @GET
  @Path( "{id}" )
  public Response get( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_NONE_MATCH ) String ifNoneMatch ) {
    return handle( () -> {
      StoredDataset stored = service.get().get( id );
      if ( ifNoneMatch != null && stored.getVersion().equals( version( ifNoneMatch ) ) ) {
        return Response.notModified( etag( stored ) ).build();
      }
      return definition( Response.ok(), stored );
    } );
  }

  /**
   * {@code {"canEdit": bool}}: whether the caller may change the dataset, by the same checks as saving it (CWBA-1039:
   * pickers link to the editor only then). 404 for a caller who can't read the dataset, as for a missing one.
   */
  @GET
  @Path( "{id}/access" )
  public Response access( @PathParam( "id" ) String id ) {
    return handle( () -> {
      ObjectNode body = mapper.createObjectNode().put( "canEdit", service.get().canEdit( id ) );
      return Response.ok( mapper.writeValueAsString( body ) ).build();
    } );
  }

  /** Replaces the draft. Requires If-Match with the version last read. */
  @PUT
  @Path( "{id}" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response update( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch, String body ) {
    return handle( () -> {
      DatasetService s = service.get();
      return definition( Response.ok(), s.update( id, parse( body ), expected( s, id, ifMatch ) ) );
    } );
  }

  /** Deletes the dataset. Requires If-Match with the version last read. */
  @DELETE
  @Path( "{id}" )
  public Response delete( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch,
                          @QueryParam( "confirm" ) boolean confirm ) {
    return handle( () -> {
      DatasetService s = service.get();
      // Reports that use it: 409 IN_USE naming them, unless confirmed (CWBA-80).
      s.delete( id, expected( s, id, ifMatch ), confirm );
      return Response.noContent().build();
    } );
  }

  /**
   * Certifies the dataset as trusted, as the caller, with an optional {@code {"note": "…"}} (at most 500 characters);
   * answers the definition with its new ETag. Needs the Certify Datasets permission; no If-Match, since it changes
   * nothing an author edits. Editing the dataset's source, columns, model, joins or row security withdraws it.
   */
  @PUT
  @Path( "{id}/certification" )
  @Consumes( MediaType.WILDCARD )
  public Response certify( @PathParam( "id" ) String id, String body ) {
    return handle( () -> {
      String note = null;
      if ( body != null && !body.trim().isEmpty() ) {
        com.fasterxml.jackson.databind.JsonNode node;
        try {
          node = mapper.readTree( body );
        } catch ( JsonProcessingException e ) {
          throw new DatasetApiException( Code.INVALID_DEFINITION, "Send {\"note\": \"…\"} as JSON, or nothing" );
        }
        if ( node.hasNonNull( "note" ) ) {
          note = node.get( "note" ).asText();
        }
      }
      return definition( Response.ok(), service.get().certify( id, note ) );
    } );
  }

  /** Withdraws the dataset's certification (Certify Datasets permission); answers the definition with its ETag. */
  @DELETE
  @Path( "{id}/certification" )
  public Response uncertify( @PathParam( "id" ) String id ) {
    return handle( () -> definition( Response.ok(), service.get().uncertify( id ) ) );
  }

  /**
   * {@code {"valid": true|false, "problems": [{path, message}], "warnings": [..]}}: what blocks publishing, and what
   * wouldn't block it but would make totals wrong (a join on a column that repeats, CWBA-73).
   */
  @POST
  @Path( "{id}/validate" )
  public Response validate( @PathParam( "id" ) String id ) {
    return handle( () -> {
      DatasetService s = service.get();
      List<DatasetProblem> problems = s.validate( id );
      ObjectNode body = mapper.createObjectNode();
      body.put( "valid", problems.isEmpty() );
      problemsInto( body, problems );
      ArrayNode warnings = body.putArray( "warnings" );
      if ( problems.isEmpty() ) {
        s.joinWarnings( id ).forEach( warnings::add );
      }
      return Response.ok( mapper.writeValueAsString( body ) ).build();
    } );
  }

  /**
   * Who the dataset is shared with: {@code {"restricted": false, "entries": []}}, or restricted to
   * users and roles with READ or WRITE access. The ETag is the sharing's own version.
   */
  @GET
  @Path( "{id}/acl" )
  public Response getAcl( @PathParam( "id" ) String id ) {
    return handle( () -> share( Response.ok(), service.get().getSharing( id ) ) );
  }

  /** Replaces the sharing. Owner or administrator only; requires If-Match with the sharing's ETag. */
  @PUT
  @Path( "{id}/acl" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response setAcl( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch, String body ) {
    return handle( () -> {
      DatasetService s = service.get();
      DatasetShare share = parseShare( body );
      String expected = ifMatch == null || ifMatch.trim().isEmpty() ? null
        : "*".equals( ifMatch.trim() ) ? s.getSharing( id ).tag() : version( ifMatch );
      return share( Response.ok(), s.setSharing( id, share, expected ) );
    } );
  }

  /**
   * The source's first rows: {@code {"columns": [{name, type, sourceType, nullable, table}], "rows": [[…]],
   * "truncated": bool}}. {@code limit} is 1 to 1000 (100 by default); {@code table} picks a table of a
   * TABLES source.
   */
  @POST
  @Path( "{id}/sample" )
  public Response sample( @PathParam( "id" ) String id, @QueryParam( "limit" ) Integer limit, @QueryParam( "table" ) String table ) {
    return handleRead( "sample", id, () -> Response.ok( mapper.writeValueAsString( service.get().sample( id, limit, table ) ) ).build() );
  }

  /**
   * What reports will see (CWBA-67): {@code {"columns": [{name, label, role: FIELD|MEASURE, type, aggregation?,
   * format?}], "rows": [[…]], "truncated": bool, "millis": n}}, from a query on the model publishing would generate.
   * The body, all optional: {@code {"fields": [column names to group by], "measures": [model measure names],
   * "limit": 1..1000 (100), "definition": {the editor's unsaved definition}}}. Without fields or measures, the model's
   * measures by its first dimension's top level (or, with no measures, the first columns' rows). The query is
   * stopped after 15 seconds.
   */
  @POST
  @Path( "{id}/preview" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response preview( @PathParam( "id" ) String id, String body, @Context HttpServletRequest request ) {
    return previewFor( id, body, request );
  }

  /** As the preview, outside a request (tests). */
  Response preview( String id, String body ) {
    return previewFor( id, body, null );
  }

  private Response previewFor( String id, String body, HttpServletRequest request ) {
    return handleRead( "preview", id, () -> {
      com.fasterxml.jackson.databind.JsonNode req;
      try {
        req = body == null || body.trim().isEmpty() ? mapper.createObjectNode() : mapper.readTree( body );
      } catch ( JsonProcessingException e ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "", "The request is not JSON: " + e.getOriginalMessage(), null, e );
      }
      if ( !req.isObject() ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "", "The request must be a JSON object", null, null );
      }
      org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request r =
        new org.pentaho.platform.dataaccess.dataset.model.DatasetPreview.Request();
      r.setFields( names( req, "fields" ) );
      r.setMeasures( names( req, "measures" ) );
      if ( req.hasNonNull( "asRole" ) ) {
        if ( !req.get( "asRole" ).isTextual() ) {
          throw new DatasetApiException( Code.INVALID_REQUEST, "asRole", "asRole must be a role name", null, null );
        }
        r.setAsRole( req.get( "asRole" ).asText() );
      }
      if ( req.has( "limit" ) && !req.get( "limit" ).isNull() ) {
        if ( !req.get( "limit" ).canConvertToInt() ) {
          throw new DatasetApiException( Code.INVALID_REQUEST, "limit", "limit must be a whole number", null, null );
        }
        r.setLimit( req.get( "limit" ).asInt() );
      }
      DatasetDefinition draft = req.hasNonNull( "definition" ) ? parse( mapper.writeValueAsString( req.get( "definition" ) ) ) : null;
      return Response.ok( mapper.writeValueAsString( service.get().preview( id, draft, r, DraftSessions.of( request ) ) ) ).build();
    } );
  }

  /**
   * CWBA-828: loads the first 1,000 rows of a file dataset that isn't loaded yet into a draft table of this user and
   * session, so the preview above and the assistant's example values work before the first save: {@code {ready, loaded,
   * rows, capped, cap, warnings, reason?}}. The table's name is never answered. Without a session (a token call), or on
   * a server node that can't stage, {@code ready} is false and {@code reason} says to save first.
   */
  @POST
  @Path( "{id}/draft-table" )
  public Response prepareDraftTable( @PathParam( "id" ) String id, @Context HttpServletRequest request ) {
    return handle( () -> Response.ok( mapper.writeValueAsString( service.get().prepareDraftTable( id, DraftSessions.of( request ) ) ) ).build() );
  }

  /** CWBA-828: the editor closed without saving; drops this session's draft table of the dataset. */
  @DELETE
  @Path( "{id}/draft-table" )
  public Response dropDraftTable( @PathParam( "id" ) String id, @Context HttpServletRequest request ) {
    return handle( () -> {
      service.get().dropDraftTable( id, DraftSessions.of( request ) );
      return Response.noContent().build();
    } );
  }

  private static List<String> names( com.fasterxml.jackson.databind.JsonNode req, String field ) {
    com.fasterxml.jackson.databind.JsonNode n = req.get( field );
    if ( n == null || n.isNull() ) {
      return null;
    }
    if ( !n.isArray() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, field, field + " must be a list of names", null, null );
    }
    List<String> out = new java.util.ArrayList<>();
    for ( com.fasterxml.jackson.databind.JsonNode e : n ) {
      if ( !e.isTextual() ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, field, field + " must be a list of names", null, null );
      }
      out.add( e.asText() );
    }
    return out;
  }

  /**
   * Each column's profile over the source's first rows: {@code {"rows", "truncated", "typesFrom", "columns": [{name,
   * type, values, empty, distinct, typeConfidence, min, max, histogram, problems}]}}. {@code limit} is 1 to
   * 1,000,000 (100,000 by default); {@code table} picks a table of a TABLES source.
   */
  @POST
  @Path( "{id}/profile" )
  public Response profile( @PathParam( "id" ) String id, @QueryParam( "limit" ) Integer limit, @QueryParam( "table" ) String table ) {
    return handleRead( "profile", id, () -> Response.ok( mapper.writeValueAsString( service.get().profile( id, limit, table ) ) )
      .type( MediaType.APPLICATION_JSON ).build() );
  }

  /**
   * Uploads the dataset's CSV file: the request body is the file itself (any content type), and
   * {@code name} its file name on the uploader's computer. Requires If-Match with the version last
   * read; answers the definition, now naming the stored file, with its new ETag. 413 when the file
   * is too large, 415 when it isn't a text file.
   */
  @PUT
  @Path( "{id}/file" )
  @Consumes( MediaType.WILDCARD )
  public Response uploadFile( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch,
                              @QueryParam( "name" ) String name, InputStream body ) {
    return handle( () -> {
      DatasetService s = service.get();
      return definition( Response.ok(), s.uploadFile( id, expected( s, id, ifMatch ), name, body ) );
    } );
  }

  /**
   * Refreshes a file dataset with a new file (the request body), in the background: {@code mode=replace}
   * loads it instead of the dataset's files, {@code mode=append} after them. Requires If-Match with the
   * version last read. 422 with every difference when its columns don't match the dataset's. Answers
   * 202 with the job (follow it at GET .../stage); a value that doesn't fit fails the job and leaves
   * the dataset as it was. Each refresh is recorded at GET .../refreshes.
   */
  @POST
  @Path( "{id}/files" )
  @Consumes( MediaType.WILDCARD )
  public Response refreshWithFile( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch,
                                   @QueryParam( "mode" ) String mode, @QueryParam( "name" ) String name, InputStream body ) {
    return handle( () -> {
      DatasetService s = service.get();
      DatasetRefresh.Mode m;
      try {
        m = DatasetRefresh.Mode.valueOf( mode == null ? "" : mode.trim().toUpperCase( java.util.Locale.ROOT ) );
      } catch ( IllegalArgumentException e ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "mode", "mode must be replace or append", null, e );
      }
      return Response.accepted( mapper.writeValueAsString( s.startRefresh( id, expected( s, id, ifMatch ), m, name, body ) ) )
        .type( MediaType.APPLICATION_JSON ).build();
    } );
  }

  /** The dataset's scheduled reload: {@code {cron, timeZone, jobId, state, owner, nextRun, lastRun}}; 404 when it has none. */
  /** Writes the dataset's loaded rows to its connector table now (CWBA-628): the WRITE recorded in its history. */
  @POST
  @Path( "{id}/connector-output" )
  public Response writeToConnector( @PathParam( "id" ) String id ) {
    return respond( () -> Response.ok( MAPPER.writeValueAsString( service.get().writeToConnector( id ) ) ).build() );
  }

  @GET
  @Path( "{id}/schedule" )
  public Response schedule( @PathParam( "id" ) String id ) {
    return handle( () -> {
      java.util.Optional<org.pentaho.platform.dataaccess.dataset.service.DatasetSchedule> s = service.get().schedule( id );
      if ( s.isEmpty() ) {
        throw new DatasetApiException( Code.NOT_FOUND, "", "The dataset isn't scheduled", null, null );
      }
      return Response.ok( mapper.writeValueAsString( s.get() ) ).type( MediaType.APPLICATION_JSON ).build();
    } );
  }

  /** Schedules the file dataset's reload, replacing its schedule: body {@code {cron, timeZone}}. */
  @PUT
  @Path( "{id}/schedule" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response setSchedule( @PathParam( "id" ) String id, String body ) {
    return handle( () -> {
      org.pentaho.platform.dataaccess.dataset.service.DatasetSchedule s;
      try {
        s = mapper.readValue( body, org.pentaho.platform.dataaccess.dataset.service.DatasetSchedule.class );
      } catch ( java.io.IOException e ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "", "The body isn't a schedule: " + e.getMessage(), null, e );
      }
      return Response.ok( mapper.writeValueAsString( service.get().setSchedule( id, s ) ) ).type( MediaType.APPLICATION_JSON ).build();
    } );
  }

  /** Stops the dataset's scheduled reloads. */
  @DELETE
  @Path( "{id}/schedule" )
  public Response removeSchedule( @PathParam( "id" ) String id ) {
    return handle( () -> {
      service.get().removeSchedule( id );
      return Response.noContent().build();
    } );
  }

  /**
   * The dataset's loads, newest first (up to 100): {@code {"refreshes": [{id, mode, trigger, user, file,
   * started, finished, state, rows, error, warnings, republished}]}}.
   */
  @GET
  @Path( "{id}/refreshes" )
  public Response refreshes( @PathParam( "id" ) String id ) {
    return handle( () -> {
      java.util.Map<String, Object> body = java.util.Map.of( "refreshes", service.get().refreshes( id ) );
      return Response.ok( mapper.writeValueAsString( body ) ).type( MediaType.APPLICATION_JSON ).build();
    } );
  }

  /**
   * Administrators: keeps the table the Data Source Wizard loaded for a dataset upgraded before the table check
   * ({@code ?table=} its name, as the dataset's message gives it). Answers the dataset; its ETag is the new version.
   */
  @POST
  @Path( "{id}/keep-table" )
  public Response keepTable( @PathParam( "id" ) String id, @QueryParam( "table" ) String table ) {
    return handle( () -> {
      StoredDataset kept = service.get().keepWizardTable( id, table );
      return Response.ok( mapper.writeValueAsString( kept.getDefinition() ) ).tag( etag( kept ) ).type( MediaType.APPLICATION_JSON ).build();
    } );
  }

  /**
   * Loads a FILE source's uploaded file into a new table on the staging connection and points the
   * dataset at it. Requires If-Match with the version last read; the response's ETag is the new
   * version. Body: {@code {"connection", "table", "rows", "columns": [{sourceName, name, type, sqlType}],
   * "warnings": […]}}.
   */
  @POST
  @Path( "{id}/stage" )
  public Response stage( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch,
                         @QueryParam( "async" ) boolean async ) {
    return handleRead( "load", id, () -> {
      DatasetService s = service.get();
      if ( async ) {
        // 202 with the job; follow it at GET .../stage, stop it with DELETE .../stage.
        return Response.accepted( mapper.writeValueAsString( s.startLoad( id, expected( s, id, ifMatch ) ) ) )
          .type( MediaType.APPLICATION_JSON ).build();
      }
      DatasetService.Staging staged = s.stage( id, expected( s, id, ifMatch ) );
      return Response.ok( mapper.writeValueAsString( staged.getTable() ) ).tag( etag( staged.getDataset() ) )
        .type( MediaType.APPLICATION_JSON ).build();
    } );
  }

  /**
   * The dataset's running or last background load: {@code {"id", "state": RUNNING|SUCCEEDED|FAILED|CANCELLED,
   * "rowsRead", "rowsLoaded", "started", "finished", "table", "version", "error"}}. 404 when there
   * has been none since the server started.
   */
  @GET
  @Path( "{id}/stage" )
  public Response loadStatus( @PathParam( "id" ) String id ) {
    return handle( () -> Response.ok( mapper.writeValueAsString( service.get().loadStatus( id ) ) ).build() );
  }

  /** Asks the running background load to stop; it stops within the next thousand rows and leaves nothing behind. */
  @DELETE
  @Path( "{id}/stage" )
  public Response cancelLoad( @PathParam( "id" ) String id ) {
    return handle( () -> Response.accepted( mapper.writeValueAsString( service.get().cancelLoad( id ) ) )
      .type( MediaType.APPLICATION_JSON ).build() );
  }

  /**
   * Publishes the dataset for reporting: its metadata domain (Interactive Reports, Report Designer) and,
   * when its model has measures, its Mondrian catalog (Analyzer). Requires If-Match with the version last
   * read; the ETag is the version afterwards, which is new on the first publish (the ids are fixed then).
   * Body: {@code {"domainId", "modelId", "catalogName", "analysis", "warnings": […]}}.
   */
  @POST
  @Path( "{id}/publish" )
  public Response publish( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch, String request ) {
    return handle( () -> {
      DatasetService s = service.get();
      DatasetService.Published p = s.publish( id, expected( s, id, ifMatch ), note( request ), null );
      return published( p );
    } );
  }

  /**
   * Makes the domain, the catalog or both that the dataset published independent of it (CWBA-348): publishing then
   * leaves them as they are. Body {@code {"artifact": "domain"|"catalog"|"both"}}; If-Match with the version last
   * read. Answers the dataset, with its new ETag.
   */
  @POST
  @Path( "{id}/detach" )
  public Response detach( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch, String request ) {
    return handle( () -> {
      DatasetService s = service.get();
      return definition( Response.ok(), s.detach( id, expected( s, id, ifMatch ), artifact( request ) ) );
    } );
  }

  /** Gives detached artifacts back to the dataset (as {@link #detach}): its next publish replaces them. */
  @POST
  @Path( "{id}/reattach" )
  public Response reattach( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch, String request ) {
    return handle( () -> {
      DatasetService s = service.get();
      return definition( Response.ok(), s.reattach( id, expected( s, id, ifMatch ), artifact( request ) ) );
    } );
  }

  private DatasetService.Artifact artifact( String body ) throws JsonProcessingException {
    com.fasterxml.jackson.databind.JsonNode n = body == null || body.trim().isEmpty() ? null : mapper.readTree( body );
    return DatasetService.Artifact.parse( n != null && n.path( "artifact" ).isTextual() ? n.get( "artifact" ).asText() : null );
  }

  /** The body {@code {"note": "why"}} of a publish or restore, optional: its note, or null. */
  private String note( String body ) throws JsonProcessingException {
    if ( body == null || body.trim().isEmpty() ) {
      return null;
    }
    com.fasterxml.jackson.databind.JsonNode n = mapper.readTree( body );
    if ( !n.isObject() || n.has( "note" ) && !n.get( "note" ).isTextual() && !n.get( "note" ).isNull() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "note", "Send {\"note\": \"…\"}, or nothing", null, null );
    }
    return n.hasNonNull( "note" ) ? n.get( "note" ).asText() : null;
  }

  // ------------------------------------------------------------------------------------------------
  // Remote files (CWBA-77)

  /**
   * Fetches a remote file dataset's file now (If-Match): {@code {"file": {name, modified, size, fetchedAt},
   * "unchanged": bool}} with the dataset's new ETag. With {@code onlyNew=true}, a file no newer than the last is left.
   */
  @POST
  @Path( "{id}/pull" )
  public Response pull( @PathParam( "id" ) String id, @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch,
                        @QueryParam( "onlyNew" ) boolean onlyNew ) {
    return handleRead( "fetch", id, () -> {
      DatasetService s = service.get();
      DatasetService.Pulled p = s.pull( id, expected( s, id, ifMatch ), onlyNew );
      return Response.ok( mapper.writeValueAsString( java.util.Map.of( "file", p.getFile(), "unchanged", p.isUnchanged() ) ) )
        .tag( etag( p.dataset ) ).build();
    } );
  }

  /** A transformation dataset's run log (CWBA-78), as text: GET {id}/runlogs/{logId}, linked from its refreshes. */
  @GET
  @Path( "{id}/runlogs/{logId}" )
  @Produces( { MediaType.TEXT_PLAIN, MediaType.APPLICATION_JSON } )
  public Response runLog( @PathParam( "id" ) String id, @PathParam( "logId" ) String logId ) {
    return handle( () -> {
      RunLogs.RunLog log = service.get().runLog( id, logId );
      String head = "Transformation " + log.transformation + ", run " + log.at + ": " + ( log.ok ? "succeeded" : "failed" ) + ", " + log.rows
        + " rows\n\n";
      return Response.ok( head + ( log.log == null ? "" : log.log ), MediaType.TEXT_PLAIN_TYPE.withCharset( "UTF-8" ) ).build();
    } );
  }

  // ------------------------------------------------------------------------------------------------
  // Lineage (CWBA-80)

  /**
   * {@code {upstream, published, domainId?, catalogName?, downstream: [{path, title, type, via?, references}], hidden,
   * scannedAt?}}: what feeds the dataset and the reports that use it. With {@code refresh=true}, the repository is scanned
   * for changed reports first.
   */
  @GET
  @Path( "{id}/lineage" )
  public Response lineage( @PathParam( "id" ) String id, @QueryParam( "refresh" ) boolean refresh ) {
    return handle( () -> Response.ok( mapper.writeValueAsString( service.get().lineage( id, refresh ) ) ).build() );
  }

  /**
   * Which reports publishing a changed definition would break: {@code {"definition": …}} -> {@code {removed, affected:
   * [{path, title, type, via?, missing}], hidden}}.
   */
  @POST
  @Path( "{id}/impact" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response impact( @PathParam( "id" ) String id, String body ) {
    return handle( () -> {
      com.fasterxml.jackson.databind.JsonNode req = body == null || body.trim().isEmpty() ? null : mapper.readTree( body );
      if ( req == null || !req.hasNonNull( "definition" ) ) {
        throw new DatasetApiException( DatasetApiException.Code.INVALID_REQUEST, "definition", "Send {\"definition\": …}: the changed "
          + "dataset", null, null );
      }
      DatasetDefinition draft = parse( mapper.writeValueAsString( req.get( "definition" ) ) );
      return Response.ok( mapper.writeValueAsString( service.get().impact( id, draft ) ) ).build();
    } );
  }

  /** Scans the repository's reports for changes now: {@code {scannedAt, scanMillis, scanned, read}}. */
  @POST
  @Path( "lineage/scan" )
  public Response scanLineage() {
    return handle( () -> Response.ok( mapper.writeValueAsString( service.get().scanLineage() ) ).build() );
  }

  // ------------------------------------------------------------------------------------------------
  // Modeling assistant (CWBA-79)

  /**
   * What the modeling assistant proposes: {@code {provider, sentData, explanation?, suggestions: [{id, kind, source,
   * title, reason, change}], warnings}}. Optional body {@code {"definition": the editor's unsaved definition}}. Nothing is
   * applied. 404 when the assistant is turned off.
   */
  @POST
  @Path( "{id}/suggestions" )
  public Response suggestions( @PathParam( "id" ) String id, String body, @Context HttpServletRequest request ) {
    return suggestionsFor( id, body, request );
  }

  /** As the suggestions, outside a request (tests). */
  Response suggestions( String id, String body ) {
    return suggestionsFor( id, body, null );
  }

  private Response suggestionsFor( String id, String body, HttpServletRequest request ) {
    return handle( () -> {
      DatasetDefinition draft = null;
      if ( body != null && !body.trim().isEmpty() ) {
        com.fasterxml.jackson.databind.JsonNode req = mapper.readTree( body );
        if ( req.hasNonNull( "definition" ) ) {
          draft = parse( mapper.writeValueAsString( req.get( "definition" ) ) );
        }
      }
      return Response.ok( mapper.writeValueAsString( service.get().suggestions( id, draft, DraftSessions.of( request ) ) ) ).build();
    } );
  }

  // ------------------------------------------------------------------------------------------------
  // Model as code (CWBA-81)

  /** The dataset as files to review and promote: a zip of dataset.json, versions.json, the generated XMI and Mondrian, a README. */
  @GET
  @Path( "{id}/export" )
  @Produces( "application/zip" )
  public Response export( @PathParam( "id" ) String id ) {
    return handle( () -> Response.ok( service.get().export( id ), "application/zip" )
      .header( "Content-Disposition", "attachment; filename=\"" + id + "-dataset.zip\"" ).build() );
  }

  /**
   * Imports an exported zip (or a dataset.json) as the body. Without {@code apply}: the checks and what would change,
   * nothing stored. With {@code apply=true}: created or updated; with {@code publish=true} too, published as the next
   * version ({@code note} says why). {@code {datasetId, exists, applied, problems, changes, versions, published,
   * warnings}}; 422 with the problems when applying a package that has some.
   */
  @POST
  @Path( "import" )
  @Consumes( { "application/zip", "application/octet-stream", MediaType.APPLICATION_JSON } )
  public Response importPackage( @QueryParam( "apply" ) boolean apply, @QueryParam( "publish" ) boolean publish,
                                 @QueryParam( "note" ) String note, byte[] body ) {
    return handle( () -> {
      DatasetService.Import result = service.get().importPackage( body, apply, publish, note );
      if ( apply && !result.isApplied() ) {
        throw new DatasetApiException( Code.VALIDATION_FAILED, result.getProblems().get( 0 ).getPath(),
          "The dataset can't be imported: " + result.getProblems().get( 0 ), result.getProblems(), null );
      }
      return Response.ok( mapper.writeValueAsString( result ) ).type( MediaType.APPLICATION_JSON ).build();
    } );
  }

  // ------------------------------------------------------------------------------------------------
  // Versions (CWBA-76)

  /** {@code {"versions": [{number, author, at, note?, restoredFrom?}]}}: each publish of the dataset, newest first. */
  @GET
  @Path( "{id}/versions" )
  public Response versions( @PathParam( "id" ) String id ) {
    return handle( () -> Response.ok( mapper.writeValueAsString( java.util.Map.of( "versions", service.get().versions( id ) ) ) ).build() );
  }

  /** One version: {@code {number, author, at, note?, restoredFrom?, definition}}. */
  @GET
  @Path( "{id}/versions/{number}" )
  public Response version( @PathParam( "id" ) String id, @PathParam( "number" ) int number ) {
    return handle( () -> Response.ok( mapper.writeValueAsString( service.get().version( id, number ) ) ).build() );
  }

  /**
   * {@code {"changes": [{section, kind: ADDED|REMOVED|CHANGED, name?, fields?, before?, after?}]}}: what changed from
   * version {@code number} to version {@code to}, or, without {@code to}, to the dataset as it is now.
   */
  @GET
  @Path( "{id}/versions/{number}/diff" )
  public Response diff( @PathParam( "id" ) String id, @PathParam( "number" ) int number, @QueryParam( "to" ) Integer to ) {
    return handle( () -> Response.ok( mapper.writeValueAsString( java.util.Map.of( "changes", service.get().diff( id, number, to ) ) ) )
      .build() );
  }

  /**
   * Publishes version {@code number} again as a new version (If-Match the dataset's version); optional body
   * {@code {"note"}}. Answers as publish does; the ETag is the dataset's new version.
   */
  @POST
  @Path( "{id}/versions/{number}/restore" )
  public Response restore( @PathParam( "id" ) String id, @PathParam( "number" ) int number,
                           @HeaderParam( HttpHeaders.IF_MATCH ) String ifMatch, String request ) {
    return handle( () -> {
      DatasetService s = service.get();
      return published( s.restore( id, number, expected( s, id, ifMatch ), note( request ) ) );
    } );
  }

  private Response published( DatasetService.Published p ) throws JsonProcessingException {
    {
      java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
      body.put( "domainId", p.getIds().getDomainId() );
      body.put( "modelId", p.getIds().getModelId() );
      body.put( "catalogName", p.getIds().getCatalogName() );
      body.put( "analysis", p.isAnalysis() );
      body.put( "warnings", p.getWarnings() );
      return Response.ok( mapper.writeValueAsString( body ) ).tag( etag( p.getDataset() ) ).type( MediaType.APPLICATION_JSON )
        .build();
    }
  }

  /**
   * The Agile BI modeler's suggested model for the dataset's kept columns ({@code {"dimensions", "measures"}},
   * as {@code model} in the definition); nothing is stored.
   */
  /**
   * {@code {"suggestions": [{fromTable, fromColumn, toTable, toColumn, reason: FOREIGN_KEY|NAME}]}}: joins the dataset's
   * tables could use, from the many side, leaving out those it has (CWBA-73).
   */
  @GET
  @Path( "{id}/relationships/suggestions" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response joinSuggestions( @PathParam( "id" ) String id ) {
    return handle( () -> {
      ObjectNode body = mapper.createObjectNode();
      body.set( "suggestions", mapper.valueToTree( service.get().joinSuggestions( id ) ) );
      return Response.ok( mapper.writeValueAsString( body ) ).build();
    } );
  }

  @GET
  @Path( "{id}/model/suggestion" )
  public Response suggestModel( @PathParam( "id" ) String id ) {
    return handle( () -> Response.ok( mapper.writeValueAsString( service.get().suggestModel( id ) ) )
      .type( MediaType.APPLICATION_JSON ).build() );
  }

  // ------------------------------------------------------------------------------------------------

  private DatasetDefinition parse( String body ) {
    if ( body == null || body.trim().isEmpty() ) {
      throw new DatasetApiException( Code.INVALID_DEFINITION, "Send the dataset definition as JSON in the request body" );
    }
    try {
      return json.read( body );
    } catch ( DatasetFormatException e ) {
      throw new DatasetApiException( Code.INVALID_DEFINITION, e.getPath(), e.getMessage(), null, e );
    }
  }

  private DatasetShare parseShare( String body ) {
    if ( body == null || body.trim().isEmpty() ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Send the sharing as JSON in the request body" );
    }
    try {
      return mapper.readValue( body, DatasetShare.class );
    } catch ( JsonProcessingException e ) {
      DatasetFormatException f = DatasetJson.explain( e );
      throw new DatasetApiException( Code.INVALID_REQUEST, f.getPath(), f.getMessage(), null, e );
    }
  }

  private Response share( Response.ResponseBuilder builder, DatasetShare share ) throws JsonProcessingException {
    return builder.tag( new EntityTag( share.tag() ) ).entity( mapper.writeValueAsString( share ) ).type( MediaType.APPLICATION_JSON ).build();
  }

  private Response definition( Response.ResponseBuilder builder, StoredDataset stored ) {
    return builder.tag( etag( stored ) ).entity( json.write( stored.getDefinition() ) ).type( MediaType.APPLICATION_JSON ).build();
  }

  private static EntityTag etag( StoredDataset stored ) {
    return new EntityTag( stored.getVersion() );
  }

  /** The version an If-Match names; "*" means whatever is current. Null when absent. */
  private static String expected( DatasetService s, String id, String ifMatch ) {
    if ( ifMatch == null || ifMatch.trim().isEmpty() ) {
      return null;
    }
    return "*".equals( ifMatch.trim() ) ? s.get( id ).getVersion() : version( ifMatch );
  }

  /** {@code "3"}, {@code W/"3"} or {@code 3} -> {@code 3}. */
  static String version( String tag ) {
    String t = tag.trim();
    if ( t.startsWith( "W/" ) ) {
      t = t.substring( 2 );
    }
    if ( t.length() >= 2 && t.startsWith( "\"" ) && t.endsWith( "\"" ) ) {
      t = t.substring( 1, t.length() - 1 );
    }
    return t;
  }

  private Response handle( Action action ) {
    return respond( action );
  }

  /** As {@link #handle}, and a refused read of the dataset's source goes to the log too (CWBA-516). */
  private Response handleRead( String op, String id, Action action ) {
    return respond( () -> {
      try {
        return action.run();
      } catch ( DatasetApiException e ) {
        org.pentaho.platform.dataaccess.dataset.service.SourceFailures.refused( op, id, e );
        throw e;
      }
    } );
  }

  /** Runs a request, answering API errors with their code and problems, anything else as INTERNAL. */
  static Response respond( Action action ) {
    try {
      return action.run();
    } catch ( DatasetApiException e ) {
      return error( e.getCode(), e.getMessage(), e.getPath(), e.getProblems() );
    } catch ( Exception e ) {
      LOG.error( "Datasets API request failed", e );
      return error( Code.INTERNAL, "The server could not complete the request; see the server log", "", List.of() );
    }
  }

  private static Response error( Code code, String message, String path, List<DatasetProblem> problems ) {
    ObjectNode body = MAPPER.createObjectNode();
    body.put( "code", code.wire() );
    body.put( "message", message );
    putIfPresent( body, "path", path );
    if ( !problems.isEmpty() ) {
      problemsInto( body, problems );
    }
    String text;
    try {
      text = MAPPER.writeValueAsString( body );
    } catch ( Exception e ) {
      text = "{\"code\":\"internal\"}";
    }
    return Response.status( code.getStatus() ).entity( text ).type( MediaType.APPLICATION_JSON ).build();
  }

  private static void problemsInto( ObjectNode body, List<DatasetProblem> problems ) {
    ArrayNode list = body.putArray( "problems" );
    for ( DatasetProblem p : problems ) {
      list.addObject().put( "path", p.getPath() ).put( "message", p.getMessage() );
    }
  }

  private static void putIfPresent( ObjectNode node, String field, String value ) {
    if ( value != null && !value.isEmpty() ) {
      node.put( field, value );
    }
  }

  @FunctionalInterface
  interface Action {
    Response run() throws Exception;
  }
}
