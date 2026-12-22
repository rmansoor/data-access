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

import jakarta.ws.rs.core.Application;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.servlet.ServletContainer;
import org.glassfish.jersey.test.DeploymentContext;
import org.glassfish.jersey.test.JerseyTest;
import org.glassfish.jersey.test.ServletDeploymentContext;
import org.glassfish.jersey.test.grizzly.GrizzlyWebTestContainerFactory;
import org.glassfish.jersey.test.spi.TestContainerFactory;
import org.junit.Test;
import org.springframework.context.support.GenericApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * CWBA-422, CWBA-573: what the moved addresses really send, over HTTP through Jersey's servlet, as on the server (the
 * redirect's methods are inherited, which Jersey serves too). Jersey makes a relative Location in a JAX-RS response
 * absolute, so only the header on the wire shows whether it is relative.
 */
public class MovedRedirectServletTest extends JerseyTest {

  private static final String PLUGIN = "/pentaho/plugin";
  private static final String CONNECTIONS = PLUGIN + "/helix-cloud-storage/api/v1/connections";

  @Override
  protected TestContainerFactory getTestContainerFactory() {
    return new GrizzlyWebTestContainerFactory();
  }

  @Override
  protected DeploymentContext configureDeployment() {
    forceSet( "jersey.config.test.container.port", "0" );
    GenericApplicationContext context = new GenericApplicationContext();
    context.refresh();
    Application app = new ResourceConfig().property( "contextConfig", context ).register( CloudConnectionsRedirect.class )
      .register( VfsConnectionsRedirect.class ).register( CloudOutputRedirect.class );
    return ServletDeploymentContext.forServlet( new ServletContainer( ResourceConfig.forApplication( app ) ) ).contextPath( "pentaho" )
      .servletPath( "plugin" ).build();
  }

  private HttpResponse<String> send( String method, String pathAndQuery, String body ) throws Exception {
    URI base = getBaseUri();
    HttpRequest request = HttpRequest.newBuilder( URI.create( "http://" + base.getHost() + ":" + base.getPort() + pathAndQuery ) )
      .header( "X-Forwarded-Proto", "https" ).header( "Content-Type", "application/json" )
      .method( method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString( body ) ).build();
    return HttpClient.newBuilder().followRedirects( HttpClient.Redirect.NEVER ).build().send( request, HttpResponse.BodyHandlers.ofString() );
  }

  @Test
  public void theLocationOnTheWireIsRelativeAndKeepsTheQuery() throws Exception {
    String[][] cases = { { "GET", "", null }, { "GET", "?a=b%20c&d=%C3%A9", null }, { "GET", "/principals?kind=roles&q=an%20a&limit=5", null },
      { "GET", "/a%20b/usage", null }, { "POST", "", "{\"name\":\"x\"}" }, { "POST", "/test?id=x", "{}" }, { "PUT", "/6d1c", "{}" },
      { "DELETE", "/6d1c?confirm=true", null }, { "HEAD", "/types", null } }; // OPTIONS below the root is answered by Jersey itself (200)
    for ( String old : new String[] { "/data-access/api/v2/settings/vfs-connections", "/data-access/api/v2/settings/cloud-connections" } ) {
      for ( String[] c : cases ) {
        expect( c[ 0 ], PLUGIN + old + c[ 1 ], c[ 2 ], CONNECTIONS + c[ 1 ] );
      }
    }
    String targets = PLUGIN + "/helix-cloud-storage/api/v1/output/targets";
    expect( "GET", PLUGIN + "/data-access/api/v2/cloud-output/targets", null, targets );
    expect( "GET", PLUGIN + "/data-access/api/v2/cloud-output/targets?owner=suzy", null, targets + "?owner=suzy" );
    expect( "GET", PLUGIN + "/data-access/api/v2/cloud-output/targets/abc/folders?folder=reports%2Fdaily&owner=pat", null,
      targets + "/abc/folders?folder=reports%2Fdaily&owner=pat" );
  }

  private void expect( String method, String pathAndQuery, String body, String location ) throws Exception {
    HttpResponse<String> r = send( method, pathAndQuery, body );
    String what = method + " " + pathAndQuery;
    assertEquals( what, 308, r.statusCode() );
    assertEquals( what, List.of( location ), r.headers().allValues( "Location" ) );
    assertEquals( what, "", r.body() );
  }
}
