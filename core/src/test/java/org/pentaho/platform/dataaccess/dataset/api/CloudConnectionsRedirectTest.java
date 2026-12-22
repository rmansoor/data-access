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
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import org.junit.Test;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CWBA-392: the old address of the connections' API, {@code /settings/cloud-connections}, redirects with 308 (method and
 * body kept by a client that follows it) to {@code /settings/vfs-connections}, for every method, path and query.
 */
public class CloudConnectionsRedirectTest {

  private static final String OLD = "/data-access/api/v2/settings/cloud-connections";
  private static final String NEW = "/data-access/api/v2/settings/vfs-connections";

  /** Calls the method that serves {@code verb} on {@code path} the way JAX-RS would: the wildcard method gets what follows the base. */
  private final HttpServletResponse servlet = mock( HttpServletResponse.class );

  private Response call( Class<? extends java.lang.annotation.Annotation> verb, String rest, String query ) throws Exception {
    CloudConnectionsRedirect r = new CloudConnectionsRedirect();
    UriInfo uri = mock( UriInfo.class );
    when( uri.getRequestUri() ).thenReturn( URI.create( "https://helix.example.com" + OLD + ( rest.isEmpty() ? "" : "/" + rest )
      + ( query == null ? "" : "?" + query ) ) );
    for ( Object[] field : new Object[][] { { "uri", uri }, { "servletResponse", servlet } } ) {
      java.lang.reflect.Field f = CloudConnectionsRedirect.class.getDeclaredField( (String) field[ 0 ] );
      f.setAccessible( true );
      f.set( r, field[ 1 ] );
    }
    for ( Method m : CloudConnectionsRedirect.class.getDeclaredMethods() ) {
      boolean wildcard = m.isAnnotationPresent( Path.class );
      if ( m.isAnnotationPresent( verb ) && wildcard == !rest.isEmpty() ) {
        return (Response) ( wildcard ? m.invoke( r, rest ) : m.invoke( r ) );
      }
    }
    throw new AssertionError( "no " + verb.getSimpleName() + " method for " + rest );
  }

  @Test
  public void everyMethodAndPathMovesToTheNewAddress() throws Exception {
    Object[][] cases = { { GET.class, "", null }, { POST.class, "", null }, { GET.class, "types", null },
      { GET.class, "principals", "kind=roles&q=an%20a&limit=5" }, { GET.class, "6d1c1c5e-7a54", null }, { PUT.class, "6d1c1c5e-7a54", null },
      { DELETE.class, "6d1c1c5e-7a54", "confirm=true" }, { GET.class, "6d1c1c5e-7a54/usage", null }, { POST.class, "test", "id=abc" },
      { HEAD.class, "types", null }, { OPTIONS.class, "types", null } };
    for ( Object[] c : cases ) {
      @SuppressWarnings( "unchecked" )
      Response r = call( (Class<? extends java.lang.annotation.Annotation>) c[ 0 ], (String) c[ 1 ], (String) c[ 2 ] );
      String what = c[ 0 ] + " " + c[ 1 ];
      assertEquals( what, 308, r.getStatus() );
      org.mockito.Mockito.verify( servlet ).setHeader( "Location", NEW + ( ( (String) c[ 1 ] ).isEmpty() ? "" : "/" + c[ 1 ] )
        + ( c[ 2 ] == null ? "" : "?" + c[ 2 ] ) );
      org.mockito.Mockito.clearInvocations( servlet );
    }
  }

  @Test
  public void aRedirectCarriesNothingButTheAddress() throws Exception {
    Response r = call( POST.class, "", null );
    assertNull( r.getEntity() );
    assertEquals( Set.of(), new HashSet<>( r.getHeaders().keySet() ) );
    org.mockito.Mockito.verify( servlet ).setHeader( "Location", NEW );
    org.mockito.Mockito.verifyNoMoreInteractions( servlet );
  }

  @Test
  public void theTargetIsRelativeAndKeepsTheRestOfThePathAndTheQuery() {
    assertEquals( URI.create( "/pentaho/plugin/data-access/api/v2/settings/vfs-connections/a/usage?x=1&y=%20" ),
      CloudConnectionsRedirect.target( URI.create(
        "https://helix.example.com:8443/pentaho/plugin/data-access/api/v2/settings/cloud-connections/a/usage?x=1&y=%20" ) ) );
    assertEquals( URI.create( "/plugin/data-access/api/v2/settings/vfs-connections" ),
      CloudConnectionsRedirect.target( URI.create( "/plugin/data-access/api/v2/settings/cloud-connections" ) ) );
  }

  @Test
  public void aPathThatStartsWithTwoSlashesNamesNoOtherHost() {
    for ( String slashes : new String[] { "//", "///" } ) {
      URI target = CloudConnectionsRedirect.target( URI.create( "https://helix.example.com" + slashes + "evil.example" + OLD ) );
      assertEquals( "/evil.example" + NEW, target.toString() );
      assertNull( target.getRawAuthority() );
    }
  }

  @Test
  public void everyVerbTheOldApiHadIsCoveredAtTheRootAndBelow() {
    Set<String> served = new HashSet<>();
    for ( Method m : CloudConnectionsRedirect.class.getDeclaredMethods() ) {
      for ( Class<?> verb : new Class<?>[] { GET.class, POST.class, PUT.class, DELETE.class, HEAD.class, OPTIONS.class } ) {
        if ( m.isAnnotationPresent( (Class<? extends java.lang.annotation.Annotation>) verb ) ) {
          served.add( verb.getSimpleName() + ( m.isAnnotationPresent( Path.class ) ? " below" : " root" ) );
        }
      }
    }
    for ( String needed : new String[] { "GET root", "POST root", "GET below", "POST below", "PUT below", "DELETE below" } ) {
      assertTrue( needed + " in " + served, served.contains( needed ) );
    }
  }

  @Test
  public void theNewPathIsTheOneTheResourceServesAndTheOldOneIsTheRedirects() {
    assertEquals( NEW, VfsConnectionsResource.class.getAnnotation( Path.class ).value() );
    assertEquals( OLD, CloudConnectionsRedirect.class.getAnnotation( Path.class ).value() );
  }
}
