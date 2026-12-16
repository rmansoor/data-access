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

import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HEAD;
import jakarta.ws.rs.OPTIONS;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

import java.net.URI;

/**
 * The old address of the connections' API (CWBA-367, before CWBA-392 renamed cloud connections to VFS connections):
 * {@code /data-access/api/v2/settings/cloud-connections[/...]}. Every method answers 308 Permanent Redirect to the same
 * path and query under {@code /settings/vfs-connections}, which keeps the method and the body when a client follows it.
 * The request body of the old API still reads: {@code bucket} for {@code container}, and {@code roles}, {@code users}
 * and {@code allowOutput} for {@code shares} (the answers are in the new shape). Nothing is handled here, so the
 * redirect carries no secret and does no work as the caller.
 */
@Path( "/data-access/api/v2/settings/cloud-connections" )
public class CloudConnectionsRedirect {
  static final String OLD = "/settings/cloud-connections";
  static final String NEW = "/settings/vfs-connections";

  @Context
  private UriInfo uri;

  @GET
  public Response get() {
    return redirect( "" );
  }

  @GET
  @Path( "{rest: .+}" )
  public Response get( @PathParam( "rest" ) String rest ) {
    return redirect( rest );
  }

  @POST
  public Response post() {
    return redirect( "" );
  }

  @POST
  @Path( "{rest: .+}" )
  public Response post( @PathParam( "rest" ) String rest ) {
    return redirect( rest );
  }

  @PUT
  @Path( "{rest: .+}" )
  public Response put( @PathParam( "rest" ) String rest ) {
    return redirect( rest );
  }

  @DELETE
  @Path( "{rest: .+}" )
  public Response delete( @PathParam( "rest" ) String rest ) {
    return redirect( rest );
  }

  @HEAD
  @Path( "{rest: .*}" )
  public Response head( @PathParam( "rest" ) String rest ) {
    return redirect( rest );
  }

  @OPTIONS
  @Path( "{rest: .*}" )
  public Response options( @PathParam( "rest" ) String rest ) {
    return redirect( rest );
  }

  private Response redirect( String rest ) {
    return Response.status( 308 ).location( target( uri.getRequestUri() ) ).build();
  }

  /** The same address with the old path replaced by the new one; the host, the rest of the path and the query stay. */
  static URI target( URI requested ) {
    String path = requested.getRawPath();
    int at = path.indexOf( OLD );
    if ( at < 0 ) {
      throw new IllegalArgumentException( "not the old connections path" );
    }
    String moved = path.substring( 0, at ) + NEW + path.substring( at + OLD.length() );
    StringBuilder b = new StringBuilder();
    if ( requested.getScheme() != null ) {
      b.append( requested.getScheme() ).append( "://" ).append( requested.getRawAuthority() );
    }
    b.append( moved );
    if ( requested.getRawQuery() != null ) {
      b.append( '?' ).append( requested.getRawQuery() );
    }
    return URI.create( b.toString() );
  }
}
