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
package org.pentaho.platform.dataaccess.dataset.source;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * What a transformation a dataset runs may contain (review of #31). Running a transformation is running code on the
 * server: these step types run OS commands, Java, scripts, or other transformations and jobs (which this check
 * couldn't see into), so they're refused unless an administrator allows them.
 */
public final class TransformationPolicy {

  /** Kettle step type ids that run code or other content. */
  public static final Set<String> CODE_STEPS = Set.of(
    "ExecProcess",          // Execute a process
    "UserDefinedJavaClass", // User Defined Java Class
    "Janino",               // User Defined Java Expression
    "ScriptValueMod",       // Modified JavaScript Value
    "ScriptValuesModDummy",
    "SCRIPT",               // Script (JSR-223)
    "SSH",                  // Run SSH commands
    "XSLT",                 // XSL transformation (extension functions can call Java)
    "RuleExecutor", "RuleAccumulator", // Drools rules
    "MetaInject", "TransExecutor", "JobExecutor", "Mapping", "SimpleMapping", "SingleThreader" // other transformations, jobs
  );

  private TransformationPolicy() {
  }

  /** The steps of a {@code .ktr} that run code, as "name (type)"; empty when none. */
  public static List<String> codeSteps( byte[] ktr ) throws IOException {
    List<String> found = new ArrayList<>();
    NodeList steps = parse( ktr ).getElementsByTagName( "step" );
    for ( int i = 0; i < steps.getLength(); i++ ) {
      Element step = (Element) steps.item( i );
      String type = child( step, "type" );
      if ( type != null && CODE_STEPS.contains( type.trim() ) ) {
        found.add( child( step, "name" ) + " (" + type.trim() + ")" );
      }
    }
    return found;
  }

  private static String child( Element e, String tag ) {
    for ( org.w3c.dom.Node n = e.getFirstChild(); n != null; n = n.getNextSibling() ) {
      if ( n instanceof Element && tag.equals( n.getNodeName() ) ) {
        return n.getTextContent();
      }
    }
    return null;
  }

  /** XML without DTDs or external entities. */
  private static Document parse( byte[] ktr ) throws IOException {
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
      f.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
      f.setXIncludeAware( false );
      f.setExpandEntityReferences( false );
      return f.newDocumentBuilder().parse( new ByteArrayInputStream( ktr ) );
    } catch ( Exception e ) {
      throw new IOException( "The transformation couldn't be read: " + e.getMessage(), e );
    }
  }
}
