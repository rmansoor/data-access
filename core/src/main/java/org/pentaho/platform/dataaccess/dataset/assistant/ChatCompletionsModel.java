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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Descriptions from an OpenAI-style chat completions API (CWBA-79, CWBA-751): OpenAI itself, Azure OpenAI, and any
 * OpenAI-compatible endpoint (Mistral, Groq, OpenRouter, Ollama, vLLM…). Asks for one JSON object and reads it.
 * The same request for all three; they differ in the URL and in how the key is sent.
 */
public final class ChatCompletionsModel implements DescriptionModel {

  private static final org.apache.commons.logging.Log LOG = org.apache.commons.logging.LogFactory.getLog( ChatCompletionsModel.class );

  /** OpenAI's API. */
  public static final String OPENAI_BASE = "https://api.openai.com/v1";

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private final HttpClient http;
  private final URI url;
  private final String model;
  private final Map<String, String> headers;
  private final String name;
  private final String secret;

  ChatCompletionsModel( String name, URI url, String model, Map<String, String> headers, String secret ) {
    this.name = name;
    this.url = url;
    this.model = model;
    this.headers = headers;
    this.secret = secret;
    this.http = HttpClient.newBuilder().connectTimeout( Models.CONNECT_TIMEOUT ).build();
  }

  /** OpenAI: a key and a model. {@code base} is {@link #OPENAI_BASE} but for tests. */
  public static ChatCompletionsModel openAi( String base, String apiKey, String model ) {
    return new ChatCompletionsModel( "OpenAI", completions( base == null ? OPENAI_BASE : base ), model, bearer( apiKey ), apiKey );
  }

  /** An OpenAI-compatible endpoint, such as http://llm.internal:11434/v1; the key is optional. */
  public static ChatCompletionsModel compatible( String endpoint, String apiKey, String model ) {
    URI url = completions( endpoint );
    return new ChatCompletionsModel( "The model at " + url, url, model, bearer( apiKey ), apiKey );
  }

  /**
   * Azure OpenAI: the resource's endpoint (https://NAME.openai.azure.com), a deployment, an API version and a key. The
   * deployment says the model.
   */
  public static ChatCompletionsModel azure( String endpoint, String deployment, String apiVersion, String apiKey ) {
    String base = endpoint.trim().replaceAll( "/+$", "" );
    URI url = URI.create( base + "/openai/deployments/" + URLEncoder.encode( deployment.trim(), StandardCharsets.UTF_8 )
      + "/chat/completions?api-version=" + URLEncoder.encode( apiVersion.trim(), StandardCharsets.UTF_8 ) );
    Map<String, String> h = new LinkedHashMap<>();
    if ( apiKey != null && !apiKey.isBlank() ) {
      h.put( "api-key", apiKey );
    }
    return new ChatCompletionsModel( "Azure OpenAI", url, null, h, apiKey );
  }

  private static URI completions( String endpoint ) {
    String base = endpoint.trim().replaceAll( "/+$", "" );
    return URI.create( base.endsWith( "/chat/completions" ) ? base : base + "/chat/completions" );
  }

  private static Map<String, String> bearer( String apiKey ) {
    Map<String, String> h = new LinkedHashMap<>();
    if ( apiKey != null && !apiKey.isBlank() ) {
      h.put( "Authorization", "Bearer " + apiKey );
    }
    return h;
  }

  /** Where requests go; for tests. */
  URI url() {
    return url;
  }

  @Override
  public Output describe( Input input ) {
    try {
      ObjectNode body = MAPPER.createObjectNode();
      if ( model != null ) {
        body.put( "model", model );
      }
      body.putObject( "response_format" ).put( "type", "json_object" );
      body.putArray( "messages" )
        .add( MAPPER.createObjectNode().put( "role", "system" ).put( "content", INSTRUCTIONS + Models.JSON_SHAPE ) )
        .add( MAPPER.createObjectNode().put( "role", "user" ).put( "content", MAPPER.writeValueAsString( input ) ) );
      HttpRequest.Builder req = HttpRequest.newBuilder( url ).timeout( Models.REQUEST_TIMEOUT )
        .header( "Content-Type", "application/json" ).POST( HttpRequest.BodyPublishers.ofString( MAPPER.writeValueAsString( body ) ) );
      headers.forEach( req::header );
      HttpResponse<String> res = http.send( req.build(), HttpResponse.BodyHandlers.ofString() );
      if ( res.statusCode() / 100 != 2 ) {
        throw new IllegalStateException( Models.refused( name, res.statusCode(), res.body(), secret ) );
      }
      JsonNode answer = MAPPER.readTree( res.body() );
      JsonNode content = answer.path( "choices" ).path( 0 ).path( "message" ).path( "content" );
      if ( !content.isTextual() ) {
        throw new IllegalStateException( name + " returned no message" );
      }
      LOG.info( "Dataset descriptions answered by " + name + ( answer.path( "model" ).isTextual() ? " (" + answer.path( "model" ).asText()
        + ")" : "" ) );
      return MAPPER.readValue( Models.json( content.asText() ), Output.class );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException( "Interrupted while asking the model", e );
    } catch ( java.io.IOException e ) {
      throw new IllegalStateException( Models.redact( name + " couldn't be reached or read: " + e.getMessage(), secret ), e );
    }
  }
}
