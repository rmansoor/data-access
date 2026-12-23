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
import jakarta.servlet.http.HttpSessionBindingListener;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;

import java.io.Serializable;
import java.security.SecureRandom;

/**
 * CWBA-828: which HTTP session a request belongs to, for the dataset editor's draft tables. Each session gets a random
 * key of its own, kept in the session (not derived from its id, which changes at sign-in); when the session ends, its
 * draft tables are dropped. A call without a session, or with a bearer token, has none, and gets no draft table.
 */
final class DraftSessions {

  static final String ATTRIBUTE = DraftSessions.class.getName() + ".key";
  private static final SecureRandom RANDOM = new SecureRandom();

  private DraftSessions() {
  }

  /** The request's session key, made on first use; null without a session or with a bearer token. */
  static String of( HttpServletRequest request ) {
    if ( request == null ) {
      return null;
    }
    String auth = request.getHeader( "Authorization" );
    if ( auth != null && auth.regionMatches( true, 0, "Bearer ", 0, 7 ) ) {
      return null;
    }
    HttpSession session;
    try {
      session = request.getSession( false );
    } catch ( IllegalStateException e ) {
      return null;
    }
    if ( session == null ) {
      return null;
    }
    synchronized ( DraftSessions.class ) {
      Object held = session.getAttribute( ATTRIBUTE );
      if ( held instanceof Ender ) {
        return ( (Ender) held ).key;
      }
      byte[] b = new byte[ 16 ];
      RANDOM.nextBytes( b );
      StringBuilder key = new StringBuilder();
      for ( byte x : b ) {
        key.append( String.format( "%02x", x & 0xff ) );
      }
      Ender ender = new Ender( key.toString() );
      session.setAttribute( ATTRIBUTE, ender );
      return ender.key;
    }
  }

  /** Drops the session's draft tables when the session ends (sign-out, timeout) or the key is removed. */
  static final class Ender implements HttpSessionBindingListener, Serializable {
    private static final long serialVersionUID = 1L;
    final String key;

    Ender( String key ) {
      this.key = key;
    }

    @Override
    public void valueUnbound( HttpSessionBindingEvent event ) {
      DatasetService.sessionEnded( key );
    }
  }
}
