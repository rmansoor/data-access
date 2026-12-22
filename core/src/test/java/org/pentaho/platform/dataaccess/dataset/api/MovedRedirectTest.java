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

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * CWBA-573: the addresses that moved to the helix-cloud-storage plugin answer 308 (method and body kept by a client
 * that follows it) with the plugin's address, for every method, path below and query:
 * <ul>
 *   <li>{@code /data-access/api/v2/settings/vfs-connections[/...]} to {@code /helix-cloud-storage/api/v1/connections[/...]}</li>
 *   <li>{@code /data-access/api/v2/settings/cloud-connections[/...]} (CWBA-392's redirect) there too, in one step</li>
 *   <li>{@code /data-access/api/v2/cloud-output/targets[/...]} to {@code /helix-cloud-storage/api/v1/output/targets[/...]}</li>
 * </ul>
 */
public class MovedRedirectTest {

  private static final String VFS = "/data-access/api/v2/settings/vfs-connections";
  private static final String CLOUD = "/data-access/api/v2/settings/cloud-connections";
  private static final String OUTPUT = "/data-access/api/v2/cloud-output";
  private static final String CONNECTIONS = "/helix-cloud-storage/api/v1/connections";
  private static final String TARGETS = "/helix-cloud-storage/api/v1/output";

  private final HttpServletResponse servlet = mock( HttpServletResponse.class );

  /** Calls the method that serves {@code verb} on {@code rest} the way JAX-RS would: the wildcard method gets what follows the base. */
  private Response call( MovedRedirect r, String base, Class<? extends Annotation> verb, String rest, String query ) throws Exception {
    UriInfo uri = mock( UriInfo.class );
    when( uri.getRequestUri() ).thenReturn( URI.create( "https://helix.example.com/pentaho/plugin" + base + ( rest.isEmpty() ? "" : "/" + rest )
      + ( query == null ? "" : "?" + query ) ) );
    for ( Object[] field : new Object[][] { { "uri", uri }, { "servletResponse", servlet } } ) {
      java.lang.reflect.Field f = MovedRedirect.class.getDeclaredField( (String) field[ 0 ] );
      f.setAccessible( true );
      f.set( r, field[ 1 ] );
    }
    for ( Method m : MovedRedirect.class.getDeclaredMethods() ) {
      boolean wildcard = m.isAnnotationPresent( Path.class );
      if ( m.isAnnotationPresent( verb ) && wildcard == !rest.isEmpty() ) {
        return (Response) ( wildcard ? m.invoke( r, rest ) : m.invoke( r ) );
      }
    }
    throw new AssertionError( "no " + verb.getSimpleName() + " method for " + rest );
  }

  private void movesEverything( MovedRedirect r, String from, String to, Object[][] cases ) throws Exception {
    for ( Object[] c : cases ) {
      @SuppressWarnings( "unchecked" )
      Response response = call( r, from, (Class<? extends Annotation>) c[ 0 ], (String) c[ 1 ], (String) c[ 2 ] );
      String what = from + " " + ( (Class<?>) c[ 0 ] ).getSimpleName() + " " + c[ 1 ];
      assertEquals( what, 308, response.getStatus() );
      verify( servlet ).setHeader( "Location", "/pentaho/plugin" + to + ( ( (String) c[ 1 ] ).isEmpty() ? "" : "/" + c[ 1 ] )
        + ( c[ 2 ] == null ? "" : "?" + c[ 2 ] ) );
      verifyNoMoreInteractions( servlet );
      clearInvocations( servlet );
    }
  }

  /** Every request the connections API served, with the method it had. */
  private static final Object[][] CONNECTION_CALLS = { { GET.class, "", null }, { POST.class, "", null }, { GET.class, "types", null },
    { GET.class, "principals", "kind=roles&q=an%20a&limit=5" }, { GET.class, "6d1c1c5e-7a54", null }, { PUT.class, "6d1c1c5e-7a54", null },
    { DELETE.class, "6d1c1c5e-7a54", "confirm=true" }, { GET.class, "6d1c1c5e-7a54/usage", null }, { POST.class, "test", "id=abc" },
    { POST.class, "test", null }, { HEAD.class, "types", null }, { OPTIONS.class, "types", null }, { PUT.class, "", null },
    { DELETE.class, "", null } };

  @Test
  public void everyVfsConnectionsRequestMovesToThePluginsConnections() throws Exception {
    movesEverything( new VfsConnectionsRedirect(), VFS, CONNECTIONS, CONNECTION_CALLS );
  }

  @Test
  public void theFirstConnectionsAddressMovesThereInOneStep() throws Exception {
    movesEverything( new CloudConnectionsRedirect(), CLOUD, CONNECTIONS, CONNECTION_CALLS );
  }

  @Test
  public void everyCloudOutputRequestMovesToThePluginsOutputTargets() throws Exception {
    movesEverything( new CloudOutputRedirect(), OUTPUT, TARGETS, new Object[][] { { GET.class, "targets", null },
      { GET.class, "targets", "owner=suzy" }, { GET.class, "targets/6d1c%20x/folders", "folder=reports%2Fdaily&owner=pat" },
      { POST.class, "targets", null }, { PUT.class, "targets/x", null }, { DELETE.class, "targets/x", "a=1" }, { HEAD.class, "targets", null },
      { OPTIONS.class, "targets/x/folders", null } } );
  }

  @Test
  public void eachRedirectServesItsOldAddress() {
    assertEquals( VFS, VfsConnectionsRedirect.class.getAnnotation( Path.class ).value() );
    assertEquals( CLOUD, CloudConnectionsRedirect.class.getAnnotation( Path.class ).value() );
    assertEquals( OUTPUT, CloudOutputRedirect.class.getAnnotation( Path.class ).value() );
  }

  @Test
  public void aRedirectCarriesNothingButTheAddress() throws Exception {
    Response r = call( new VfsConnectionsRedirect(), VFS, POST.class, "", null );
    assertNull( r.getEntity() );
    assertEquals( Set.of(), new HashSet<>( r.getHeaders().keySet() ) );
    verify( servlet ).setHeader( "Location", "/pentaho/plugin" + CONNECTIONS );
    verifyNoMoreInteractions( servlet );
  }

  @Test
  public void theTargetKeepsTheServersOwnContextPathAndTheQuery() {
    for ( String context : List.of( "/pentaho", "/helix", "/a/b", "" ) ) {
      assertEquals( URI.create( context + "/plugin" + CONNECTIONS + "/a/usage?x=1&y=%20" ), MovedRedirect.target( URI.create(
        "https://helix.example.com:8443" + context + "/plugin" + VFS + "/a/usage?x=1&y=%20" ), VFS, CONNECTIONS ) );
      assertEquals( URI.create( context + "/plugin" + TARGETS + "/targets/x/folders?folder=a%2Fb" ), MovedRedirect.target( URI.create(
        context + "/plugin" + OUTPUT + "/targets/x/folders?folder=a%2Fb" ), OUTPUT, TARGETS ) );
    }
  }

  @Test
  public void onlyTheWholeOldAddressIsReplaced() {
    assertThrows( IllegalArgumentException.class, () -> MovedRedirect.target( URI.create( "/pentaho/plugin" + VFS + "-x" ), VFS, CONNECTIONS ) );
    assertEquals( URI.create( "/pentaho/plugin" + CONNECTIONS ), MovedRedirect.target( URI.create( "/pentaho/plugin" + VFS ), VFS, CONNECTIONS ) );
  }

  @Test
  public void aPathThatStartsWithTwoSlashesNamesNoOtherHost() {
    for ( String slashes : new String[] { "//", "///" } ) {
      URI target = MovedRedirect.target( URI.create( "https://helix.example.com" + slashes + "evil.example" + VFS ), VFS, CONNECTIONS );
      assertEquals( "/evil.example" + CONNECTIONS, target.toString() );
      assertNull( target.getRawAuthority() );
    }
  }

  @Test
  @SuppressWarnings( "unchecked" )
  public void everyVerbIsCoveredAtTheRootAndBelow() {
    Set<String> served = new HashSet<>();
    for ( Method m : MovedRedirect.class.getDeclaredMethods() ) {
      for ( Class<?> verb : new Class<?>[] { GET.class, POST.class, PUT.class, DELETE.class, HEAD.class, OPTIONS.class } ) {
        if ( m.isAnnotationPresent( (Class<? extends Annotation>) verb ) ) {
          served.add( verb.getSimpleName() + ( m.isAnnotationPresent( Path.class ) ? " below" : " root" ) );
        }
      }
    }
    for ( String needed : new String[] { "GET root", "POST root", "PUT root", "DELETE root", "GET below", "POST below", "PUT below",
      "DELETE below", "HEAD below", "OPTIONS below" } ) {
      assertTrue( needed + " in " + served, served.contains( needed ) );
    }
  }
}
