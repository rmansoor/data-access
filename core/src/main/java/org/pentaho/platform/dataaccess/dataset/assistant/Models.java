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

  /** What an administrator sees when the API key field holds more than a key (CWBA-811). */
  public static final String NOT_A_KEY = "That does not look like an API key: it has spaces or line breaks";

  /** What is shown when a request couldn't carry the key as a header; the header's value is never quoted. */
  static final String BAD_HEADER = "The request couldn't be sent: the API key has characters a request header can't hold. "
    + "Enter the key again";

  /**
   * Whether the text, already trimmed, can be an API key: no spaces, line breaks, tabs or other control characters
   * inside. Keys pasted with the text around them fail here, before any request is made.
   */
  public static boolean looksLikeKey( String key ) {
    if ( key == null || key.isEmpty() ) {
      return false;
    }
    for ( int i = 0; i < key.length(); i++ ) {
      char c = key.charAt( i );
      if ( Character.isWhitespace( c ) || Character.isSpaceChar( c ) || Character.isISOControl( c ) ) {
        return false;
      }
    }
    return true;
  }

  /**
   * An exception's text as it may be shown or logged (CWBA-811): never the key, nor a header's value. A request that
   * failed on a header (the JDK and OkHttp quote the value) gets a fixed text; otherwise the key, each long piece of it
   * and any bearer token are taken out.
   */
  public static String safeMessage( Throwable e, String secret ) {
    String m = e == null ? null : e.getMessage();
    if ( m == null || m.isBlank() ) {
      return e == null ? "" : e.getClass().getSimpleName();
    }
    String lower = m.toLowerCase( java.util.Locale.ROOT );
    if ( ( e instanceof IllegalArgumentException && lower.contains( "header" ) ) || lower.contains( "unexpected char" ) ) {
      return BAD_HEADER;
    }
    if ( secret != null ) {
      m = redact( m, secret );
      m = redact( m, secret.strip() );
      for ( String piece : secret.split( "[\\s\\p{Cntrl}]+" ) ) {
        if ( piece.length() >= 8 ) {
          m = m.replace( piece, "[key]" );
        }
      }
    }
    return m.replaceAll( "(?i)(bearer\\s+)[^\\s\"',;]+", "$1[key]" );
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
