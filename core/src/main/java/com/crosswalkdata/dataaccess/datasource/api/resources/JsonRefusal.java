/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.datasource.api.resources;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.Collections;

/**
 * Answers for requests that the repository refused, or that name something the caller cannot see. The body is a JSON
 * object with one member, {@code error}, whose value is the message; the message is escaped, because it can carry a
 * name that the user typed.
 */
public final class JsonRefusal {

  private static final ObjectMapper JSON = new ObjectMapper();

  private JsonRefusal() {
  }

  /** 403 with the message that says which permission is missing. */
  public static Response forbidden( String message ) {
    return answer( Response.Status.FORBIDDEN, message );
  }

  /** 404 with the message. */
  public static Response notFound( String message ) {
    return answer( Response.Status.NOT_FOUND, message );
  }

  /** 500 with the message. */
  public static Response failed( String message ) {
    return answer( Response.Status.INTERNAL_SERVER_ERROR, message );
  }

  private static Response answer( Response.Status status, String message ) {
    String text = message == null ? "" : message;
    String body;
    try {
      body = JSON.writeValueAsString( Collections.singletonMap( "error", text ) );
    } catch ( com.fasterxml.jackson.core.JsonProcessingException e ) {
      // a map of two strings does not fail to write
      throw new IllegalStateException( e );
    }
    return Response.status( status ).entity( body ).type( MediaType.APPLICATION_JSON ).build();
  }

  /**
   * The exception, or the first of its causes, of the given type; null when there is none. The chain is followed for a
   * limited number of steps so that a loop of causes ends.
   */
  public static <T extends Throwable> T find( Throwable t, Class<T> type ) {
    for ( int i = 0; t != null && i < 20; i++, t = t.getCause() ) {
      if ( type.isInstance( t ) ) {
        return type.cast( t );
      }
    }
    return null;
  }
}
