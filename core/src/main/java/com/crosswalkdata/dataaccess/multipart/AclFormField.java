/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.multipart;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;

/**
 * The optional "acl" field of the data-source upload forms.
 */
public final class AclFormField {

  public static final String NAME = "acl";

  private AclFormField() {
  }

  /**
   * @return the access list the field holds, or null when the field is missing or empty
   * @throws WebApplicationException with status 400 when the field can't be read
   */
  public static RepositoryFileAclDto read( FormDataBodyPart part ) {
    try {
      return ConvertMultipartDataToJavaObject.jsonMultipartDataToJava( part, RepositoryFileAclDto.class );
    } catch ( IllegalArgumentException e ) {
      throw new WebApplicationException( e, Response.status( Response.Status.BAD_REQUEST )
        .entity( "The \"acl\" field is not a valid access list (XML or JSON)." )
        .type( MediaType.TEXT_PLAIN ).build() );
    }
  }
}
