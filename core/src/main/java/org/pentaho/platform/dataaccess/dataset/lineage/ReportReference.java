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
package org.pentaho.platform.dataaccess.dataset.lineage;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Set;
import java.util.TreeSet;

/**
 * What a report reads (CWBA-80): a metadata domain (reports, interactive reports) or a Mondrian catalog (Analyzer,
 * MDX reports, CDA, Studio views), with the model or cube when the file names it, and the fields it uses when it
 * says: logical column ids for metadata, MDX names ({@code [Measures].[Sales]}, {@code [Time].[Years]}) for cubes.
 */
@JsonInclude( JsonInclude.Include.NON_EMPTY )
@JsonPropertyOrder( { "kind", "name", "model", "fields" } )
public final class ReportReference implements Comparable<ReportReference> {

  public enum Kind { DOMAIN, CATALOG }

  private Kind kind;
  private String name;
  private String model;
  private Set<String> fields = new TreeSet<>();

  public ReportReference() {
  }

  public ReportReference( Kind kind, String name, String model ) {
    this.kind = kind;
    this.name = name;
    this.model = model;
  }

  public Kind getKind() {
    return kind;
  }

  public void setKind( Kind kind ) {
    this.kind = kind;
  }

  public String getName() {
    return name;
  }

  public void setName( String name ) {
    this.name = name;
  }

  /** The metadata model id or the cube name, when the file says. */
  public String getModel() {
    return model;
  }

  public void setModel( String model ) {
    this.model = model;
  }

  public Set<String> getFields() {
    return fields;
  }

  public void setFields( Set<String> fields ) {
    this.fields = fields == null ? new TreeSet<>() : new TreeSet<>( fields );
  }

  /** Whether this reads the domain or catalog named: domains with or without ".xmi", names in any case. */
  public boolean reads( Kind kind, String name ) {
    return this.kind == kind && name != null && this.name != null && key( this.name ).equals( key( name ) );
  }

  static String key( String name ) {
    String n = name.trim().toLowerCase( java.util.Locale.ROOT );
    return n.endsWith( ".xmi" ) ? n.substring( 0, n.length() - 4 ) : n;
  }

  @Override
  public int compareTo( ReportReference o ) {
    int c = kind.compareTo( o.kind );
    if ( c == 0 ) {
      c = key( name ).compareTo( key( o.name ) );
    }
    if ( c == 0 ) {
      c = String.valueOf( model ).compareTo( String.valueOf( o.model ) );
    }
    return c;
  }
}
