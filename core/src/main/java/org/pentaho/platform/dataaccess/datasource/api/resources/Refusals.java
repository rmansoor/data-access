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

package org.pentaho.platform.dataaccess.datasource.api.resources;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.dataaccess.datasource.wizard.service.ConnectionServiceException;

/**
 * Requests the caller isn't allowed to make (CWBA-826): a 403 with one plain sentence, not a server error page. The
 * sentence names no path, role or permission, and says nothing about whether the thing asked for exists.
 */
public final class Refusals {

  /** What a refused caller reads. */
  public static final String MESSAGE = "You don't have permission to do this. Ask an administrator if you need it.";

  private Refusals() {
  }

  /** Whether this is the services' "the caller may not do this": an access exception, or a service answer of 403. */
  public static boolean refused( Throwable t ) {
    if ( t instanceof PentahoAccessControlException ) {
      return true;
    }
    return t instanceof ConnectionServiceException
      && ( (ConnectionServiceException) t ).getStatusCode() == HttpServletResponse.SC_FORBIDDEN;
  }

  /** 403 with {@link #MESSAGE}, as plain text. */
  public static Response forbidden() {
    return Response.status( Response.Status.FORBIDDEN ).entity( MESSAGE ).type( MediaType.TEXT_PLAIN ).build();
  }
}
