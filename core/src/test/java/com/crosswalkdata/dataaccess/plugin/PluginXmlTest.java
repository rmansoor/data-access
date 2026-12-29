/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.plugin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.BeforeClass;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** The plugin descriptor of the data access plugin: no GWT-RPC service, every class exists, the overlays are there. */
public class PluginXmlTest {

  private static final File PLUGIN_XML = new File( "../assemblies/data-access-plugin/src/main/resources/plugin.xml" );
  private static Document plugin;

  @BeforeClass
  public static void parse() throws Exception {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
    plugin = factory.newDocumentBuilder().parse( PLUGIN_XML );
  }

  private static List<Element> all( String tag ) {
    NodeList nodes = plugin.getElementsByTagName( tag );
    List<Element> list = new ArrayList<>();
    for ( int i = 0; i < nodes.getLength(); i++ ) {
      list.add( (Element) nodes.item( i ) );
    }
    return list;
  }

  @Test
  public void noWebServiceIsOfTheGwtType() {
    for ( Element service : all( "webservice" ) ) {
      assertFalse( service.getAttribute( "id" ), service.getAttribute( "type" ).contains( "gwt" ) );
    }
  }

  @Test
  public void theServicesThatStayAreRegisteredAsXml() {
    Set<String> ids = new HashSet<>();
    for ( Element service : all( "webservice" ) ) {
      assertEquals( service.getAttribute( "id" ), "xml", service.getAttribute( "type" ) );
      ids.add( service.getAttribute( "id" ) );
    }
    assertEquals( new HashSet<>( Arrays.asList( "DatasourceService", "joinSelectionService", "soapConnectionService",
      "CsvDatasourceService", "modelerService", "metadataServiceDA" ) ), ids );
  }

  @Test
  public void everyClassNamedInTheFileExists() throws Exception {
    for ( String tag : new String[] { "bean", "webservice", "lifecycle-listener" } ) {
      for ( Element element : all( tag ) ) {
        String name = element.getAttribute( "class" );
        assertNotNull( tag, name );
        Class.forName( name );
      }
    }
  }

  @Test
  public void theOverlaysAndTheirCommandsAreKept() {
    Set<String> ids = new HashSet<>();
    for ( Element overlay : all( "overlay" ) ) {
      ids.add( overlay.getAttribute( "id" ) );
    }
    assertEquals( new HashSet<>( Arrays.asList( "launch", "dataaccess" ) ), ids );
    String text = all( "button" ).get( 0 ).getAttribute( "command" );
    assertTrue( text, text.contains( "pho.openDatasourceEditor" ) );
    Set<String> commands = new HashSet<>();
    for ( Element item : all( "menuitem" ) ) {
      commands.add( item.getAttribute( "js-command" ).replaceAll( "\\(.*", "" ) );
    }
    assertEquals( new HashSet<>( Arrays.asList( "pho.showDatasourceManageDialog", "pho.openDatasourceEditor" ) ),
      commands );
  }

  @Test
  public void onlyTheEditorStylesheetIsLoadedAndItIsShipped() {
    List<Element> files = all( "file" );
    assertEquals( 1, files.size() );
    assertEquals( "global", files.get( 0 ).getAttribute( "context" ) );
    String url = files.get( 0 ).getTextContent().trim();
    assertEquals( "content/data-access/resources/gwt/datasourceEditorDialog.css", url );
    assertTrue( new File( "../assemblies/data-access-plugin/src/main/resources/resources/gwt/datasourceEditorDialog.css" )
      .isFile() );
    assertTrue( new File( "../assemblies/data-access-plugin/src/main/resources/resources/gwt/DatasourceEditor.nocache.js" )
      .isFile() );
  }
}
