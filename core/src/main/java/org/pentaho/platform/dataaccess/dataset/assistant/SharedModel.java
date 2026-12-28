/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.assistant;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.studio.common.ai.Chat;
import org.pentaho.studio.common.ai.ChatProvider;

/**
 * Descriptions from the AI provider shared by all assistants (CWBA-968): one call with the dataset's facts, answered
 * as JSON that follows {@link #SCHEMA}. Whichever provider the administrators chose (Claude, OpenAI, Azure OpenAI,
 * Gemini, AWS Bedrock or an OpenAI-compatible endpoint), the request and the answer are the same.
 */
public final class SharedModel implements DescriptionModel {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final Map<String, Object> DESCRIBED = Map.of( "type", "array", "items", Map.of( "type", "object",
    "properties", Map.of( "name", Map.of( "type", "string" ), "description", Map.of( "type", "string" ) ),
    "required", List.of( "name", "description" ), "additionalProperties", false ) );

  /** The answer's shape: {@link Output}. */
  static final Map<String, Object> SCHEMA = Map.of( "type", "object",
    "properties", Map.of( "explanation", Map.of( "type", "string" ), "columns", DESCRIBED, "measures", DESCRIBED ),
    "required", List.of( "explanation", "columns", "measures" ), "additionalProperties", false );

  private final ChatProvider provider;

  public SharedModel( ChatProvider provider ) {
    this.provider = provider;
  }

  @Override
  public Output describe( Input input ) {
    String facts;
    try {
      facts = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString( input );
    } catch ( Exception e ) {
      throw new IllegalStateException( "The dataset couldn't be described for the model", e );
    }
    // Short, factual writing: low effort is enough.
    Chat.Reply r = provider.chat( new Chat.Request( INSTRUCTIONS + Models.JSON_SHAPE, List.of( new Chat.User( facts ) ), List.of(), 16000,
      Chat.Effort.LOW, SCHEMA ) );
    if ( r.stop() == Chat.Stop.REFUSED ) {
      throw new IllegalStateException( "The language model declined to describe this dataset" );
    }
    String text = r.text();
    if ( text == null || text.isBlank() ) {
      throw new IllegalStateException( "The language model returned no description" );
    }
    try {
      return MAPPER.readValue( Models.json( text ), Output.class );
    } catch ( Exception e ) {
      throw new IllegalStateException( "The language model's answer wasn't the expected JSON" );
    }
  }
}
