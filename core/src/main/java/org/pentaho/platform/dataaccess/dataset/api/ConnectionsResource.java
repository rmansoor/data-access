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
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;

import java.util.function.Supplier;

/** What dataset authors need to know about connections: a database's tables; the file connections and their folders. */
@Path( "/data-access/api/v2/connections" )
@Produces( MediaType.APPLICATION_JSON )
public class ConnectionsResource {

  private final Supplier<DatasetService> service;

  public ConnectionsResource( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /** {@code {"tables": [{schema, name, type, qualifiedName}], "truncated": bool}}, by schema and name. */
  @GET
  @Path( "{name}/tables" )
  public Response tables( @PathParam( "name" ) String name ) {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString( service.get().connectionTables( name ) ) ).build() );
  }

  /** PDI's VFS connections (CWBA-77): {@code {"connections": [{name, type}]}}; their settings stay in PDI. */
  @GET
  @Path( "files" )
  public Response fileConnections() {
    return DatasetsResource.respond( () -> Response.ok( DatasetsResource.MAPPER.writeValueAsString(
      java.util.Map.of( "connections", service.get().fileConnections() ) ) ).build() );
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
}
