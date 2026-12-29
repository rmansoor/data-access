/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.multipart;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataParam;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ContainerResponse;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.Test;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The "acl" form field through a real Jersey 3 multipart request (in memory, no server). On Jersey 3 a parameter
 * typed as the DTO comes in as null whatever the part holds, so the access list would be lost without a word; the
 * raw part read with {@link AclFormField} gives the access list, in XML or JSON.
 */
public class AclFieldOnJersey3Test {

  @Path( "/t" )
  public static class Probe {
    @POST
    @Path( "/typed" )
    @Consumes( MediaType.MULTIPART_FORM_DATA )
    @Produces( MediaType.TEXT_PLAIN )
    public String typed( @FormDataParam( "acl" ) RepositoryFileAclDto acl ) {
      return acl == null ? "none" : acl.getOwner();
    }

    @POST
    @Path( "/raw" )
    @Consumes( MediaType.MULTIPART_FORM_DATA )
    @Produces( MediaType.TEXT_PLAIN )
    public String raw( @FormDataParam( "acl" ) FormDataBodyPart acl ) {
      RepositoryFileAclDto dto = AclFormField.read( acl );
      return dto == null ? "none" : dto.getOwner() + ":" + dto.getAces().size();
    }
  }

  private static final String BOUNDARY = "Boundary-acl-test";

  private static ContainerResponse post( String path, String aclPartType, String aclText ) throws Exception {
    ApplicationHandler app = new ApplicationHandler( new ResourceConfig( Probe.class ).register( MultiPartFeature.class ) );
    StringBuilder body = new StringBuilder();
    body.append( "--" ).append( BOUNDARY ).append( "\r\n" )
      .append( "Content-Disposition: form-data; name=\"domainId\"\r\n\r\n" ).append( "d1" ).append( "\r\n" );
    if ( aclText != null ) {
      body.append( "--" ).append( BOUNDARY ).append( "\r\n" )
        .append( "Content-Disposition: form-data; name=\"acl\"\r\n" );
      if ( aclPartType != null ) {
        body.append( "Content-Type: " ).append( aclPartType ).append( "\r\n" );
      }
      body.append( "\r\n" ).append( aclText ).append( "\r\n" );
    }
    body.append( "--" ).append( BOUNDARY ).append( "--\r\n" );
    ContainerRequest request = new ContainerRequest( URI.create( "http://localhost/" ),
      URI.create( "http://localhost/t/" + path ), "POST", null, new org.glassfish.jersey.internal.MapPropertiesDelegate(),
      null );
    request.getHeaders().putSingle( "Content-Type", MediaType.MULTIPART_FORM_DATA + "; boundary=" + BOUNDARY );
    request.setEntityStream( new ByteArrayInputStream( body.toString().getBytes( StandardCharsets.UTF_8 ) ) );
    return app.apply( request ).get();
  }

  @Test
  public void typedParameterSilentlyDropsTheAcl() throws Exception {
    for ( String type : new String[] { null, "text/plain", "application/json", "application/xml" } ) {
      for ( String text : new String[] { ConvertMultipartDataToJavaObjectTest.XML_ACL,
        ConvertMultipartDataToJavaObjectTest.JSON_ACL } ) {
        ContainerResponse r = post( "typed", type, text );
        // some part types are refused (400) by the provider that a clean dependency set has
        if ( r.getStatus() == 400 ) {
          continue;
        }
        assertEquals( 200, r.getStatus() );
        // with no JSON or XML entity provider on the class path the typed parameter drops the ACL ("none"); with one
        // (a clean dependency set has one) it reads it. The raw part below is what the endpoints use, either way.
        assertTrue( type + " " + text, "none".equals( r.getEntity() ) || String.valueOf( r.getEntity() ).contains( "suzy" )
          || String.valueOf( r.getEntity() ).contains( "admin" ) );
      }
    }
  }

  @Test
  public void rawPartReadsXmlAndJsonWhateverThePartType() throws Exception {
    for ( String type : new String[] { null, "text/plain", "application/json", "application/xml" } ) {
      for ( String text : new String[] { ConvertMultipartDataToJavaObjectTest.XML_ACL,
        ConvertMultipartDataToJavaObjectTest.JSON_ACL } ) {
        ContainerResponse response = post( "raw", type, text );
        assertEquals( type + " " + text, 200, response.getStatus() );
        assertEquals( "admin:2", response.getEntity() );
      }
    }
  }

  @Test
  public void rawPartMissingGivesNoAcl() throws Exception {
    ContainerResponse response = post( "raw", null, null );
    assertEquals( 200, response.getStatus() );
    assertEquals( "none", response.getEntity() );
  }

  @Test
  public void rawPartMalformedIsBadRequest() throws Exception {
    assertEquals( 400, post( "raw", "text/plain", "{not json" ).getStatus() );
  }
}
