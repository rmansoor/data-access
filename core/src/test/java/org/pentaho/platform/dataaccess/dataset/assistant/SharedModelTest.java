/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;
import org.pentaho.studio.common.ai.Chat;
import org.pentaho.studio.common.ai.ChatProvider;

/** CWBA-968: Datasets' descriptions through the AI provider shared by all assistants. */
public class SharedModelTest {

  private static ChatProvider answering( String text, Chat.Stop stop, AtomicReference<Chat.Request> asked ) {
    return new ChatProvider() {
      @Override
      public String id() {
        return "test";
      }

      @Override
      public Chat.Reply chat( Chat.Request r ) {
        asked.set( r );
        return new Chat.Reply( new Chat.Assistant( text == null ? List.of() : List.of( Chat.Block.text( text ) ), "test", null ), stop, null );
      }
    };
  }

  @Test
  public void oneCallWithTheFactsAndTheAnswersShape() {
    AtomicReference<Chat.Request> asked = new AtomicReference<>();
    DescriptionModel.Output out = new SharedModel( answering( "```json\n{\"explanation\":\"Sales.\",\"columns\":[{\"name\":\"status\","
      + "\"description\":\"Order state\"}],\"measures\":[]}\n```", Chat.Stop.END, asked ) )
      .describe( new DescriptionModel.Input( "Orders", null, List.of(), List.of(), List.of() ) );
    assertEquals( "Sales.", out.explanation() );
    assertEquals( "Order state", out.columns().get( 0 ).description() );
    Chat.Request r = asked.get();
    assertEquals( SharedModel.SCHEMA, r.outputSchema() );
    assertEquals( Chat.Effort.LOW, r.effort() );
    assertEquals( List.of(), r.tools() );
    assertTrue( r.system().startsWith( DescriptionModel.INSTRUCTIONS ) );
    assertTrue( ( (Chat.User) r.messages().get( 0 ) ).text().contains( "\"dataset\" : \"Orders\"" ) );
  }

  @Test
  public void aRefusalNoAnswerOrNotJsonIsAnError() {
    String[][] cases = { { null, "END", "The language model returned no description" },
      { "I can't", "REFUSED", "The language model declined to describe this dataset" },
      { "Here are some descriptions", "END", "The language model's answer wasn't the expected JSON" } };
    for ( String[] c : cases ) {
      try {
        new SharedModel( answering( c[0], Chat.Stop.valueOf( c[1] ), new AtomicReference<>() ) ).describe( Models.TEST_INPUT );
        fail( c[2] );
      } catch ( IllegalStateException e ) {
        assertEquals( c[2], e.getMessage() );
      }
    }
  }
}
