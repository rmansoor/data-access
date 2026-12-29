/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.multipart;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.junit.Test;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclAceDto;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ConvertMultipartDataToJavaObjectTest {

  static final String XML_ACL = "<repositoryFileAclDto>"
    + "<aces><modifiable>true</modifiable><permissions>0</permissions><permissions>1</permissions>"
    + "<recipient>suzy</recipient><recipientType>0</recipientType></aces>"
    + "<aces><modifiable>true</modifiable><permissions>4</permissions>"
    + "<recipient>Authenticated</recipient><recipientType>1</recipientType></aces>"
    + "<entriesInheriting>false</entriesInheriting><owner>admin</owner><ownerType>0</ownerType>"
    + "</repositoryFileAclDto>";

  static final String JSON_ACL = "{\"aces\":["
    + "{\"modifiable\":true,\"permissions\":[0,1],\"recipient\":\"suzy\",\"recipientType\":0},"
    + "{\"modifiable\":true,\"permissions\":[4],\"recipient\":\"Authenticated\",\"recipientType\":1}],"
    + "\"entriesInheriting\":false,\"owner\":\"admin\",\"ownerType\":0}";

  // a null type means a part built with no media type of its own
  private static FormDataBodyPart part( String text, MediaType type ) {
    if ( type == null ) {
      FormDataBodyPart untyped = new FormDataBodyPart();
      untyped.setName( "acl" );
      untyped.setEntity( text );
      return untyped;
    }
    return new FormDataBodyPart( "acl", text, type );
  }

  private static RepositoryFileAclDto read( String text, MediaType type ) {
    return ConvertMultipartDataToJavaObject.jsonMultipartDataToJava( part( text, type ), RepositoryFileAclDto.class );
  }

  static void assertSuzyAndAuthenticated( RepositoryFileAclDto acl ) {
    assertEquals( "admin", acl.getOwner() );
    assertFalse( acl.isEntriesInheriting() );
    assertEquals( 2, acl.getAces().size() );
    RepositoryFileAclAceDto suzy = acl.getAces().get( 0 );
    assertEquals( "suzy", suzy.getRecipient() );
    assertEquals( 0, suzy.getRecipientType() );
    assertEquals( Arrays.asList( 0, 1 ), suzy.getPermissions() );
    RepositoryFileAclAceDto role = acl.getAces().get( 1 );
    assertEquals( "Authenticated", role.getRecipient() );
    assertEquals( 1, role.getRecipientType() );
    assertEquals( Arrays.asList( 4 ), role.getPermissions() );
  }

  @Test
  public void nullPartGivesNull() {
    assertNull( ConvertMultipartDataToJavaObject.jsonMultipartDataToJava( null, RepositoryFileAclDto.class ) );
  }

  @Test
  public void emptyOrBlankTextGivesNull() {
    assertNull( read( "", MediaType.TEXT_PLAIN_TYPE ) );
    assertNull( read( "  \n\t ", MediaType.TEXT_PLAIN_TYPE ) );
  }

  @Test
  public void xmlAndJsonGiveTheSameAcl() {
    RepositoryFileAclDto fromXml = read( XML_ACL, MediaType.TEXT_PLAIN_TYPE );
    RepositoryFileAclDto fromJson = read( JSON_ACL, MediaType.TEXT_PLAIN_TYPE );
    assertSuzyAndAuthenticated( fromXml );
    assertSuzyAndAuthenticated( fromJson );
  }

  @Test
  public void xmlWithLeadingWhiteSpaceAndDeclaration() {
    assertSuzyAndAuthenticated( read( "\n  <?xml version=\"1.0\" encoding=\"UTF-8\"?>" + XML_ACL, null ) );
  }

  @Test
  public void jsonWithOneAceObjectInsteadOfAnArray() {
    RepositoryFileAclDto acl = read( "{\"aces\":{\"recipient\":\"suzy\",\"recipientType\":0,\"permissions\":4},"
      + "\"owner\":\"admin\",\"entriesInheriting\":true,\"somethingNew\":1}", MediaType.APPLICATION_JSON_TYPE );
    assertEquals( "admin", acl.getOwner() );
    assertTrue( acl.isEntriesInheriting() );
    assertEquals( 1, acl.getAces().size() );
    assertEquals( "suzy", acl.getAces().get( 0 ).getRecipient() );
    assertEquals( Arrays.asList( 4 ), acl.getAces().get( 0 ).getPermissions() );
  }

  @Test
  public void xmlWithOneAce() {
    RepositoryFileAclDto acl = read( "<acl><aces><recipient>suzy</recipient><permissions>4</permissions></aces>"
      + "<owner>admin</owner></acl>", MediaType.APPLICATION_XML_TYPE );
    assertEquals( 1, acl.getAces().size() );
    assertEquals( Arrays.asList( 4 ), acl.getAces().get( 0 ).getPermissions() );
  }

  @Test
  public void partMediaTypeDoesNotMatter() {
    for ( MediaType type : new MediaType[] { MediaType.TEXT_PLAIN_TYPE, MediaType.APPLICATION_JSON_TYPE,
      MediaType.APPLICATION_XML_TYPE, null } ) {
      assertSuzyAndAuthenticated( read( XML_ACL, type ) );
      assertSuzyAndAuthenticated( read( JSON_ACL, type ) );
    }
  }

  @Test
  public void malformedTextThrows() {
    for ( String bad : new String[] { "not an acl", "{\"aces\":", "<repositoryFileAclDto><aces>", "[1,2" } ) {
      try {
        read( bad, MediaType.TEXT_PLAIN_TYPE );
        fail( "expected an exception for " + bad );
      } catch ( IllegalArgumentException expected ) {
        // good
      }
    }
  }

  @Test
  public void externalEntityIsNotResolved() throws Exception {
    java.io.File secret = java.io.File.createTempFile( "acl-xxe", ".txt" );
    secret.deleteOnExit();
    java.nio.file.Files.write( secret.toPath(), "SECRET-OWNER".getBytes( java.nio.charset.StandardCharsets.UTF_8 ) );
    String xxe = "<?xml version=\"1.0\"?><!DOCTYPE acl [<!ENTITY xxe SYSTEM \"" + secret.toURI() + "\">]>"
      + "<repositoryFileAclDto><owner>&xxe;</owner></repositoryFileAclDto>";
    try {
      RepositoryFileAclDto acl = read( xxe, MediaType.TEXT_PLAIN_TYPE );
      String owner = acl == null ? null : acl.getOwner();
      assertTrue( "entity resolved: " + owner, owner == null || !owner.contains( "SECRET-OWNER" ) );
    } catch ( IllegalArgumentException expected ) {
      // good: the reader refuses the DTD
    }
  }

  @Test
  public void aclFieldMalformedIsBadRequest() {
    try {
      AclFormField.read( part( "nonsense", MediaType.TEXT_PLAIN_TYPE ) );
      fail( "expected 400" );
    } catch ( WebApplicationException e ) {
      assertEquals( 400, e.getResponse().getStatus() );
      assertTrue( String.valueOf( e.getResponse().getEntity() ).contains( "\"acl\"" ) );
    }
    assertNull( AclFormField.read( null ) );
    assertSuzyAndAuthenticated( AclFormField.read( part( JSON_ACL, MediaType.TEXT_PLAIN_TYPE ) ) );
  }
}
