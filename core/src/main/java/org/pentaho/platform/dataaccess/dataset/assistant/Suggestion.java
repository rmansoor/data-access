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
package org.pentaho.platform.dataaccess.dataset.assistant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * One thing the assistant proposes (CWBA-79), for the author to accept or dismiss; nothing is applied by itself.
 * {@code change} says what accepting it does, by kind:
 * <ul>
 *   <li>TYPE: {@code {"column", "type"}}</li>
 *   <li>MEASURE: {@code {"measure": {name, column, aggregation, format?}}}</li>
 *   <li>HIERARCHY: {@code {"dimension": {name, levels, time?}}}</li>
 *   <li>DESCRIPTION: {@code {"column" | "measure", "description"}}</li>
 *   <li>JOIN: {@code {"relationship": {fromTable, fromColumn, toTable, toColumn, joinType, cardinality}}}</li>
 * </ul>
 */
@JsonInclude( JsonInclude.Include.NON_NULL )
@JsonPropertyOrder( { "id", "kind", "source", "title", "reason", "change" } )
public final class Suggestion {

  public enum Kind { TYPE, MEASURE, HIERARCHY, DESCRIPTION, JOIN }

  /** Where it came from: the rules (on the server), or a language model. */
  public enum Source { RULES, MODEL }

  private final String id;
  private final Kind kind;
  private final Source source;
  private final String title;
  private final String reason;
  private final JsonNode change;

  public Suggestion( Kind kind, Source source, String target, String title, String reason, JsonNode change ) {
    this.id = kind.name().toLowerCase( java.util.Locale.ROOT ) + ":" + target;
    this.kind = kind;
    this.source = source;
    this.title = title;
    this.reason = reason;
    this.change = change;
  }

  /** Stable for the same proposal, so a dismissed one can be recognised. */
  public String getId() {
    return id;
  }

  public Kind getKind() {
    return kind;
  }

  public Source getSource() {
    return source;
  }

  public String getTitle() {
    return title;
  }

  public String getReason() {
    return reason;
  }

  public JsonNode getChange() {
    return change;
  }
}
