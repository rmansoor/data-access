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
package org.pentaho.platform.dataaccess.vfs;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoObjectRegistration;
import org.pentaho.platform.api.engine.security.ISecureSettingsProvider;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.vfs.IVfsConnectionUsage;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * What data-access gives the helix-cloud-storage plugin (CWBA-573), which manages the VFS connections and publishes
 * {@code IVfsConnectionService} since they moved out of data-access. Wired by the plugin's Spring context
 * ({@code init-method="register"}, eager: nothing asks for this bean).
 * <ul>
 *   <li>{@link ISecureSettingsProvider}: the handle to {@code vfs-connections.json} and its secrets;</li>
 *   <li>{@link IVfsConnectionUsage}: which datasets read from a connection, and the names PDI connections take;</li>
 *   <li>the one-time upgrade of the former cloud connections file (CWBA-367) to {@code vfs-connections.json}
 *   ({@link VfsConnectionStore.InRepository#migrate}), which the plugin doesn't do.</li>
 * </ul>
 *
 * <p><b>When the upgrade runs.</b> In a thread of its own, as soon as the platform is up and the repository is there
 * (the plugin's start-up never waits for the repository). The plugin reads the file on every request, so a request
 * that comes earlier only finds no connections for that moment; and no plugin gets the secure settings handle before
 * the upgrade has run, since the handle runs it first too ({@code SecureSettingsGrants}). Both run the same
 * {@code migrate}, which does it once: the second finds the file there and changes nothing.
 */
public class CloudStorageSupport {
  private static final Log LOG = LogFactory.getLog( CloudStorageSupport.class );
  static final long WAIT = 10_000;
  /** About an hour of waiting for the repository; a later start, or the first use, does the upgrade then. */
  static final int GIVE_UP = 360;

  private final Supplier<DatasetService> service;
  private IPentahoObjectRegistration secureSettings;
  private IPentahoObjectRegistration usage;
  private Thread upgrade;

  public CloudStorageSupport( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /** Spring's init-method. */
  public void register() {
    try {
      DatasetService datasets = service.get();
      secureSettings = PentahoSystem.registerObject( datasets.secureSettings(), ISecureSettingsProvider.class );
      usage = PentahoSystem.registerObject( datasets.vfsUsage(), IVfsConnectionUsage.class );
    } catch ( RuntimeException | LinkageError e ) {
      LOG.error( "The secure settings and connection usage services couldn't be registered: the cloud storage plugin has no connections", e );
    }
    upgrade = new Thread( () -> upgrade( CloudStorageSupport::repositoryReady, () -> new VfsConnectionStore.InRepository().migrate(),
      Thread::sleep ), "Helix VFS connections upgrade" );
    upgrade.setDaemon( true );
    upgrade.start();
  }

  /** Spring's destroy-method. */
  public void unregister() {
    for ( IPentahoObjectRegistration r : new IPentahoObjectRegistration[] { secureSettings, usage } ) {
      if ( r != null ) {
        r.remove();
      }
    }
    secureSettings = null;
    usage = null;
    if ( upgrade != null ) {
      upgrade.interrupt();
      upgrade = null;
    }
  }

  /** Sleeps; a test's records instead. */
  @FunctionalInterface
  interface Sleeper {
    void sleep( long millis ) throws InterruptedException;
  }

  /**
   * Waits until {@code ready}, then runs {@code migrate}. While the server is still starting the repository may refuse
   * the system itself under /etc (its users and roles aren't set up yet on a fresh server): that is waited out as well,
   * quietly. Any other failure is logged and nothing else is tried: the first use of the connections tries again. Ends
   * when interrupted.
   *
   * @return what the upgrade did, or null when it didn't run
   */
  static VfsConnectionStore.InRepository.Migration upgrade( BooleanSupplier ready, Supplier<VfsConnectionStore.InRepository.Migration> migrate,
                                                           Sleeper sleeper ) {
    try {
      for ( int i = 0; ; i++ ) {
        if ( i >= GIVE_UP ) {
          LOG.warn( "The repository still doesn't let the system in: the former cloud connections are moved at their first use instead" );
          return null;
        }
        if ( ready.getAsBoolean() ) {
          try {
            VfsConnectionStore.InRepository.Migration done = migrate.get();
            LOG.debug( "The VFS connections upgrade: " + done );
            return done;
          } catch ( RuntimeException | LinkageError e ) {
            if ( !refusedWhileStarting( e ) ) {
              LOG.error( "The former cloud connections couldn't be moved to " + VfsConnectionStore.InRepository.NAME
                + " now; nothing was changed, and their first use tries again", e );
              return null;
            }
            LOG.debug( "The repository doesn't let the system in yet (the server is starting); the VFS connections upgrade waits" );
          }
        }
        sleeper.sleep( WAIT );
      }
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  /** The platform's refusal of the system under /etc while it starts, named so that data-access needn't link against it. */
  static final String SYSTEM_FOLDER_REFUSED = "SystemFolderRefusedException";

  /** Whether the repository refused the system itself: the server hasn't set up its users and roles yet. */
  static boolean refusedWhileStarting( Throwable e ) {
    for ( Throwable t = e; t != null; t = t.getCause() ) {
      if ( SYSTEM_FOLDER_REFUSED.equals( t.getClass().getSimpleName() ) ) {
        return true;
      }
    }
    return false;
  }

  private static boolean repositoryReady() {
    try {
      return PentahoSystem.getInitializedOK() && PentahoSystem.get( IUnifiedRepository.class ) != null;
    } catch ( RuntimeException | LinkageError e ) {
      return false;
    }
  }
}
