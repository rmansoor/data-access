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
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-751: OpenAI, Azure OpenAI, Gemini and other OpenAI-compatible endpoints, each against a fake server on this
 * machine. No real provider is called and no real key is used.
 */
public class ProvidersTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String KEY = "test-key-not-real-1234";
  /** A one-column answer, as the model would write it. */
  private static final String ANSWER = "{\"explanation\":\"Orders.\",\"columns\":[{\"name\":\"order_id\",\"description\":\"The order\"}],"
    + "\"measures\":[]}";

  private HttpServer server;
  /** The last request: method, path with query, headers and body. */
  private volatile String path;
  private volatile com.sun.net.httpserver.Headers headers;
  private volatile JsonNode body;
  private volatile int status = 200;
  private volatile String reply;

  @Before
  public void start() throws IOException {
    server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    server.createContext( "/", this::answer );
    server.start();
  }

  @After
  public void stop() {
    server.stop( 0 );
  }

  private void answer( HttpExchange ex ) throws IOException {
    path = ex.getRequestURI().toString();
    headers = ex.getRequestHeaders();
    body = MAPPER.readTree( ex.getRequestBody().readAllBytes() );
    byte[] out = reply.getBytes( StandardCharsets.UTF_8 );
    ex.getResponseHeaders().add( "Content-Type", "application/json" );
    ex.sendResponseHeaders( status, out.length );
    ex.getResponseBody().write( out );
    ex.close();
  }

  private String base() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  private static String chat( String content ) throws IOException {
    return "{\"model\":\"m\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":" + MAPPER.writeValueAsString( content ) + "}}]}";
  }

  @Test
  public void openAiSendsTheKeyAsABearerTokenAndNamesTheModel() throws Exception {
    reply = chat( ANSWER );
    DescriptionModel.Output out = ChatCompletionsModel.openAi( base() + "/v1", KEY, "gpt-test" ).describe( Models.TEST_INPUT );
    assertEquals( "Orders.", out.explanation() );
    assertEquals( "The order", out.columns().get( 0 ).description() );
    assertEquals( "/v1/chat/completions", path );
    assertEquals( "Bearer " + KEY, headers.getFirst( "Authorization" ) );
    assertEquals( "gpt-test", body.get( "model" ).asText() );
    assertEquals( "json_object", body.get( "response_format" ).get( "type" ).asText() );
    assertEquals( "system", body.get( "messages" ).get( 0 ).get( "role" ).asText() );
    assertTrue( body.get( "messages" ).get( 0 ).get( "content" ).asText().startsWith( DescriptionModel.INSTRUCTIONS ) );
  }

  @Test
  public void openAisDefaultAddressIsItsApi() {
    assertEquals( "https://api.openai.com/v1/chat/completions", ChatCompletionsModel.openAi( null, KEY, "gpt-test" ).url().toString() );
  }

  @Test
  public void azureCallsTheDeploymentWithItsApiVersionAndAnApiKeyHeader() throws Exception {
    reply = chat( "```json\n" + ANSWER + "\n```" );
    DescriptionModel.Output out = ChatCompletionsModel.azure( base() + "/", "sales-gpt", "2024-10-21", KEY ).describe( Models.TEST_INPUT );
    assertEquals( "Orders.", out.explanation() );
    assertEquals( "/openai/deployments/sales-gpt/chat/completions?api-version=2024-10-21", path );
    assertEquals( KEY, headers.getFirst( "api-key" ) );
    assertNull( "no bearer token for Azure", headers.getFirst( "Authorization" ) );
    assertFalse( "the deployment says the model", body.has( "model" ) );
  }

  @Test
  public void geminiSendsTheKeyInAHeaderNeverInTheUrl() throws Exception {
    reply = "{\"modelVersion\":\"gemini-test-001\",\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":"
      + MAPPER.writeValueAsString( ANSWER ) + "}]},\"finishReason\":\"STOP\"}]}";
    DescriptionModel.Output out = new GeminiDescriptionModel( base() + "/v1beta", KEY, "models/gemini-test" ).describe( Models.TEST_INPUT );
    assertEquals( "Orders.", out.explanation() );
    assertEquals( "/v1beta/models/gemini-test:generateContent", path );
    assertFalse( path.contains( KEY ) );
    assertEquals( KEY, headers.getFirst( "x-goog-api-key" ) );
    assertEquals( "application/json", body.get( "generationConfig" ).get( "responseMimeType" ).asText() );
    assertTrue( body.get( "systemInstruction" ).get( "parts" ).get( 0 ).get( "text" ).asText().startsWith( DescriptionModel.INSTRUCTIONS ) );
    assertEquals( "user", body.get( "contents" ).get( 0 ).get( "role" ).asText() );
  }

  @Test
  public void geminiSaysWhyThereIsNoAnswer() {
    reply = "{\"candidates\":[{\"finishReason\":\"SAFETY\"}]}";
    try {
      new GeminiDescriptionModel( base() + "/v1beta", KEY, "gemini-test" ).describe( Models.TEST_INPUT );
      fail();
    } catch ( IllegalStateException e ) {
      assertEquals( "Gemini returned no description (SAFETY)", e.getMessage() );
    }
  }

  @Test
  public void anOtherCompatibleEndpointNeedsNoKey() throws Exception {
    reply = chat( ANSWER );
    new OnPremDescriptionModel( base() + "/v1/", "mistral-small", null ).describe( Models.TEST_INPUT );
    assertEquals( "/v1/chat/completions", path );
    assertNull( headers.getFirst( "Authorization" ) );
    assertEquals( "mistral-small", body.get( "model" ).asText() );
  }

  @Test
  public void aRefusalGivesTheProvidersWordsWithoutTheKey() {
    status = 401;
    reply = "{\"error\":{\"message\":\"Incorrect API key provided: " + KEY + ".\",\"type\":\"invalid_request_error\"}}";
    for ( DescriptionModel m : List.of( ChatCompletionsModel.openAi( base() + "/v1", KEY, "gpt-test" ),
      ChatCompletionsModel.azure( base(), "d", "2024-10-21", KEY ), new GeminiDescriptionModel( base(), KEY, "gemini-test" ) ) ) {
      try {
        m.describe( Models.TEST_INPUT );
        fail();
      } catch ( IllegalStateException e ) {
        assertTrue( e.getMessage(), e.getMessage().contains( "answered 401: Incorrect API key provided: [key]." ) );
        assertFalse( e.getMessage().contains( KEY ) );
      }
    }
  }

  @Test
  public void aRefusalThatIsntJsonIsQuotedShort() {
    status = 502;
    reply = "<html>" + "x".repeat( 1000 ) + "</html>";
    try {
      ChatCompletionsModel.compatible( base() + "/v1", null, "m" ).describe( Models.TEST_INPUT );
      fail();
    } catch ( IllegalStateException e ) {
      assertTrue( e.getMessage(), e.getMessage().contains( "answered 502: <html>xxx" ) );
      assertTrue( e.getMessage().length() < 420 );
    }
  }

  @Test
  public void anUnreachableEndpointSaysSo() {
    String gone = base();
    server.stop( 0 );
    try {
      ChatCompletionsModel.openAi( gone + "/v1", KEY, "gpt-test" ).describe( Models.TEST_INPUT );
      fail();
    } catch ( IllegalStateException e ) {
      assertTrue( e.getMessage(), e.getMessage().startsWith( "OpenAI couldn't be reached or read" ) );
    } finally {
      try {
        start();
      } catch ( IOException ignored ) {
        // stop() in @After needs a server
      }
    }
  }
}
