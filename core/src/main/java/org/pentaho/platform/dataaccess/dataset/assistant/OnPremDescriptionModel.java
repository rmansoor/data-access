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

/**
 * Descriptions from an OpenAI-compatible chat completions endpoint (CWBA-79): one on the customer's own network, such
 * as Ollama or vLLM, or a hosted one such as Mistral, Groq or OpenRouter. The provider is still saved as ON_PREM; the
 * console calls it "Other OpenAI-compatible endpoint" since CWBA-751. See {@link ChatCompletionsModel}.
 */
public final class OnPremDescriptionModel implements DescriptionModel {

  private final ChatCompletionsModel chat;

  public OnPremDescriptionModel( String endpoint, String model, String apiKey ) {
    this.chat = ChatCompletionsModel.compatible( endpoint, apiKey, model == null ? "" : model );
  }

  @Override
  public Output describe( Input input ) {
    return chat.describe( input );
  }
}
