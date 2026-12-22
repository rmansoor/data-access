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

package org.pentaho.platform.dataaccess.secure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.engine.security.ISecureSettings;
import org.pentaho.platform.api.engine.security.ISecureSettingsProvider;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/**
 * The secure settings handles data-access grants to other plugins (CWBA-573). It alone decides which plugin gets a
 * handle and which file the handle reaches; the only grant is the cloud storage plugin's connections file. Values are
 * sealed and opened with data-access's own key ({@link CloudSecrets}), which never leaves this class.
 */
public final class SecureSettingsGrants implements ISecureSettingsProvider {

  /** The cloud storage plugin (helix-cloud-storage). */
  public static final String CLOUD_STORAGE = "helix-cloud-storage";

  /** The files the handles reach, by name, each kept administrator-only. */
  public interface Files {
    /** The file's text, or null when there is none. */
    String read( String name ) throws IOException;

    void write( String name, byte[] content ) throws IOException;

    boolean delete( String name ) throws IOException;
  }

  /**
   * One grant: the file, how a stored secret is found in it, and what each secret is bound to when sealed.
   *
   * @param contextPrefix the binding is this, then {@code <entry id>/<field>}
   */
  record Grant( String file, String contextPrefix ) {
  }

  /**
   * The VFS connections: {@code vfs-connections.json} (CWBA-392), secrets bound as they always were
   * ({@code cloud-connection/<id>/<field>}), so that the stored values open as they are.
   */
  static final Map<String, Grant> GRANTS = Map.of( CLOUD_STORAGE,
    new Grant( VfsConnectionStore.InRepository.NAME, "cloud-connection/" ) );

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final Files files;
  private final CloudSecrets secrets;
  private final Runnable beforeFirstUse;
  private volatile boolean ready;

  /**
   * @param beforeFirstUse runs once before a handle first reads, writes or opens anything: the former connections file
   *                       is moved over ({@link org.pentaho.platform.dataaccess.vfs.VfsMigration}), so a plugin never
   *                       needs it. Not when the handle is given out: plugins ask for it while the server starts, when
   *                       the repository may not let the system in yet; until it has run, it runs again at each use.
   */
  public SecureSettingsGrants( Files files, CloudSecrets secrets, Runnable beforeFirstUse ) {
    this.files = files;
    this.secrets = secrets;
    this.beforeFirstUse = beforeFirstUse;
  }

  @Override
  public Optional<ISecureSettings> forPlugin( String pluginId ) {
    Grant g = pluginId == null ? null : GRANTS.get( pluginId );
    if ( g == null ) {
      return Optional.empty();
    }
    return Optional.of( new Handle( pluginId, g ) );
  }

  /** Runs {@code beforeFirstUse} if it hasn't run yet; a failure is passed on, and the next use tries again. */
  private void beforeUse() {
    if ( !ready ) {
      synchronized ( this ) {
        if ( !ready ) {
          beforeFirstUse.run();
          ready = true;
        }
      }
    }
  }

  private final class Handle implements ISecureSettings {
    private final String pluginId;
    private final Grant grant;

    Handle( String pluginId, Grant grant ) {
      this.pluginId = pluginId;
      this.grant = grant;
    }

    @Override
    public String pluginId() {
      return pluginId;
    }

    @Override
    public Optional<byte[]> read() throws IOException {
      beforeUse();
      String text = files.read( grant.file() );
      return text == null ? Optional.empty() : Optional.of( text.getBytes( StandardCharsets.UTF_8 ) );
    }

    @Override
    public void write( byte[] content ) throws IOException {
      beforeUse();
      files.write( grant.file(), content );
    }

    @Override
    public boolean delete() throws IOException {
      beforeUse();
      return files.delete( grant.file() );
    }

    @Override
    public String seal( String entryId, String field, String plain ) {
      return secrets.seal( plain, context( entryId, field ) );
    }

    @Override
    public Optional<String> open( String entryId, String field ) throws IOException {
      beforeUse();
      String text = files.read( grant.file() );
      if ( text == null || entryId == null || field == null ) {
        return Optional.empty();
      }
      JsonNode stored = null;
      for ( JsonNode c : MAPPER.readTree( text ).path( "connections" ) ) {
        if ( entryId.equals( c.path( "id" ).asText( null ) ) ) {
          stored = c.path( "secrets" ).get( field );
          break;
        }
      }
      if ( stored == null || !stored.isTextual() || stored.asText().isEmpty() ) {
        return Optional.empty();
      }
      try {
        return Optional.of( secrets.unseal( stored.asText(), context( entryId, field ) ) );
      } catch ( CloudSecrets.Unreadable e ) {
        // Only the message, and whether the key is locked (CloudSecrets.SecretKeyLocked): nothing of the crypto
        throw new IllegalStateException( e.getMessage(), e.getCause() instanceof CloudSecrets.SecretKeyLocked ? e.getCause() : null );
      }
    }

    private String context( String entryId, String field ) {
      if ( entryId == null || entryId.isBlank() || field == null || field.isBlank() ) {
        throw new IllegalArgumentException( "A secret needs an entry id and a field" );
      }
      return grant.contextPrefix() + entryId + "/" + field;
    }
  }
}
