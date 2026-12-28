/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.ai;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.common.ai.AiSettings;
import org.pentaho.studio.common.ai.AiSettingsStore;
import org.pentaho.studio.common.ai.Chat;
import org.pentaho.studio.common.ai.ChatProvider;
import org.pentaho.studio.common.ai.ProviderError;
import org.pentaho.studio.common.ai.Providers;

/**
 * The AI provider shared by all assistants (CWBA-969): Datasets, Studio Pipelines and Studio Dashboards. One setting,
 * studio-common's {@link AiSettingsStore} ({@code /etc/studio-common/ai-providers.json}, administrators only, keys
 * sealed), which the Console's Administration, AI providers page reads and changes through data-access, the one plugin
 * every server has.
 *
 * <p>The first time it is read and no shared setting exists, the first assistant with a provider set up is imported:
 * Datasets, then Studio Pipelines, then Studio Dashboards. Their own settings are left as they are. The import, each
 * save and each test are written to the audit logger: who, the provider and the model, never a key.
 */
public class AiProviders {

  private static final Log LOG = LogFactory.getLog( AiProviders.class );

  /** The audit lines go to their own logger, in the shape of the VFS audit lines. */
  public static final String AUDIT_LOGGER = "org.pentaho.platform.ai.audit";

  /** Where the shared setting is kept; studio-common's store on a server, in memory in tests. */
  public interface Shared {
    AiSettings read() throws Exception;

    boolean exists() throws Exception;

    void write( AiSettings s ) throws Exception;

    /** Why the setting can't be used, if so; null otherwise. */
    default String problem() {
      return null;
    }
  }

  /** An assistant's own provider setting from before CWBA-966/968, for the one-time import. */
  public interface Legacy {
    /** For logs and the audit: "Datasets", "Studio Pipelines" or "Studio Dashboards". */
    String name();

    /** Its provider as a shared setting, or null when it has none set up. */
    AiSettings read() throws Exception;
  }

  /** The repository's store: {@code /etc/studio-common/ai-providers.json}. */
  public static Shared repository() {
    AiSettingsStore store = new AiSettingsStore();
    return new Shared() {
      @Override
      public AiSettings read() throws Exception {
        return store.read();
      }

      @Override
      public boolean exists() throws Exception {
        return store.exists();
      }

      @Override
      public void write( AiSettings s ) throws Exception {
        store.write( s );
      }

      @Override
      public String problem() {
        return store.problem();
      }
    };
  }

  /** In memory, nothing saved: for tests and for a data-access outside a server. */
  public static final class InMemory implements Shared {
    private AiSettings saved;

    public InMemory() {
    }

    public InMemory( AiSettings saved ) {
      this.saved = saved;
    }

    @Override
    public synchronized AiSettings read() {
      return saved == null ? AiSettings.none() : saved;
    }

    @Override
    public synchronized boolean exists() {
      return saved != null;
    }

    @Override
    public synchronized void write( AiSettings s ) {
      saved = s;
    }
  }

  private final Shared shared;
  private final List<Legacy> legacy;
  private final Function<AiSettings, ChatProvider> providers;
  private final Consumer<String> audit;
  private final LongSupplier clock;
  private volatile boolean importChecked;

  public AiProviders( Shared shared, List<Legacy> legacy ) {
    this( shared, legacy, Providers::open, line -> LogFactory.getLog( AUDIT_LOGGER ).info( line ), System::currentTimeMillis );
  }

  public AiProviders( Shared shared, List<Legacy> legacy, Function<AiSettings, ChatProvider> providers, Consumer<String> audit,
                      LongSupplier clock ) {
    this.shared = shared;
    this.legacy = List.copyOf( legacy );
    this.providers = providers;
    this.audit = audit;
    this.clock = clock;
  }

  /** In memory with no import: what tests and a plain data-access start with. */
  public static AiProviders inMemory() {
    return new AiProviders( new InMemory(), List.of(), Providers::open, line -> { }, System::currentTimeMillis );
  }

  /** The shared setting now, after the one-time import; with the keys, so for the server's own use only. */
  public AiSettings current() {
    importOnce();
    try {
      return shared.read();
    } catch ( Exception e ) {
      LOG.warn( "The AI provider setting couldn't be read: " + e.getMessage() );
      return AiSettings.none();
    }
  }

  /** The provider client for a setting that is set up. */
  public ChatProvider open( AiSettings s ) {
    return providers.apply( s );
  }

  /** Why the shared setting can't be used, if so. */
  public String problem() {
    return shared.problem();
  }

