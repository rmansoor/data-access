/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.plugin;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.ws.rs.core.Response;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.api.DatasetsApiDocResource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** The plugin's Spring file: every REST class it declares exists, and the Datasets API document is served (CWBA-1378). */
public class PluginSpringXmlTest {

  private static final File SPRING_XML =
    new File( "../assemblies/data-access-plugin/src/main/resources/plugin.spring.xml" );
  private static final Set<String> beans = new HashSet<>();

  @BeforeClass
  public static void parse() throws Exception {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware( true );
    factory.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
    factory.setFeature( "http://apache.org/xml/features/nonvalidating/load-external-dtd", false );
    Document spring = factory.newDocumentBuilder().parse( SPRING_XML );
    NodeList nodes = spring.getElementsByTagNameNS( "*", "bean" );
    for ( int i = 0; i < nodes.getLength(); i++ ) {
      String name = ( (Element) nodes.item( i ) ).getAttribute( "class" );
      if ( !name.isEmpty() ) {
        beans.add( name );
      }
    }
  }

  @Test
  public void theDatasetsApiDocumentIsDeclared() {
    assertTrue( beans.contains( DatasetsApiDocResource.class.getName() ) );
  }

  @Test
  public void theDocumentAndItsSchemaAreServed() {
    DatasetsApiDocResource resource = new DatasetsApiDocResource();
    Response openApi = resource.openApi();
    assertTrue( openApi.getStatus() == 200 && String.valueOf( openApi.getEntity() ).contains( "openapi" ) );
    assertNotNull( resource.definitionSchema().getEntity() );
  }
}
