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

package org.pentaho.platform.dataaccess.dataset;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;

/**
 * The plugin's Spring context defaults to lazy beans: a bean that does its work in an init-method (registering
 * something at start-up) runs only if it isn't lazy. CWBA-377's registrar was lazy and never ran (#45).
 */
public class PluginSpringContextTest {

  private static Path pluginSpringXml() {
    for ( String p : new String[] { "../assemblies/data-access-plugin/src/main/resources/plugin.spring.xml",
      "assemblies/data-access-plugin/src/main/resources/plugin.spring.xml" } ) {
      if ( Files.exists( Paths.get( p ) ) ) {
        return Paths.get( p );
      }
    }
    throw new AssertionError( "plugin.spring.xml not found" );
  }

  @Test
  public void everyBeanThatDoesItsWorkAtStartUpIsEager() throws Exception {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setNamespaceAware( true );
    f.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
    Document doc = f.newDocumentBuilder().parse( pluginSpringXml().toFile() );
    boolean lazyByDefault = "true".equals( doc.getDocumentElement().getAttribute( "default-lazy-init" ) );
    NodeList beans = doc.getElementsByTagNameNS( "*", "bean" );
    List<String> lazy = new ArrayList<>();
    int checked = 0;
    for ( int i = 0; i < beans.getLength(); i++ ) {
      Element b = (Element) beans.item( i );
      if ( b.getAttribute( "init-method" ).isEmpty() ) {
        continue;
      }
      checked++;
      String own = b.getAttribute( "lazy-init" );
      boolean isLazy = own.isEmpty() || "default".equals( own ) ? lazyByDefault : "true".equals( own );
      if ( isLazy ) {
        lazy.add( b.getAttribute( "class" ) + "." + b.getAttribute( "init-method" ) );
      }
    }
    assertTrue( "no bean with an init-method found; has the file moved?", checked > 0 );
    assertTrue( "lazy beans never run their init-method at start-up: " + lazy, lazy.isEmpty() );
  }
}