  /**
   * The first time, when no shared setting exists: the first assistant with a provider set up becomes the shared
   * setting. Once a setting exists, or after one try in this server's life, it isn't looked at again.
   */
  synchronized void importOnce() {
    if ( importChecked ) {
      return;
    }
    try {
      if ( shared.exists() ) {
        importChecked = true;
        return;
      }
    } catch ( Exception e ) {
      // The repository isn't ready yet: try again on the next read.
      LOG.debug( "The AI provider setting couldn't be checked yet: " + e.getMessage() );
      return;
    }
    importChecked = true;
    for ( Legacy l : legacy ) {
      AiSettings s;
      try {
        s = l.read();
      } catch ( Exception e ) {
        LOG.warn( "The " + l.name() + " assistant's own provider setting couldn't be read for the import: " + e.getMessage() );
        continue;
      }
      if ( s == null || !s.ready() ) {
        continue;
      }
      try {
        shared.write( s );
      } catch ( Exception e ) {
        LOG.warn( "The " + l.name() + " assistant's provider couldn't be saved as the shared AI provider: " + e.getMessage() );
        audit.accept( "ai-providers import from=" + quote( l.name() ) + " provider=" + s.provider() + " result=failed" );
        return;
      }
      LOG.info( "AI providers: the " + l.name() + " assistant's provider (" + s.provider() + ", model " + shownModel( s ) + ") is now the "
        + "provider of all assistants, saved in " + AiSettingsStore.PATH + ". Its own setting is left in place." );
      audit.accept( "ai-providers import from=" + quote( l.name() ) + " provider=" + s.provider() + " model=" + quote( shownModel( s ) )
        + " result=ok" );
      return;
    }
    LOG.info( "AI providers: no assistant had a provider set up, so nothing was imported." );
  }

  /** What the Console shows: the setting without its keys, and why it can't be used, if so. */
  public Map<String, Object> view() {
    AiSettings s = current();
    Map<String, Object> v = new LinkedHashMap<>( s.view() );
    String problem = shared.problem();
    if ( problem != null ) {
      v.put( "problem", problem );
    }
    return v;
  }

  /** Saves an administrator's change; refused (IllegalArgumentException) when it doesn't hold together. */
  public Map<String, Object> save( JsonNode change, String user ) throws Exception {
    AiSettings before = current();
    AiSettings next = before.with( change, user, clock.getAsLong() );
    shared.write( next );
    String key = next.apiKey().equals( before.apiKey() ) ? "kept" : next.apiKey().isEmpty() ? "cleared" : "changed";
    LOG.info( "AI providers: " + user + " saved " + ( next.provider() == null ? "no provider" : next.provider() + ", model " + shownModel( next ) ) );
    audit.accept( "ai-providers save by=" + quote( user ) + " provider=" + next.provider() + " model=" + quote( shownModel( next ) ) + " key=" + key
      + " result=ok" );
    return view();
  }

  /** The outcome of the Test button: whether the provider answered, and its words (never a key) when it didn't. */
  public record Test( boolean ok, String error ) {
  }

  /** The setting as entered, not saved (a key left out is the saved one), tried with one small call. */
  public Test test( JsonNode change, String user ) {
    AiSettings s;
    try {
      s = current().with( change, user, clock.getAsLong() );
    } catch ( IllegalArgumentException e ) {
      return new Test( false, e.getMessage() );
    }
    if ( s.provider() == null ) {
      return new Test( false, "Choose an AI provider to test." );
    }
    if ( !s.ready() ) {
      return new Test( false, "Not set up completely: " + String.join( ", ", s.missing() ) + " missing." );
    }
    Test t;
    try {
      providers.apply( s ).chat( new Chat.Request( "This is a connection test. Answer with the single word OK.",
        List.of( new Chat.User( "Test" ) ), List.of(), 256, Chat.Effort.LOW, null ) );
      t = new Test( true, null );
    } catch ( ProviderError e ) {
      t = new Test( false, e.getMessage() );
    } catch ( RuntimeException e ) {
      t = new Test( false, withoutSecrets( org.pentaho.platform.dataaccess.dataset.assistant.Models.safeMessage( e, s.apiKey() ), s ) );
    }
    audit.accept( "ai-providers test by=" + quote( user ) + " provider=" + s.provider() + " model=" + quote( shownModel( s ) ) + " result="
      + ( t.ok() ? "ok" : "failed" ) );
    return t;
  }

  /** A message with every secret of the setting taken out, at most 300 characters. */
  public static String withoutSecrets( String m, AiSettings s ) {
    String out = m == null ? "" : m;
    for ( String secret : s.secrets() ) {
      if ( secret != null && secret.length() >= 4 ) {
        out = out.replace( secret, "[key]" );
      }
    }
    return out.length() > 300 ? out.substring( 0, 300 ) + "…" : out;
  }

  private static String shownModel( AiSettings s ) {
    Object m = s.summary().get( "model" );
    return m == null ? "" : m.toString();
  }

  /** A value for an audit line: quoted, with control characters and quotes replaced, so it can't forge another line. */
  static String quote( String s ) {
    return "\"" + ( s == null ? "" : s.replaceAll( "[\\p{Cntrl}\"]", "_" ) ) + "\"";
  }
}
