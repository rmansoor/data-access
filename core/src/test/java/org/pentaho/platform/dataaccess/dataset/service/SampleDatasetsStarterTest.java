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

import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.service.SampleDatasets.Outcome;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** CWBA-525: how long the installer's thread waits for the server, and when it gives up. Instant: the clock is faked. */
public class SampleDatasetsStarterTest {

  /** Sleeps that move a fake clock instead of waiting. */
  private static final class Clock implements SampleDatasetsStarter.Sleeper {
    final List<Long> sleeps = new ArrayList<>();
    long now;

    @Override
    public void sleep( long millis ) {
      sleeps.add( millis );
      now += millis;
    }
  }

  private static Supplier<Outcome> script( Outcome... outcomes ) {
    Iterator<Outcome> it = List.of( outcomes ).iterator();
    return () -> {
      assertTrue( "the loop asked again after it was told it was done", it.hasNext() );
      return it.next();
    };
  }

  @Test
  public void waitsForTheRepositoryThenAnAdministratorThenEnds() {
    Clock clock = new Clock();
    SampleDatasetsStarter.loop( script( Outcome.WAIT_REPOSITORY, Outcome.WAIT_REPOSITORY, Outcome.WAIT_ADMINISTRATOR, Outcome.DONE ), clock, () -> clock.now );
    assertEquals( List.of( SampleDatasetsStarter.REPOSITORY_WAIT, SampleDatasetsStarter.REPOSITORY_WAIT, SampleDatasetsStarter.ADMINISTRATOR_WAIT ),
      clock.sleeps );
  }

  @Test
  public void waitingForAnAdministratorHasNoEnd() {
    Clock clock = new Clock();
    Outcome[] waits = new Outcome[ 501 ];
    java.util.Arrays.fill( waits, Outcome.WAIT_ADMINISTRATOR );
    waits[ 500 ] = Outcome.DONE;
    SampleDatasetsStarter.loop( script( waits ), clock, () -> clock.now );
    assertEquals( "it waited the same, 500 times (over four hours): a server may have no administrator yet", 500, clock.sleeps.size() );
    assertTrue( clock.sleeps.stream().allMatch( s -> s == SampleDatasetsStarter.ADMINISTRATOR_WAIT ) );
  }

  @Test
  public void waitingForConnectionsBacksOffAndGivesUpAfterHalfAnHour() {
    Clock clock = new Clock();
    SampleDatasetsStarter.loop( () -> Outcome.WAIT_CONNECTIONS, clock, () -> clock.now );
    assertEquals( "15 s, 30 s, 1 min, then 2 min at most", List.of( 15_000L, 30_000L, 60_000L, 120_000L ), clock.sleeps.subList( 0, 4 ) );
    assertTrue( clock.sleeps.stream().allMatch( s -> s <= SampleDatasetsStarter.CONNECTIONS_MAX_WAIT ) );
    assertTrue( "it gave up after about half an hour, not at once", clock.now > SampleDatasetsStarter.CONNECTIONS_GIVE_UP );
    assertTrue( "and not much later", clock.now < SampleDatasetsStarter.CONNECTIONS_GIVE_UP + 2 * SampleDatasetsStarter.CONNECTIONS_MAX_WAIT );
  }

  @Test
  public void aFailureIsTriedAgainAfterAMinuteAndLetsUpWhenItWorks() {
    Clock clock = new Clock();
    int[] calls = { 0 };
    SampleDatasetsStarter.loop( () -> {
      if ( calls[ 0 ]++ < 2 ) {
        throw new IllegalStateException( "the repository said no" );
      }
      return Outcome.DONE;
    }, clock, () -> clock.now );
    assertEquals( 3, calls[ 0 ] );
    assertEquals( List.of( 60_000L, 60_000L ), clock.sleeps );
  }

  @Test
  public void aFailureThatNeverEndsGivesUpForThisStartAfterTenTries() {
    Clock clock = new Clock();
    int[] calls = { 0 };
    SampleDatasetsStarter.loop( () -> {
      calls[ 0 ]++;
      throw new IllegalStateException( "always" );
    }, clock, () -> clock.now );
    assertEquals( SampleDatasetsStarter.FAILURES_GIVE_UP, calls[ 0 ] );
    assertEquals( SampleDatasetsStarter.FAILURES_GIVE_UP - 1, clock.sleeps.size() );
  }

  @Test
  public void aSuccessfulAttemptResetsTheCountOfFailures() {
    Clock clock = new Clock();
    int[] calls = { 0 };
    // 9 failures, a wait, 9 failures, done: never ten in a row
    SampleDatasetsStarter.loop( () -> {
      int n = calls[ 0 ]++;
      if ( n == 9 ) {
        return Outcome.WAIT_REPOSITORY;
      }
      if ( n == 19 ) {
        return Outcome.DONE;
      }
      throw new IllegalStateException( "no" );
    }, clock, () -> clock.now );
    assertEquals( 20, calls[ 0 ] );
  }

  @Test
  public void switchedOffEndsAtOnceWithoutWaiting() {
    Clock clock = new Clock();
    SampleDatasetsStarter.loop( script( Outcome.DISABLED ), clock, () -> clock.now );
    assertEquals( List.of(), clock.sleeps );
  }

  @Test
  public void aStopEndsTheWaitAndKeepsTheInterrupt() {
    int[] calls = { 0 };
    SampleDatasetsStarter.loop( () -> {
      calls[ 0 ]++;
      return Outcome.WAIT_ADMINISTRATOR;
    }, millis -> {
      throw new InterruptedException();
    }, () -> 0L );
    assertEquals( "it asked once, was interrupted while waiting, and stopped", 1, calls[ 0 ] );
    assertTrue( "the interrupt is kept for whoever called", Thread.interrupted() );
    assertFalse( Thread.currentThread().isInterrupted() );
  }
}
