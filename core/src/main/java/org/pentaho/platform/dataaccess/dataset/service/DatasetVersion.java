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

package org.pentaho.platform.dataaccess.dataset.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * A published version of a dataset (CWBA-76): what was published, by whom, when and why. Each publish adds one,
 * numbered from 1; restoring an older one publishes it again as a new version.
 */
@JsonInclude( JsonInclude.Include.NON_NULL )
@JsonPropertyOrder( { "number", "author", "at", "note", "restoredFrom", "definition" } )
public class DatasetVersion {
  private int number;
  private String author;
  /** ISO-8601 instant. */
  private String at;
  private String note;
  /** The version this one restored, or null. */
  private Integer restoredFrom;
  /** The definition as published (the dataset JSON). */
  private JsonNode definition;

  public DatasetVersion() {
  }

  public DatasetVersion( int number, String author, String at, String note, Integer restoredFrom, JsonNode definition ) {
    this.number = number;
    this.author = author;
    this.at = at;
    this.note = note;
    this.restoredFrom = restoredFrom;
    this.definition = definition;
  }

  /** The version without its definition, for lists. */
  public DatasetVersion summary() {
    return new DatasetVersion( number, author, at, note, restoredFrom, null );
  }

  public int getNumber() {
    return number;
  }

  public void setNumber( int number ) {
    this.number = number;
  }

  public String getAuthor() {
    return author;
  }

  public void setAuthor( String author ) {
    this.author = author;
  }

  public String getAt() {
    return at;
  }

  public void setAt( String at ) {
    this.at = at;
  }

  public String getNote() {
    return note;
  }

  public void setNote( String note ) {
    this.note = note;
  }

  public Integer getRestoredFrom() {
    return restoredFrom;
  }

  public void setRestoredFrom( Integer restoredFrom ) {
    this.restoredFrom = restoredFrom;
  }

  public JsonNode getDefinition() {
    return definition;
  }

  public void setDefinition( JsonNode definition ) {
    this.definition = definition;
  }

  @JsonIgnore
  public boolean hasDefinition() {
    return definition != null && !definition.isNull();
  }
}
