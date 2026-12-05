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

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessage;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Descriptions from Anthropic's Claude API (CWBA-79), with the key an administrator saved. Structured output gives the
 * {@link Output} directly; server-side fallbacks route a request a safety classifier declines to another model.
 */
public final class ClaudeDescriptionModel implements DescriptionModel {

  private static final org.apache.commons.logging.Log LOG = org.apache.commons.logging.LogFactory.getLog( ClaudeDescriptionModel.class );

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private final AnthropicClient client;
  private final String model;

  public ClaudeDescriptionModel( String apiKey, String model ) {
    this.client = AnthropicOkHttpClient.builder().apiKey( apiKey ).build();
    this.model = model == null || model.isBlank() ? AssistantSettings.DEFAULT_CLAUDE_MODEL : model.trim();
  }

  @Override
  public Output describe( Input input ) {
    String facts;
    try {
      facts = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString( input );
    } catch ( Exception e ) {
      throw new IllegalStateException( "The dataset couldn't be described for the model", e );
    }
    StructuredMessageCreateParams<Output> params = MessageCreateParams.builder()
      .model( model )
      .maxTokens( 16000L )
      .system( INSTRUCTIONS )
      .addUserMessage( facts )
      // Short, factual writing: low effort is enough.
      .outputConfig( Output.class, BetaOutputConfig.Effort.LOW )
      .addBeta( "server-side-fallback-2026-07-01" )
      .fallbacksDefault()
      .build();
    StructuredMessage<Output> response = client.beta().messages().create( params );
    // Which model answered: a server-side fallback may have routed the request to another one.
    LOG.info( "Dataset descriptions answered by " + response.model().asString() + " (asked " + model + ")" );
    if ( response.stopReason().map( r -> r.equals( BetaStopReason.REFUSAL ) ).orElse( false ) ) {
      throw new IllegalStateException( "Claude declined to describe this dataset" );
    }
    return response.content().stream().flatMap( b -> b.text().stream() ).map( t -> t.text() ).findFirst()
      .orElseThrow( () -> new IllegalStateException( "Claude returned no description" ) );
  }
}
