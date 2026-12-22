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
package org.pentaho.platform.dataaccess.dataset.service;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IUserRoleListService;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Starts the sample dataset installer (CWBA-525) in a thread of its own, as the platform's default content importer
 * does: the plugin's start-up never waits for the repository. Spring's init-method is {@link #start()}.
 *
 * <p>The thread waits until the platform is up and a user has the administrator role (logging that it waits), then
 * installs, and ends. A connection a sample needs may come a little later from the default content: then it waits for
 * that, for up to half an hour, and tries again at the next start.
 */
public class SampleDatasetsStarter {

  private static final Log LOG = LogFactory.getLog( SampleDatasetsStarter.class );
  private Thread thread;

  /** Spring's init-method. */
  public void start() {
    if ( !SampleDatasets.enabled() ) {
      LOG.info( "Sample datasets: off, none are installed (" + SampleDatasets.PROPERTY + "=true installs them)" );
      return;
    }
    thread = new Thread( () -> {
      SampleDatasets installer = new SampleDatasets( new PlatformEnvironment(), new SampleMarker.InRepository(), SampleDatasets.SampleSet.shipped(),
        SampleDatasets::enabled );
      loop( installer::attempt, Thread::sleep, System::currentTimeMillis );
    }, "Helix sample datasets" );
    thread.setDaemon( true );
    thread.start();
  }

  /** Spring's destroy-method. */
  public void stop() {
    if ( thread != null ) {
      thread.interrupt();
      thread = null;
    }
  }

  /** Sleeps; a test's records instead. */
  @FunctionalInterface
  interface Sleeper {
    void sleep( long millis ) throws InterruptedException;
  }

  static final long REPOSITORY_WAIT = 10_000;
  static final long ADMINISTRATOR_WAIT = 30_000;
  static final long CONNECTIONS_FIRST_WAIT = 15_000;
  static final long CONNECTIONS_MAX_WAIT = 120_000;
  static final long CONNECTIONS_GIVE_UP = 30 * 60_000;
  static final int FAILURES_GIVE_UP = 10;
  /** Logged when waiting for an administrator: the first time, then about every ten minutes. */
  static final int ADMINISTRATOR_LOG_EVERY = 20;

  /**
   * Calls {@code attempt} until it is done, waiting as each answer asks. Ends when interrupted. Waiting for the
   * repository or an administrator has no end: the server may be slow to start, or have no administrator yet.
   */
  static void loop( Supplier<SampleDatasets.Outcome> attempt, Sleeper sleeper, LongSupplier now ) {
    int adminWaits = 0;
    int failures = 0;
    long connectionsSince = -1;
    long connectionsWait = CONNECTIONS_FIRST_WAIT;
    try {
      while ( true ) {
        SampleDatasets.Outcome outcome;
        try {
          outcome = attempt.get();
          failures = 0;
        } catch ( RuntimeException e ) {
          failures++;
          LOG.warn( "Sample datasets: an attempt failed (" + failures + " of " + FAILURES_GIVE_UP + "): " + e.getMessage(), e );
          if ( failures >= FAILURES_GIVE_UP ) {
            LOG.warn( "Sample datasets: giving up for this start; the next start tries again" );
            return;
          }
          sleeper.sleep( 60_000 );
          continue;
        }
        switch ( outcome ) {
          case DONE:
          case DISABLED:
            return;
          case WAIT_REPOSITORY:
            sleeper.sleep( REPOSITORY_WAIT );
            break;
          case WAIT_ADMINISTRATOR:
            if ( adminWaits++ % ADMINISTRATOR_LOG_EVERY == 0 ) {
              LOG.warn( "Sample datasets: no user has the administrator role (" + SecureFiles.adminRole()
                + ") yet, so they are not installed. Waiting for one." );
            }
            sleeper.sleep( ADMINISTRATOR_WAIT );
            break;
          case WAIT_CONNECTIONS:
            if ( connectionsSince < 0 ) {
              connectionsSince = now.getAsLong();
              LOG.info( "Sample datasets: waiting for the connections they use (the default content makes them)" );
            } else if ( now.getAsLong() - connectionsSince > CONNECTIONS_GIVE_UP ) {
              LOG.warn( "Sample datasets: the connections they use are still missing after half an hour; the next start tries again" );
              return;
            }
            sleeper.sleep( connectionsWait );
            connectionsWait = Math.min( connectionsWait * 2, CONNECTIONS_MAX_WAIT );
            break;
          default:
            return;
        }
      }
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
    }
  }

  /** The platform: its repository, its role list, its way to run as a user. Nothing here names a user. */
  static final class PlatformEnvironment implements SampleDatasets.Environment {
    @Override
    public boolean repositoryReady() {
      try {
        if ( !PentahoSystem.getInitializedOK() ) {
          return false;
        }
        IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
        return repo != null && SecurityHelper.getInstance().runAsSystem( () -> repo.getFile( "/etc" ) != null );
      } catch ( Exception | LinkageError e ) {
        return false;
      }
    }

    @Override
    public List<String> administrators() {
      try {
        IUserRoleListService users = PentahoSystem.get( IUserRoleListService.class );
        if ( users == null ) {
          return List.of();
        }
        // The repository's role list finds the tenant through the current session; this thread has none, so the lookup
        // runs in the system session (only to read the list: the samples are then made as the administrator found).
        List<String> found = SecurityHelper.getInstance().runAsSystem(
          () -> users.getUsersInRole( null, SecureFiles.adminRole() ) );
        return found == null ? List.of() : found;
      } catch ( Exception e ) {
        LOG.warn( "Sample datasets: the users with the administrator role couldn't be listed: " + e.getMessage() );
        return List.of();
      }
    }

    @Override
    public <T> T runAs( String user, Callable<T> work ) throws Exception {
      return SecurityHelper.getInstance().runAsUser( user, work );
    }

    @Override
    public DatasetService service() {
      return new PlatformDatasetServiceFactory().get();
    }
  }
}
