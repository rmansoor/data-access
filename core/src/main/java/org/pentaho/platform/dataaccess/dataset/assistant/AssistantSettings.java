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

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * The modeling assistant's settings (CWBA-79), an administrator's to change. On by default with no language model: the
 * rule-based suggestions then read the dataset on the server and send nothing anywhere. A model adds business
 * descriptions and a plain-words explanation: Claude, OpenAI, Azure OpenAI or Gemini (an API key; data leaves the server),
 * or another OpenAI-compatible endpoint (on the customer's own network, such as Ollama or vLLM for air-gapped servers,
 * or a hosted one such as Mistral, Groq or OpenRouter). CWBA-751 added OpenAI, Azure OpenAI and Gemini.
 */
@JsonInclude( JsonInclude.Include.NON_NULL )
@JsonIgnoreProperties( ignoreUnknown = true )
@JsonPropertyOrder( { "enabled", "provider", "model", "endpoint", "deployment", "apiVersion", "apiKey" } )
public class AssistantSettings {

  public enum Provider {
    /** Rules only: nothing leaves the server. */
    NONE,
    /** Anthropic's Claude API: column names, types, statistics and a few values are sent to it. */
    CLAUDE,
    /**
     * Another OpenAI-compatible chat completions endpoint: one the customer runs, or a hosted one (Mistral, Groq,
     * OpenRouter…). The name stays for the settings saved before CWBA-751.
     */
    ON_PREM,
    /** OpenAI's API: a key and a model. */
    OPENAI,
    /** Azure OpenAI: the resource's endpoint, a deployment, an API version and a key. */
    AZURE_OPENAI,
    /** Google's Gemini API: a key and a model. */
    GEMINI;

    /** Whether the provider is outside the customer's network, so suggestions send column facts to it. */
    public boolean sendsData() {
      return this == CLAUDE || this == OPENAI || this == AZURE_OPENAI || this == GEMINI;
    }

    /** Whether it can't work without a key. */
    public boolean needsKey() {
      return sendsData();
    }
  }

  /** The Claude model when none is set. */
  public static final String DEFAULT_CLAUDE_MODEL = "claude-opus-5-5";

  private boolean enabled = true;
  private Provider provider = Provider.NONE;
  private String model;
  /** For ON_PREM: the base URL, such as http://llm.internal:11434/v1; for AZURE_OPENAI: https://NAME.openai.azure.com. */
  private String endpoint;
  /** For AZURE_OPENAI: the deployment's name (it says the model). */
  private String deployment;
  /** For AZURE_OPENAI: the API version, such as 2024-10-21. */
  private String apiVersion;
  /** Kept in the repository's /etc (administrators and the system only); never returned. */
  private String apiKey;

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled( boolean enabled ) {
    this.enabled = enabled;
  }

  public Provider getProvider() {
    return provider == null ? Provider.NONE : provider;
  }

  public void setProvider( Provider provider ) {
    this.provider = provider;
  }

  public String getModel() {
    return model;
  }

  public void setModel( String model ) {
    this.model = model;
  }

  public String getEndpoint() {
    return endpoint;
  }

  public void setEndpoint( String endpoint ) {
    this.endpoint = endpoint;
  }

  public String getDeployment() {
    return deployment;
  }

  public void setDeployment( String deployment ) {
    this.deployment = deployment;
  }

  public String getApiVersion() {
    return apiVersion;
  }

  public void setApiVersion( String apiVersion ) {
    this.apiVersion = apiVersion;
  }

  public String getApiKey() {
    return apiKey;
  }

  public void setApiKey( String apiKey ) {
    this.apiKey = apiKey;
  }

  /** The settings as an API shows them: the key left out, only whether there is one. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "enabled", "provider", "model", "endpoint", "deployment", "apiVersion", "apiKeySet", "sendsData" } )
  public static final class View {
    private final AssistantSettings s;

    public View( AssistantSettings s ) {
      this.s = s;
    }

    public boolean isEnabled() {
      return s.isEnabled();
    }

    public Provider getProvider() {
      return s.getProvider();
    }

    public String getModel() {
      return s.getProvider() == Provider.CLAUDE && ( s.getModel() == null || s.getModel().isBlank() ) ? DEFAULT_CLAUDE_MODEL : s.getModel();
    }

    public String getEndpoint() {
      return s.getEndpoint();
    }

    public String getDeployment() {
      return s.getDeployment();
    }

    public String getApiVersion() {
      return s.getApiVersion();
    }

    public boolean isApiKeySet() {
      return s.getApiKey() != null && !s.getApiKey().isBlank();
    }

    /** Whether suggestions send anything outside the server (Claude, OpenAI, Azure OpenAI, Gemini). */
    public boolean isSendsData() {
      return s.isEnabled() && s.getProvider().sendsData();
    }
  }

  /** Where the settings are kept. */
  public interface Store {
    AssistantSettings get();

    void set( AssistantSettings settings );
  }

  public static final class InMemory implements Store {
    private AssistantSettings settings = new AssistantSettings();

    @Override
    public synchronized AssistantSettings get() {
      return copy( settings );
    }

    @Override
    public synchronized void set( AssistantSettings settings ) {
      this.settings = copy( settings );
    }
  }

  /**
   * In the repository at {@code /etc/datasets/secure/assistant.json} (administrator-only, checked before use; see
   * {@link SecureFiles}), the API key encrypted; written and read as the system. One saved at the old path,
   * {@code /etc/datasets/assistant.json}, is read until the next save moves it.
   */
  public static final class InRepository implements Store {
    static final String NAME = "assistant.json";
    static final String LEGACY_PATH = DatasetPaths.ROOT + "/assistant.json";
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public AssistantSettings get() {
      return asSystem( () -> {
        String json;
        try {
          json = SecureFiles.read( repository.get(), NAME, LEGACY_PATH );
        } catch ( IllegalStateException untrusted ) {
          return new AssistantSettings(); // off, with no key, until an administrator saves the settings again
        }
        if ( json == null ) {
          return new AssistantSettings();
        }
        AssistantSettings s = MAPPER.readValue( json, AssistantSettings.class );
        s.setApiKey( SecureFiles.unseal( s.getApiKey() ) );
        return s;
      } );
    }

    @Override
    public void set( AssistantSettings settings ) {
      asSystem( () -> {
        AssistantSettings stored = copy( settings );
        stored.setApiKey( SecureFiles.seal( settings.getApiKey() ) );
        SecureFiles.write( repository.get(), NAME, MAPPER.writeValueAsBytes( stored ), "Change the modeling assistant's settings",
          LEGACY_PATH );
        return null;
      } );
    }

    private static <T> T asSystem( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( DatasetApiException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new DatasetApiException( DatasetApiException.Code.INTERNAL, "", "The modeling assistant's settings could not be read or "
          + "written", null, e );
      }
    }
  }

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static AssistantSettings copy( AssistantSettings s ) {
    return MAPPER.convertValue( s, AssistantSettings.class );
  }
}
