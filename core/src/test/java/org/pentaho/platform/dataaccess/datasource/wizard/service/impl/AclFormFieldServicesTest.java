/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.wizard.service.impl;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;
import org.pentaho.platform.dataaccess.datasource.api.AnalysisService;
import org.pentaho.platform.dataaccess.datasource.api.resources.MetadataResource;

import java.io.ByteArrayInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The "acl" multipart field of the older /putSchema, /postAnalysis, /postimport and /import endpoints.
 */
public class AclFormFieldServicesTest {

  private static final String JSON_ACL = "{\"aces\":{\"permissions\":4,\"recipient\":\"suzy\",\"recipientType\":0},"
    + "\"owner\":\"admin\"}";

  private static FormDataBodyPart part( String text ) {
    return new FormDataBodyPart( "acl", text, MediaType.TEXT_PLAIN_TYPE );
  }

  private static RepositoryFileAclDto aclGiven( MockedConstruction<AnalysisService> services ) throws Exception {
    ArgumentCaptor<RepositoryFileAclDto> acl = ArgumentCaptor.forClass( RepositoryFileAclDto.class );
    verify( services.constructed().get( 0 ) ).putMondrianSchema( any(), any(), any(), any(), any(), anyBoolean(),
      anyBoolean(), any(), acl.capture() );
    return acl.getValue();
  }

  @Test
  public void analysisPutAndPostSchema() throws Exception {
    AnalysisDatasourceService resource = new AnalysisDatasourceService();
    try ( MockedConstruction<AnalysisService> services = mockConstruction( AnalysisService.class ) ) {
      resource.putMondrianSchema( new ByteArrayInputStream( new byte[ 0 ] ), null, "c", null, "ds", "true", "false",
        null, part( JSON_ACL ) );
      RepositoryFileAclDto acl = aclGiven( services );
      assertEquals( "admin", acl.getOwner() );
      assertEquals( "suzy", acl.getAces().get( 0 ).getRecipient() );
    }
    try ( MockedConstruction<AnalysisService> services = mockConstruction( AnalysisService.class ) ) {
      Response response = resource.postMondrainSchema( new ByteArrayInputStream( new byte[ 0 ] ), null, "c", null, "ds",
        "true", "false", null, null );
      assertEquals( 200, response.getStatus() );
      assertNull( aclGiven( services ) );
    }
    try ( MockedConstruction<AnalysisService> services = mockConstruction( AnalysisService.class ) ) {
      resource.postMondrainSchema( new ByteArrayInputStream( new byte[ 0 ] ), null, "c", null, "ds", "true", "false",
        null, part( "<acl" ) );
      fail( "expected 400" );
    } catch ( WebApplicationException e ) {
      assertEquals( 400, e.getResponse().getStatus() );
    }
  }

  @Test
  public void metadataImportPassesTheFieldOn() throws Exception {
    MetadataDatasourceService resource = new MetadataDatasourceService();
    FormDataBodyPart acl = part( JSON_ACL );
    try ( MockedConstruction<MetadataResource> resources = mockConstruction( MetadataResource.class,
      ( mock, context ) -> when( mock.importMetadataDatasourceLegacy( any(), any(), any(), any(), any(), any(), any() ) )
        .thenReturn( Response.ok().build() ) ) ) {
      resource.importMetadataDatasource( "d", null, null, "true", null, null, acl );
      resource.importMetadataDatasourceWithPost( "d", null, null, "true", null, null, acl );
      assertEquals( 2, resources.constructed().size() );
      for ( MetadataResource constructed : resources.constructed() ) {
        ArgumentCaptor<FormDataBodyPart> given = ArgumentCaptor.forClass( FormDataBodyPart.class );
        verify( constructed ).importMetadataDatasourceLegacy( eq( "d" ), any(), any(), eq( "true" ), any(), any(),
          given.capture() );
        assertSame( acl, given.getValue() );
      }
    }
  }
}
