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
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * The modeling assistant's settings (CWBA-79), an administrator's to change. On by default with no language model: the
 * rule-based suggestions then read the dataset on the server and send nothing anywhere. A model adds business
 * descriptions and a plain-words explanation: Claude (an API key; data leaves the server) or an OpenAI-compatible
 * endpoint on the customer's own network (Ollama, vLLM… for air-gapped servers).
 */
@JsonInclude( JsonInclude.Include.NON_NULL )
@JsonIgnoreProperties( ignoreUnknown = true )
@JsonPropertyOrder( { "enabled", "provider", "model", "endpoint", "apiKey" } )
public class AssistantSettings {

  public enum Provider {
    /** Rules only: nothing leaves the server. */
    NONE,
    /** Anthropic's Claude API: column names, types, statistics and a few values are sent to it. */
    CLAUDE,
    /** An OpenAI-compatible chat completions endpoint the customer runs. */
    ON_PREM
  }

  /** The Claude model when none is set. */
  public static final String DEFAULT_CLAUDE_MODEL = "claude-opus-5-5";

  private boolean enabled = true;
  private Provider provider = Provider.NONE;
  private String model;
  /** For ON_PREM: the base URL, such as http://llm.internal:11434/v1. */
  private String endpoint;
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

  public String getApiKey() {
    return apiKey;
  }

  public void setApiKey( String apiKey ) {
    this.apiKey = apiKey;
  }

  /** The settings as an API shows them: the key left out, only whether there is one. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "enabled", "provider", "model", "endpoint", "apiKeySet", "sendsData" } )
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

    public boolean isApiKeySet() {
      return s.getApiKey() != null && !s.getApiKey().isBlank();
    }

    /** Whether suggestions send anything outside the server (Claude). */
    public boolean isSendsData() {
      return s.isEnabled() && s.getProvider() == Provider.CLAUDE;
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

  /** In the repository at {@code /etc/datasets/assistant.json}, written and read as the system. */
  public static final class InRepository implements Store {
    static final String PATH = DatasetPaths.ROOT + "/assistant.json";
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
        IUnifiedRepository repo = repository.get();
        RepositoryFile file = repo.getFile( PATH );
        if ( file == null ) {
          return new AssistantSettings();
        }
        try ( InputStream in = repo.getDataForRead( file.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
          return MAPPER.readValue( in, AssistantSettings.class );
        }
      } );
    }

    @Override
    public void set( AssistantSettings settings ) {
      asSystem( () -> {
        IUnifiedRepository repo = repository.get();
        SimpleRepositoryFileData data = new SimpleRepositoryFileData( new ByteArrayInputStream( MAPPER.writeValueAsBytes( settings ) ),
          StandardCharsets.UTF_8.name(), "application/json" );
        RepositoryFile file = repo.getFile( PATH );
        if ( file != null ) {
          repo.updateFile( file, data, "Change the modeling assistant's settings" );
          return null;
        }
        RepositoryFile root = repo.getFile( DatasetPaths.ROOT );
        if ( root == null ) {
          root = repo.createFolder( repo.getFile( "/etc" ).getId(), new RepositoryFile.Builder( "datasets" ).folder( true ).build(),
            "Create the datasets folder" );
        }
        repo.createFile( root.getId(), new RepositoryFile.Builder( "assistant.json" ).build(), data,
          "Save the modeling assistant's settings" );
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
