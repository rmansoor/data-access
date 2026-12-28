/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.ai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.dataset.LogCapture;
import org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings;
import org.pentaho.studio.common.ai.AiSettings;
import org.pentaho.studio.common.secrets.Secrets;

/** CWBA-969: the AI provider of all assistants, and its one-time import from each assistant's own setting. */
public class AiProvidersTest {

  @Rule
  public TemporaryFolder tmp = new TemporaryFolder();

  private final List<String> audit = new ArrayList<>();

  private static AiSettings openAi( String key ) {
    return new AiSettings( "openai", "gpt-test", "", "", "", key, "import", 1L );
  }

  private static AiProviders.Legacy legacy( String name, AiSettings s, AtomicInteger reads ) {
    return new AiProviders.Legacy() {
      @Override
      public String name() {
        return name;
      }

      @Override
      public AiSettings read() {
        reads.incrementAndGet();
        return s;
      }
    };
  }

  private AiProviders providers( AiProviders.Shared shared, AiProviders.Legacy... legacy ) {
    return new AiProviders( shared, List.of( legacy ), s -> {
      throw new AssertionError( "no call" );
    }, audit::add, () -> 5L );
  }

  @Test
  public void theFirstAssistantSetUpIsImportedOnceInOrderAndLogged() throws Exception {
    AtomicInteger datasets = new AtomicInteger();
    AtomicInteger pipelines = new AtomicInteger();
    AtomicInteger dashboards = new AtomicInteger();
    AiProviders.InMemory shared = new AiProviders.InMemory();
    AiProviders ai = providers( shared,
      legacy( "Datasets", new AiSettings( "gemini", "gemini-test", "", "", "", "", "import", 1L ), datasets ), // no key: not set up
      legacy( "Studio Pipelines", openAi( "test-pipelines-key-0123" ), pipelines ),
      legacy( "Studio Dashboards", new AiSettings( "claude", "claude-opus-5-5", "", "", "", "test-dashboards-key-0123", "import", 1L ),
        dashboards ) );
    try ( LogCapture log = new LogCapture( "org.pentaho" ) ) {
      AiSettings s = ai.current();
      assertEquals( "openai", s.provider() );
      assertEquals( "test-pipelines-key-0123", s.apiKey() );
      String logged = String.join( "\n", log.lines() );
      assertTrue( logged, logged.contains( "the Studio Pipelines assistant's provider (openai, model gpt-test) is now the provider of all assistants" ) );
      assertTrue( logged, logged.contains( "Its own setting is left in place." ) );
      assertFalse( logged, logged.contains( "test-pipelines-key" ) );
    }
    assertEquals( List.of( "ai-providers import from=\"Studio Pipelines\" provider=openai model=\"gpt-test\" result=ok" ), audit );
    assertEquals( 1, datasets.get() );
    assertEquals( 1, pipelines.get() );
    assertEquals( "after the first set up, the others aren't read", 0, dashboards.get() );

    // Once: later reads, and a change, never import again.
    shared.write( AiSettings.none() );
    ai.current();
    ai.current();
    assertEquals( 1, pipelines.get() );
    assertEquals( 1, audit.size() );
  }

  @Test
  public void anExistingSettingIsNeverReplacedByAnImport() {
    AtomicInteger reads = new AtomicInteger();
    AiProviders.InMemory shared = new AiProviders.InMemory( AiSettings.none() ); // saved as "none" by an administrator
    AiProviders ai = providers( shared, legacy( "Datasets", openAi( "test-key-0123456" ), reads ) );
    assertNull( ai.current().provider() );
    assertEquals( 0, reads.get() );
    assertEquals( List.of(), audit );
  }

  @Test
  public void withNothingSetUpNothingIsImported() {
    AtomicInteger reads = new AtomicInteger();
    AiProviders.InMemory shared = new AiProviders.InMemory();
    AiProviders ai = providers( shared, legacy( "Datasets", null, reads ), legacy( "Studio Pipelines", null, reads ) );
    assertNull( ai.current().provider() );
    assertFalse( "nothing written", shared.exists() );
    assertEquals( 2, reads.get() );
    ai.current();
    assertEquals( "tried once", 2, reads.get() );
  }

  @Test
  public void anAssistantThatCantBeReadIsSkipped() {
    AiProviders.InMemory shared = new AiProviders.InMemory();
    AiProviders.Legacy broken = new AiProviders.Legacy() {
      @Override
      public String name() {
        return "Datasets";
      }

      @Override
      public AiSettings read() throws Exception {
        throw new IllegalStateException( "unreadable" );
      }
    };
    AiProviders ai = providers( shared, broken, legacy( "Studio Pipelines", openAi( "test-key-0123456" ), new AtomicInteger() ) );
    assertEquals( "openai", ai.current().provider() );
  }

  @Test
  public void aRepositoryNotReadyYetIsTriedAgain() throws Exception {
    AtomicInteger checks = new AtomicInteger();
    AiProviders.InMemory memory = new AiProviders.InMemory();
    AiProviders.Shared flaky = new AiProviders.Shared() {
      @Override
      public AiSettings read() {
        return memory.read();
      }

      @Override
      public boolean exists() {
        if ( checks.incrementAndGet() == 1 ) {
          throw new IllegalStateException( "not started" );
        }
        return memory.exists();
      }

      @Override
      public void write( AiSettings s ) {
        memory.write( s );
      }
    };
    AiProviders ai = providers( flaky, legacy( "Datasets", openAi( "test-key-0123456" ), new AtomicInteger() ) );
    assertNull( ai.current().provider() );
    assertEquals( "openai", ai.current().provider() );
  }

