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
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Descriptions from a model the customer runs (CWBA-79): an OpenAI-compatible chat completions endpoint on their own
 * network, such as Ollama or vLLM, for servers that may not send anything outside. Asks for a JSON object and reads it.
 */
public final class OnPremDescriptionModel implements DescriptionModel {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private final HttpClient http;
  private final URI endpoint;
  private final String model;
  private final String apiKey;

  public OnPremDescriptionModel( String endpoint, String model, String apiKey ) {
    String base = endpoint.trim().replaceAll( "/+$", "" );
    this.endpoint = URI.create( base.endsWith( "/chat/completions" ) ? base : base + "/chat/completions" );
    this.model = model;
    this.apiKey = apiKey;
    this.http = HttpClient.newBuilder().connectTimeout( Duration.ofSeconds( 10 ) ).build();
  }

  @Override
  public Output describe( Input input ) {
    try {
      ObjectNode body = MAPPER.createObjectNode();
      body.put( "model", model == null ? "" : model );
      body.putObject( "response_format" ).put( "type", "json_object" );
      body.putArray( "messages" )
        .add( MAPPER.createObjectNode().put( "role", "system" ).put( "content", INSTRUCTIONS + " Answer with one JSON object: "
          + "{\"explanation\": string, \"columns\": [{\"name\", \"description\"}], \"measures\": [{\"name\", \"description\"}]}." ) )
        .add( MAPPER.createObjectNode().put( "role", "user" ).put( "content", MAPPER.writeValueAsString( input ) ) );
      HttpRequest.Builder req = HttpRequest.newBuilder( endpoint ).timeout( Duration.ofSeconds( 120 ) )
        .header( "Content-Type", "application/json" ).POST( HttpRequest.BodyPublishers.ofString( MAPPER.writeValueAsString( body ) ) );
      if ( apiKey != null && !apiKey.isBlank() ) {
        req.header( "Authorization", "Bearer " + apiKey );
      }
      HttpResponse<String> res = http.send( req.build(), HttpResponse.BodyHandlers.ofString() );
      if ( res.statusCode() / 100 != 2 ) {
        throw new IllegalStateException( "The model at " + endpoint + " answered " + res.statusCode() );
      }
      JsonNode content = MAPPER.readTree( res.body() ).path( "choices" ).path( 0 ).path( "message" ).path( "content" );
      if ( !content.isTextual() ) {
        throw new IllegalStateException( "The model at " + endpoint + " returned no message" );
      }
      return MAPPER.readValue( content.asText(), Output.class );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException( "Interrupted while asking the model", e );
    } catch ( java.io.IOException e ) {
      throw new IllegalStateException( "The model at " + endpoint + " couldn't be reached or read: " + e.getMessage(), e );
    }
  }
}
