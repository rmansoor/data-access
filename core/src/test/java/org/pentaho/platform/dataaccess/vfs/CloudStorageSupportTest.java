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

import org.junit.Test;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionStore.InRepository.Migration;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** CWBA-573: the upgrade data-access runs when it starts waits for the repository, runs once, and never fails the start. */
public class CloudStorageSupportTest {

  @Test
  public void waitsForTheRepositoryThenUpgradesOnce() {
    AtomicInteger checks = new AtomicInteger();
    AtomicInteger runs = new AtomicInteger();
    List<Long> slept = new ArrayList<>();
    Migration done = CloudStorageSupport.upgrade( () -> checks.incrementAndGet() > 3, () -> {
      runs.incrementAndGet();
      return Migration.MOVED;
    }, slept::add );
    assertEquals( Migration.MOVED, done );
    assertEquals( 1, runs.get() );
    assertEquals( List.of( CloudStorageSupport.WAIT, CloudStorageSupport.WAIT, CloudStorageSupport.WAIT ), slept );
  }

  @Test
  public void aFailedUpgradeIsLoggedAndLeftToTheFirstUse() {
    assertNull( CloudStorageSupport.upgrade( () -> true, () -> {
      throw new IllegalStateException( "The VFS connections could not be read" );
    }, ms -> { } ) );
  }

  /** The platform's refusal, by its simple name (data-access doesn't link against it). */
  static final class SystemFolderRefusedException extends RuntimeException {
    SystemFolderRefusedException() {
      super( "Only the system and administrators may use /etc/datasets/secure/vfs-connections.json." );
    }
  }

  /** On a fresh server the repository refuses the system under /etc until its users and roles are set up. */
  @Test
  public void aRefusalWhileTheServerStartsIsWaitedOut() {
    AtomicInteger runs = new AtomicInteger();
    List<Long> slept = new ArrayList<>();
    Migration done = CloudStorageSupport.upgrade( () -> true, () -> {
      if ( runs.incrementAndGet() < 3 ) {
        throw new IllegalStateException( "The VFS connections could not be read", new SystemFolderRefusedException() );
      }
      return Migration.NOTHING_TO_MOVE;
    }, slept::add );
    assertEquals( Migration.NOTHING_TO_MOVE, done );
    assertEquals( 3, runs.get() );
    assertEquals( List.of( CloudStorageSupport.WAIT, CloudStorageSupport.WAIT ), slept );
  }

  @Test
  public void aRefusalThatLastsIsGivenUpOn() {
    AtomicInteger runs = new AtomicInteger();
    assertNull( CloudStorageSupport.upgrade( () -> true, () -> {
      runs.incrementAndGet();
      throw new SystemFolderRefusedException();
    }, ms -> { } ) );
    assertEquals( CloudStorageSupport.GIVE_UP, runs.get() );
  }

  @Test
  public void givesUpWaitingWithoutUpgrading() {
    AtomicInteger runs = new AtomicInteger();
    AtomicInteger sleeps = new AtomicInteger();
    assertNull( CloudStorageSupport.upgrade( () -> false, () -> {
      runs.incrementAndGet();
      return Migration.MOVED;
    }, ms -> sleeps.incrementAndGet() ) );
    assertEquals( 0, runs.get() );
    assertEquals( CloudStorageSupport.GIVE_UP, sleeps.get() );
  }

  @Test
  public void endsWhenInterrupted() {
    AtomicInteger runs = new AtomicInteger();
    assertNull( CloudStorageSupport.upgrade( () -> false, () -> {
      runs.incrementAndGet();
      return Migration.MOVED;
    }, ms -> {
      throw new InterruptedException();
    } ) );
    assertEquals( 0, runs.get() );
    Thread.interrupted(); // clear the flag the upgrade set again
  }
}
