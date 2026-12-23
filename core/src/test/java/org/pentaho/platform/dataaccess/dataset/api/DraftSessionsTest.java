/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.service.DraftTables;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CWBA-828: which session a request's draft table belongs to. */
public class DraftSessionsTest {

  @Test
  public void aBrowserSessionKeepsOneRandomKey() {
    HttpSession session = session( new HashMap<>() );
    HttpServletRequest r = request( session, null );
    String key = DraftSessions.of( r );
    assertNotNull( key );
    assertEquals( 32, key.length() );
    assertEquals( key, DraftSessions.of( r ) );
    assertNotEquals( key, DraftSessions.of( request( session( new HashMap<>() ), null ) ) );
  }

  @Test
  public void tokenCallsAndCallsWithoutASessionHaveNone() {
    assertNull( DraftSessions.of( request( session( new HashMap<>() ), "Bearer abc" ) ) );
    assertNull( DraftSessions.of( request( session( new HashMap<>() ), "bearer abc" ) ) );
    assertNull( DraftSessions.of( request( null, null ) ) );
    assertNull( DraftSessions.of( null ) );
  }

  @Test
  public void theSessionEndingDropsItsTables() {
    Map<String, Object> attributes = new HashMap<>();
    String key = DraftSessions.of( request( session( attributes ), null ) );
    AtomicBoolean dropped = new AtomicBoolean();
    DraftTables.shared().put( new DraftTables.Key( "sales", "suzy", key ),
      new DraftTables.Entry( "Staging", "dsp_0123456789ab", "f", List.of(), 1, false, () -> dropped.set( true ) ) );
    DraftSessions.Ender ender = (DraftSessions.Ender) attributes.get( DraftSessions.ATTRIBUTE );
    ender.valueUnbound( mock( HttpSessionBindingEvent.class ) );
    assertTrue( dropped.get() );
    DraftTables.shared().clear();
  }

  private static HttpSession session( Map<String, Object> attributes ) {
    HttpSession s = mock( HttpSession.class );
    when( s.getAttribute( anyString() ) ).thenAnswer( a -> attributes.get( a.getArgument( 0 ) ) );
    doAnswer( a -> attributes.put( a.getArgument( 0 ), a.getArgument( 1 ) ) ).when( s ).setAttribute( anyString(), any() );
    return s;
  }

  private static HttpServletRequest request( HttpSession session, String authorization ) {
    HttpServletRequest r = mock( HttpServletRequest.class );
    when( r.getSession( false ) ).thenReturn( session );
    when( r.getHeader( "Authorization" ) ).thenReturn( authorization );
    return r;
  }
}
