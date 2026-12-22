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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;

/** What the language models share (CWBA-751): timeouts, the answer's shape, the test call and error texts. */
public final class Models {

  private Models() {
  }

  /** As for the on-premises model since CWBA-79: 10 s to connect, 2 minutes for an answer. */
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds( 10 );
  static final Duration REQUEST_TIMEOUT = Duration.ofSeconds( 120 );

  /** Added to the instructions for the APIs that answer in free JSON rather than a schema. */
  static final String JSON_SHAPE = " Answer with one JSON object: {\"explanation\": string, \"columns\": [{\"name\", \"description\"}], "
    + "\"measures\": [{\"name\", \"description\"}]}.";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** The smallest dataset worth describing: what the Test button sends. */
  public static final DescriptionModel.Input TEST_INPUT = new DescriptionModel.Input( "Connection test", "A test from the modeling "
    + "assistant's settings", List.of( new DescriptionModel.ColumnFacts( "order_id", "Order", "INTEGER", null, null, null, null, null,
    List.of() ) ), List.of(), List.of() );

  /**
   * The provider's own words for a refusal (401, 404, 429…), as OpenAI, Azure and Gemini put them in
   * {@code error.message}, with the key taken out if it is quoted back.
   */
  static String refused( String who, int status, String body, String secret ) {
    String detail = "";
    try {
      JsonNode error = MAPPER.readTree( body == null ? "" : body ).path( "error" );
      detail = error.isTextual() ? error.asText() : error.path( "message" ).asText( "" );
    } catch ( Exception notJson ) {
      detail = body == null ? "" : body;
    }
    detail = detail.strip();
    if ( detail.length() > 300 ) {
      detail = detail.substring( 0, 300 ) + "…";
    }
    return redact( who + " answered " + status + ( detail.isEmpty() ? "" : ": " + detail ), secret );
  }

  /** The text with the key replaced, should a provider or an exception quote it. */
  static String redact( String text, String secret ) {
    return secret == null || secret.length() < 4 || text == null ? text : text.replace( secret, "[key]" );
  }

  /** The JSON object in an answer, without the ```json fences some models put around it. */
  static String json( String answer ) {
    String a = answer.strip();
    if ( a.startsWith( "```" ) ) {
      a = a.replaceFirst( "^```[a-zA-Z]*\\s*", "" ).replaceFirst( "\\s*```$", "" );
    }
    return a;
  }
}
