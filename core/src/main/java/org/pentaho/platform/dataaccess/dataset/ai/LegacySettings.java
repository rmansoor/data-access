/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.ai;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.studio.common.ai.AiSettings;
import org.pentaho.studio.common.secrets.Secrets;
import org.pentaho.studio.pdi.AdminOnly;

/**
 * The assistants' own provider settings from before the shared one (CWBA-969), read for the one-time import and never
 * changed: Datasets ({@code /etc/datasets/secure/assistant.json}), Studio Pipelines ({@code /etc/studio-pipelines/
 * assistant.json}, keys sealed with its own key) and Studio Dashboards ({@code system/studio-dashboards-settings/
 * widget-assistant.json}; Dashboards keeps its own file until CWBA-967 moves it to the shared, sealed setting).
 */
public final class LegacySettings {

  static final ObjectMapper JSON = new ObjectMapper();
  static final String DEFAULT_CLAUDE_MODEL = "claude-opus-5-5";
  static final String IMPORTED = "import";

  static final String PIPELINES_FOLDER = "/etc/studio-pipelines";
  static final String PIPELINES_PATH = PIPELINES_FOLDER + "/assistant.json";
  static final String DASHBOARDS_FILE = "system/studio-dashboards-settings/widget-assistant.json";

  private LegacySettings() {
  }

  /** The Datasets modeling assistant's provider (CWBA-79, CWBA-751), or null when it has none. */
  public static AiProviders.Legacy datasets( Supplier<AssistantSettings> settings ) {
    return legacy( "Datasets", () -> fromDatasets( settings.get() ) );
  }

  static AiSettings fromDatasets( AssistantSettings d ) {
    if ( d == null ) {
      return null;
    }
    String key = text( d.getApiKey() );
    String model = text( d.getModel() );
    String endpoint = text( d.getEndpoint() );
    switch ( d.getProvider() ) {
      case CLAUDE:
        return settings( "claude", model.isEmpty() ? DEFAULT_CLAUDE_MODEL : model, "", "", "", key );
      case OPENAI:
        return settings( "openai", model, "", "", "", key );
      case GEMINI:
        return settings( "gemini", model, "", "", "", key );
      case AZURE_OPENAI:
        return settings( "azure-openai", "", endpoint, text( d.getDeployment() ), text( d.getApiVersion() ), key );
      case ON_PREM:
        return settings( "openai-compatible", model, endpoint, "", "", key );
      default:
        return null;
    }
  }

  /** Studio Pipelines' assistant (CWDI-211): trusted only while its file and folder are administrators-only. */
  public static AiProviders.Legacy pipelines( Supplier<IUnifiedRepository> repository, Supplier<Secrets> secrets ) {
    return legacy( "Studio Pipelines", () -> SecurityHelper.getInstance().runAsSystem( () -> {
      IUnifiedRepository repo = repository.get();
      RepositoryFile f = repo.getFile( PIPELINES_PATH );
      RepositoryFile folder = repo.getFile( PIPELINES_FOLDER );
      if ( f == null || folder == null ) {
        return null;
      }
      String role = AdminOnly.adminRole();
      if ( !AdminOnly.isAdminOnly( repo.getAcl( f.getId() ), role ) || !AdminOnly.isAdminOnly( repo.getAcl( folder.getId() ), role ) ) {
        return null;
      }
      try ( InputStream in = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
        return fromPipelines( new String( in.readAllBytes(), StandardCharsets.UTF_8 ), secrets.get() );
      }
    } ) );
  }

  /** Pipelines' settings: provider "anthropic" (the default) or "openai", a key for each, sealed against their field. */
  static AiSettings fromPipelines( String json, Secrets secrets ) throws Exception {
    JsonNode n = JSON.readTree( json );
    boolean openai = "openai".equals( n.path( "provider" ).asText( "" ) );
    String field = openai ? "openaiKey" : "anthropicKey";
    String stored = n.path( field ).asText( "" );
    if ( stored.isEmpty() && !openai ) {
      // saved before OpenAI was offered: the key was "apiKey"
      stored = n.path( "apiKey" ).asText( "" );
    }
    String key = Secrets.isSealed( stored ) ? secrets.unseal( stored, PIPELINES_PATH + "#" + field ) : stored;
    String model = n.path( "model" ).asText( "" ).strip();
    return settings( openai ? "openai" : "claude", model.isEmpty() && !openai ? DEFAULT_CLAUDE_MODEL : model, "", "", "", key );
  }

  /** Studio Dashboards' widget assistant (CWBA-207): its administrators' file on the server. */
  public static AiProviders.Legacy dashboards( Supplier<Path> file ) {
    return legacy( "Studio Dashboards", () -> {
      Path f = file.get();
      return f == null || !Files.isRegularFile( f ) ? null : fromDashboards( Files.readString( f, StandardCharsets.UTF_8 ) );
    } );
  }

  /** Dashboards' settings: provider "anthropic" or "openai", a key for each. */
  static AiSettings fromDashboards( String json ) throws Exception {
    JsonNode n = JSON.readTree( json );
    boolean openai = "openai".equals( n.path( "provider" ).asText( "" ) );
    String key = openai ? n.path( "openaiKey" ).asText( "" ) : n.path( "anthropicKey" ).asText( n.path( "apiKey" ).asText( "" ) );
    String model = n.path( "model" ).asText( "" ).strip();
    return settings( openai ? "openai" : "claude", model.isEmpty() && !openai ? DEFAULT_CLAUDE_MODEL : model, "", "", "", key.strip() );
  }

  /** The server's Dashboards settings file. */
  public static Path dashboardsFile() {
    return Path.of( PentahoSystem.getApplicationContext().getSolutionPath( DASHBOARDS_FILE ) );
  }

  private static AiSettings settings( String provider, String model, String endpoint, String deployment, String apiVersion, String key ) {
    return new AiSettings( provider, model, endpoint, deployment, apiVersion, key == null ? "" : key, IMPORTED, System.currentTimeMillis() );
  }

  private static String text( String s ) {
    return s == null ? "" : s.strip();
  }

  private interface Reader {
    AiSettings read() throws Exception;
  }

  private static AiProviders.Legacy legacy( String name, Reader reader ) {
    return new AiProviders.Legacy() {
      @Override
      public String name() {
        return name;
      }

      @Override
      public AiSettings read() throws Exception {
        return reader.read();
      }
    };
  }
}
