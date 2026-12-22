/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Hitachi Vantara, LLC : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2029-07-20
 ******************************************************************************/
package org.pentaho.platform.dataaccess;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * CWBA-525: the settings the plugin ships name no user. A server has no sample users any more, and a name in a shipped
 * setting would give that name, whoever signs up with it, a permission.
 */
public class ShippedSettingsTest {

  private static final File SETTINGS = new File( "../assemblies/data-access-plugin/src/main/resources/settings.xml" );

  private static Document settings() throws Exception {
    assertTrue( "shipped file at " + SETTINGS.getAbsolutePath(), SETTINGS.isFile() );
    return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse( SETTINGS );
  }

  @Test
  public void noUserIsNamedInTheShippedPermissionSettings() throws Exception {
    Document doc = settings();
    for ( String tag : new String[] { "data-access-users", "data-access-view-users" } ) {
      NodeList found = doc.getElementsByTagName( tag );
      for ( int i = 0; i < found.getLength(); i++ ) {
        assertEquals( tag + " names nobody", "", found.item( i ).getTextContent().trim() );
      }
    }
  }

  @Test
  public void everyoneSignedInMayStillViewDataSourcesThroughTheirRole() throws Exception {
    NodeList roles = settings().getElementsByTagName( "data-access-view-roles" );
    assertEquals( 1, roles.getLength() );
    String text = roles.item( 0 ).getTextContent();
    assertTrue( text, text.contains( "Authenticated" ) && text.contains( "Administrator" ) );
  }
}