  // ------------------------------------------------------------------------------------------------
  // Each assistant's own setting, as saved before.

  @Test
  public void datasetsProvidersMapToTheSharedOnes() {
    AssistantSettings d = new AssistantSettings();
    assertNull( "none", LegacySettings.fromDatasets( d ) );
    d.setProvider( AssistantSettings.Provider.CLAUDE );
    d.setApiKey( " test-claude-key-0123 " );
    AiSettings s = LegacySettings.fromDatasets( d );
    assertEquals( "claude", s.provider() );
    assertEquals( "claude-opus-5-5", s.model() );
    assertEquals( "test-claude-key-0123", s.apiKey() );
    assertTrue( s.ready() );

    d.setProvider( AssistantSettings.Provider.AZURE_OPENAI );
    d.setEndpoint( "https://sales.openai.azure.com" );
    d.setDeployment( "sales-gpt" );
    d.setApiVersion( "2024-10-21" );
    s = LegacySettings.fromDatasets( d );
    assertEquals( "azure-openai", s.provider() );
    assertEquals( "sales-gpt", s.deployment() );
    assertTrue( s.ready() );

    d.setProvider( AssistantSettings.Provider.ON_PREM );
    d.setEndpoint( "http://llm.internal/v1" );
    d.setModel( "llama3" );
    d.setApiKey( null );
    s = LegacySettings.fromDatasets( d );
    assertEquals( "openai-compatible", s.provider() );
    assertEquals( "http://llm.internal/v1", s.endpoint() );
    assertTrue( "no key needed on your own endpoint", s.ready() );

    d.setProvider( AssistantSettings.Provider.GEMINI );
    d.setModel( "gemini-test" );
    d.setApiKey( "test-gemini-key-0123" );
    assertEquals( "gemini", LegacySettings.fromDatasets( d ).provider() );
    d.setProvider( AssistantSettings.Provider.OPENAI );
    assertEquals( "openai", LegacySettings.fromDatasets( d ).provider() );
  }

  @Test
  public void pipelinesKeysAreUnsealedWithPipelinesOwnKey() throws Exception {
    Path keyFile = tmp.getRoot().toPath().resolve( "studio-pipelines.key" );
    Secrets secrets = new Secrets( () -> keyFile );
    String sealed = secrets.seal( "test-openai-key-0123", LegacySettings.PIPELINES_PATH + "#openaiKey" );
    assertTrue( Secrets.isSealed( sealed ) );
    ObjectMapper m = new ObjectMapper();
    AiSettings s = LegacySettings.fromPipelines( m.createObjectNode().put( "enabled", true ).put( "provider", "openai" ).put( "model", "gpt-test" )
      .put( "openaiKey", sealed ).put( "anthropicKey", "" ).toString(), secrets );
    assertEquals( "openai", s.provider() );
    assertEquals( "test-openai-key-0123", s.apiKey() );
    assertTrue( s.ready() );

    // Saved before keys were sealed, and before OpenAI was offered: "apiKey" was Claude's.
    s = LegacySettings.fromPipelines( "{\"enabled\":true,\"apiKey\":\"test-claude-key-0123\"}", secrets );
    assertEquals( "claude", s.provider() );
    assertEquals( "claude-opus-5-5", s.model() );
    assertEquals( "test-claude-key-0123", s.apiKey() );

    // Sealed for another field: not used.
    String elsewhere = secrets.seal( "test-other-key-0123", LegacySettings.PIPELINES_PATH + "#anthropicKey" );
    try {
      LegacySettings.fromPipelines( "{\"provider\":\"openai\",\"model\":\"gpt-test\",\"openaiKey\":\"" + elsewhere + "\"}", secrets );
      org.junit.Assert.fail();
    } catch ( RuntimeException expected ) {
      assertFalse( String.valueOf( expected.getMessage() ).contains( "test-other-key" ) );
    }
  }

  @Test
  public void dashboardsFileIsReadAsItIsAndLeftInPlace() throws Exception {
    Path f = tmp.getRoot().toPath().resolve( "widget-assistant.json" );
    String json = "{\"enabled\":true,\"provider\":\"anthropic\",\"model\":\"\",\"anthropicKey\":\"test-claude-key-0123\",\"openaiKey\":\"\"}";
    Files.writeString( f, json, StandardCharsets.UTF_8 );
    AiSettings s = LegacySettings.dashboards( () -> f ).read();
    assertEquals( "claude", s.provider() );
    assertEquals( "claude-opus-5-5", s.model() );
    assertEquals( "test-claude-key-0123", s.apiKey() );
    assertEquals( "left as it was", json, Files.readString( f, StandardCharsets.UTF_8 ) );
    assertNull( "no file", LegacySettings.dashboards( () -> tmp.getRoot().toPath().resolve( "none.json" ) ).read() );
    s = LegacySettings.fromDashboards( "{\"provider\":\"openai\",\"model\":\"gpt-test\",\"anthropicKey\":\"a-key-0123456\",\"openaiKey\":\"test-openai-key-0123\"}" );
    assertEquals( "openai", s.provider() );
    assertEquals( "test-openai-key-0123", s.apiKey() );
  }

  @Test
  public void auditValuesCantForgeALine() {
    assertEquals( "\"a_b_c\"", AiProviders.quote( "a\nb\"c" ) );
  }
}
