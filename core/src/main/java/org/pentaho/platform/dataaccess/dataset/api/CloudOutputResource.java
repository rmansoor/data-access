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

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;

import java.util.function.Supplier;

/**
 * Where scheduled reports may send their output (CWBA-377), for the schedule dialog: the cloud connections that allow
 * scheduled output and are shared with the schedule's owner, and their folders. Any signed-in user, for themselves;
 * {@code owner} (another user) only for administrators, who may schedule as someone else (CWBA-373).
 */
@Path( "/data-access/api/v2/cloud-output" )
@Produces( MediaType.APPLICATION_JSON )
public class CloudOutputResource {
  private final Supplier<DatasetService> service;

  public CloudOutputResource( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /** {@code [{id, name, type, bucket, prefix?}]}. */
  @GET
  @Path( "targets" )
  public Response targets( @QueryParam( "owner" ) String owner ) {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().output().outputTargets( owner ) ) ).build() );
  }

  /** {@code ["sub1", ...]}: the subfolders of a folder under the connection's root ("" for the root). */
  @GET
  @Path( "targets/{id}/folders" )
  public Response folders( @PathParam( "id" ) String id, @QueryParam( "folder" ) String folder, @QueryParam( "owner" ) String owner ) {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      service.get().output().outputFolders( id, folder, owner ) ) ).build() );
  }
}
