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
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

/**
 * Descriptions from Google's Gemini API (CWBA-751): generateContent with a key and a model, asking for JSON. The key
 * goes in the x-goog-api-key header, never in the URL.
 */
public final class GeminiDescriptionModel implements DescriptionModel {

  private static final org.apache.commons.logging.Log LOG = org.apache.commons.logging.LogFactory.getLog( GeminiDescriptionModel.class );

  /** Google's Generative Language API. */
  public static final String BASE = "https://generativelanguage.googleapis.com/v1beta";

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private final HttpClient http;
  private final URI url;
  private final String apiKey;
  private final String model;

  /** {@code base} is {@link #BASE} but for tests. */
  public GeminiDescriptionModel( String base, String apiKey, String model ) {
    String b = ( base == null ? BASE : base ).trim().replaceAll( "/+$", "" );
    String m = model.trim().replaceFirst( "^models/", "" );
    this.url = URI.create( b + "/models/" + URLEncoder.encode( m, StandardCharsets.UTF_8 ) + ":generateContent" );
    this.apiKey = apiKey;
    this.model = m;
    this.http = HttpClient.newBuilder().connectTimeout( Models.CONNECT_TIMEOUT ).build();
  }

  @Override
  public Output describe( Input input ) {
    try {
      ObjectNode body = MAPPER.createObjectNode();
      body.putObject( "systemInstruction" ).putArray( "parts" ).addObject().put( "text", INSTRUCTIONS + Models.JSON_SHAPE );
      body.putArray( "contents" ).addObject().put( "role", "user" ).putArray( "parts" ).addObject()
        .put( "text", MAPPER.writeValueAsString( input ) );
      body.putObject( "generationConfig" ).put( "responseMimeType", "application/json" );
      HttpRequest req = HttpRequest.newBuilder( url ).timeout( Models.REQUEST_TIMEOUT )
        .header( "Content-Type", "application/json" ).header( "x-goog-api-key", apiKey )
        .POST( HttpRequest.BodyPublishers.ofString( MAPPER.writeValueAsString( body ) ) ).build();
      HttpResponse<String> res = http.send( req, HttpResponse.BodyHandlers.ofString() );
      if ( res.statusCode() / 100 != 2 ) {
        throw new IllegalStateException( Models.refused( "Gemini", res.statusCode(), res.body(), apiKey ) );
      }
      JsonNode answer = MAPPER.readTree( res.body() );
      JsonNode candidate = answer.path( "candidates" ).path( 0 );
      JsonNode text = candidate.path( "content" ).path( "parts" ).path( 0 ).path( "text" );
      if ( !text.isTextual() ) {
        String why = candidate.path( "finishReason" ).asText( answer.path( "promptFeedback" ).path( "blockReason" ).asText( "" ) );
        throw new IllegalStateException( "Gemini returned no description" + ( why.isEmpty() ? "" : " (" + why + ")" ) );
      }
      LOG.info( "Dataset descriptions answered by Gemini (" + answer.path( "modelVersion" ).asText( model ) + ")" );
      return MAPPER.readValue( Models.json( text.asText() ), Output.class );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException( "Interrupted while asking the model", e );
    } catch ( java.io.IOException e ) {
      throw new IllegalStateException( Models.redact( "Gemini couldn't be reached or read: " + e.getMessage(), apiKey ), e );
    }
  }
}
