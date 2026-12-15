/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/



package org.pentaho.platform.dataaccess.datasource.api.resources;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.pentaho.platform.plugin.services.importer.PlatformImportException;

/**
 * The answers of the legacy import endpoints (metadata/import, mondrian/putSchema). Their result is an import code, not
 * an HTTP status: {@link #SUCCESS}, or one of {@link PlatformImportException}'s. The code goes in the body; sent as the
 * status, it makes the status line malformed ("HTTP/1.1 3") and strict clients reject the answer (CWBA-338).
 */
public final class ImportResponse {

  public static final int SUCCESS = 3;

  private ImportResponse() {
  }

  /** The matching HTTP status, with the import code as the body. */
  public static Response of( int importCode ) {
    return Response.status( status( importCode ) ).entity( String.valueOf( importCode ) ).type( MediaType.TEXT_PLAIN )
      .build();
  }

  /** The code the form-post variants (metadata/postimport) put in their body, from the answer to the PUT. */
  public static String code( Response response ) {
    Object entity = response.getEntity();
    if ( entity instanceof String && ( (String) entity ).matches( "\\d{1,2}" ) ) {
      return (String) entity;
    }
    // a name with prohibited symbols is answered with a message for the user instead of its code
    return String.valueOf( response.getStatus() == Response.Status.BAD_REQUEST.getStatusCode()
      ? PlatformImportException.PUBLISH_PROHIBITED_SYMBOLS_ERROR : response.getStatus() );
  }

  private static Response.Status status( int importCode ) {
    switch ( importCode ) {
      case SUCCESS:
        return Response.Status.OK;
      case PlatformImportException.PUBLISH_USERNAME_PASSWORD_FAIL:
        return Response.Status.FORBIDDEN;
      case PlatformImportException.PUBLISH_XMLA_CATALOG_EXISTS:
      case PlatformImportException.PUBLISH_SCHEMA_EXISTS_ERROR:
      case PlatformImportException.PUBLISH_CONTENT_EXISTS_ERROR:
        return Response.Status.CONFLICT;
      case PlatformImportException.PUBLISH_PROHIBITED_SYMBOLS_ERROR:
      case PlatformImportException.PUBLISH_NAME_ERROR:
        return Response.Status.BAD_REQUEST;
      default:
        return Response.Status.INTERNAL_SERVER_ERROR;
    }
  }
}
