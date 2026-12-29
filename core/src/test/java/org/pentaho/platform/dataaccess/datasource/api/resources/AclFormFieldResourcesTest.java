/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.api.resources;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;
import org.pentaho.platform.dataaccess.datasource.api.AnalysisService;
import org.pentaho.platform.dataaccess.datasource.api.DataSourceWizardService;
import org.pentaho.platform.dataaccess.datasource.api.MetadataService;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The "acl" multipart field of the upload endpoints reaches the service as an access list (XML or JSON text), as
 * null when it is missing, and gives 400 when it can't be read.
 */
public class AclFormFieldResourcesTest {

  private static final String XML_ACL = "<repositoryFileAclDto><aces><permissions>4</permissions>"
    + "<recipient>suzy</recipient><recipientType>0</recipientType></aces>"
    + "<entriesInheriting>false</entriesInheriting><owner>admin</owner></repositoryFileAclDto>";
  private static final String JSON_ACL = "{\"aces\":[{\"permissions\":[4],\"recipient\":\"suzy\",\"recipientType\":0}],"
    + "\"entriesInheriting\":false,\"owner\":\"admin\"}";

  private static FormDataBodyPart part( String text ) {
    return new FormDataBodyPart( "acl", text, MediaType.TEXT_PLAIN_TYPE );
  }

  private static InputStream stream() {
    return new ByteArrayInputStream( new byte[ 0 ] );
  }

  private static void assertSuzy( RepositoryFileAclDto acl ) {
    assertEquals( "admin", acl.getOwner() );
    assertEquals( 1, acl.getAces().size() );
    assertEquals( "suzy", acl.getAces().get( 0 ).getRecipient() );
  }

  private static void assertBadRequest( Runnable call ) {
    try {
      call.run();
      fail( "expected 400" );
    } catch ( WebApplicationException e ) {
      assertEquals( 400, e.getResponse().getStatus() );
    }
  }

  // ---- AnalysisResource

  private static AnalysisResource analysis() {
    return new AnalysisResource() {
      @Override protected AnalysisService createAnalysisService() {
        return mock( AnalysisService.class );
      }
    };
  }

  private static RepositoryFileAclDto analysisAcl( AnalysisResource resource ) throws Exception {
    ArgumentCaptor<RepositoryFileAclDto> acl = ArgumentCaptor.forClass( RepositoryFileAclDto.class );
    verify( resource.service ).putMondrianSchema( any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), any(),
      acl.capture() );
    return acl.getValue();
  }

  @Test
  public void analysisPutSchema() throws Exception {
    AnalysisResource resource = analysis();
    assertEquals( 201, resource.putSchema( "c", stream(), null, null, "ds", true, false, null, part( XML_ACL ) )
      .getStatus() );
    assertSuzy( analysisAcl( resource ) );

    resource = analysis();
    resource.putSchema( "c", stream(), null, null, "ds", true, false, null, null );
    assertNull( analysisAcl( resource ) );

    AnalysisResource bad = analysis();
    assertBadRequest( () -> {
      try {
        bad.putSchema( "c", stream(), null, null, "ds", true, false, null, part( "x" ) );
      } catch ( WebApplicationException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( e );
      }
    } );
  }

  @Test
  public void analysisImportAndPutMondrianSchema() throws Exception {
    AnalysisResource resource = analysis();
    assertEquals( 200, resource.importMondrianSchema( stream(), null, "c", null, "ds", "true", "false", null,
      part( JSON_ACL ) ).getStatus() );
    assertSuzy( analysisAcl( resource ) );

    resource = analysis();
    resource.putMondrianSchema( stream(), null, "c", null, "ds", "true", "false", null, part( XML_ACL ) );
    assertSuzy( analysisAcl( resource ) );

    AnalysisResource bad = analysis();
    assertBadRequest( () -> {
      try {
        bad.putMondrianSchema( stream(), null, "c", null, "ds", "true", "false", null, part( "{oops" ) );
      } catch ( WebApplicationException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( e );
      }
    } );
    verifyNoInteractions( bad.service );
  }

  // ---- DataSourceWizardResource

  private static DataSourceWizardResource dsw() {
    return new DataSourceWizardResource() {
      @Override protected DataSourceWizardService createDataSourceWizardService() {
        return mock( DataSourceWizardService.class );
      }
    };
  }

  @Test
  public void dswPublish() throws Exception {
    DataSourceWizardResource resource = dsw();
    resource.publishDsw( "d", stream(), false, false, part( JSON_ACL ) );
    ArgumentCaptor<RepositoryFileAclDto> acl = ArgumentCaptor.forClass( RepositoryFileAclDto.class );
    verify( resource.service ).publishDsw( anyString(), any(), anyBoolean(), anyBoolean(), acl.capture() );
    assertSuzy( acl.getValue() );

    resource = dsw();
    resource.publishDsw( "d", stream(), false, false, null );
    verify( resource.service ).publishDsw( anyString(), any(), anyBoolean(), anyBoolean(), isNull() );

    DataSourceWizardResource bad = dsw();
    assertBadRequest( () -> bad.publishDsw( "d", stream(), false, false, part( "<broken" ) ) );
    verifyNoInteractions( bad.service );
  }

  // ---- MetadataResource

  private static MetadataResource metadata() {
    return new MetadataResource() {
      @Override protected MetadataService createMetadataService() {
        return mock( MetadataService.class );
      }
    };
  }

  private static RepositoryFileAclDto metadataAcl( MetadataResource resource ) throws Exception {
    ArgumentCaptor<RepositoryFileAclDto> acl = ArgumentCaptor.forClass( RepositoryFileAclDto.class );
    verify( resource.service ).importMetadataDatasource( any(), any(), any(), anyBoolean(), any(), any(),
      acl.capture() );
    return acl.getValue();
  }

  @Test
  public void metadataImportEndpoints() throws Exception {
    MetadataResource resource = metadata();
    assertEquals( 201, resource.importMetadata( "d", stream(), null, true, null, null, part( XML_ACL ) ).getStatus() );
    assertSuzy( metadataAcl( resource ) );

    resource = metadata();
    resource.importMetadataDatasourceLegacy( "d", stream(), null, "true", null, null, part( JSON_ACL ) );
    assertSuzy( metadataAcl( resource ) );

    resource = metadata();
    resource.doImportMetadataDatasource( "d", stream(), null, "true", null, null, part( XML_ACL ) );
    assertSuzy( metadataAcl( resource ) );

    resource = metadata();
    resource.importMetadataDatasource( "d", stream(), null, "true", null, null, null );
    assertNull( metadataAcl( resource ) );

    MetadataResource bad = metadata();
    assertBadRequest( () -> bad.importMetadata( "d", stream(), null, true, null, null, part( "acl?" ) ) );
    assertBadRequest( () -> bad.doImportMetadataDatasource( "d", stream(), null, "true", null, null, part( "{" ) ) );
    verifyNoInteractions( bad.service );
  }
}
