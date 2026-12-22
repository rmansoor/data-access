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

import jakarta.servlet.http.HttpServletResponse;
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
 * An address that moved: every method, at the old address and below it, answers 308 Permanent Redirect to the same
 * rest of the path and query under the new address, which keeps the method and the body when a client follows it.
 * Nothing is handled here, so a redirect carries no secret and does no work as the caller. Each subclass names its
 * old address ({@code @Path}) and the new one.
 * <p>
 * The {@code Location} is relative (CWBA-422) and made from the request's own path: what comes before the old address
 * (the server's context path, such as {@code /pentaho}, and {@code /plugin}) is kept, so it is never a hard-coded
 * context. Behind a proxy that ends TLS the server sees http and its own host name, and an absolute address would send
 * the client there.
 */
public abstract class MovedRedirect {
  private final String from;
  private final String to;

  @Context
  private UriInfo uri;
  @Context
  private HttpServletResponse servletResponse;

  /**
   * @param from the old address after the servlet's, as the subclass's {@code @Path}
   * @param to   the new address after the servlet's
   */
  protected MovedRedirect( String from, String to ) {
    this.from = from;
    this.to = to;
  }

  @GET
  public Response get() {
    return redirect();
  }

  @GET
  @Path( "{rest: .+}" )
  public Response get( @PathParam( "rest" ) String rest ) {
    return redirect();
  }

  @POST
  public Response post() {
    return redirect();
  }

  @POST
  @Path( "{rest: .+}" )
  public Response post( @PathParam( "rest" ) String rest ) {
    return redirect();
  }

  @PUT
  public Response put() {
    return redirect();
  }

  @PUT
  @Path( "{rest: .+}" )
  public Response put( @PathParam( "rest" ) String rest ) {
    return redirect();
  }

  @DELETE
  public Response delete() {
    return redirect();
  }

  @DELETE
  @Path( "{rest: .+}" )
  public Response delete( @PathParam( "rest" ) String rest ) {
    return redirect();
  }

  @HEAD
  @Path( "{rest: .*}" )
  public Response head( @PathParam( "rest" ) String rest ) {
    return redirect();
  }

  @OPTIONS
  @Path( "{rest: .*}" )
  public Response options( @PathParam( "rest" ) String rest ) {
    return redirect();
  }

  private Response redirect() {
    // Set on the servlet's response: JAX-RS makes a relative Location in its own response absolute again.
    servletResponse.setHeader( "Location", target( uri.getRequestUri(), from, to ).toString() );
    return Response.status( 308 ).build();
  }

  /**
   * The path and query of the same address, with the old address replaced by the new one; no scheme and no host. It
   * starts with exactly one "/": with two, a client would read what follows as another host.
   */
  static URI target( URI requested, String from, String to ) {
    String path = requested.getRawPath();
    int at = path.indexOf( from );
    while ( at >= 0 && !( path.length() == at + from.length() || path.charAt( at + from.length() ) == '/' ) ) {
      at = path.indexOf( from, at + 1 );
    }
    if ( at < 0 ) {
      throw new IllegalArgumentException( "not the old address " + from );
    }
    String moved = "/" + ( path.substring( 0, at ) + to + path.substring( at + from.length() ) ).replaceFirst( "^/+", "" );
    return URI.create( requested.getRawQuery() == null ? moved : moved + "?" + requested.getRawQuery() );
  }
}
