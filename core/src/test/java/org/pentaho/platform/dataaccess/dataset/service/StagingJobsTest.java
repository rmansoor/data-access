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
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.StagedTable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class StagingJobsTest {

  private final StagingJobs jobs = new StagingJobs( 2 );

  private static void await( StagingJobs.Job job ) throws InterruptedException {
    for ( int i = 0; i < 500 && job.getState() == StagingJobs.State.RUNNING; i++ ) {
      Thread.sleep( 10 );
    }
  }

  @Test
  public void runsOneLoadPerDatasetAndReportsProgressAndTheOutcome() throws Exception {
    CountDownLatch release = new CountDownLatch( 1 );
    CountDownLatch progressed = new CountDownLatch( 1 );
    StagingJobs.Job job = jobs.start( "orders", progress -> {
      progress.read( 3000 );
      progress.loaded( 2000 );
      progressed.countDown();
      try {
        release.await( 5, TimeUnit.SECONDS );
      } catch ( InterruptedException e ) {
        throw new IllegalStateException( e );
      }
      return Map.entry( new StagedTable( "Staging", "DS_ORDERS_1", 3000, List.of(), List.of() ), "7" );
    } );
    assertTrue( progressed.await( 5, TimeUnit.SECONDS ) );
    assertEquals( StagingJobs.State.RUNNING, job.getState() );
    assertEquals( 3000, job.getRowsRead() );
    assertEquals( 2000, job.getRowsLoaded() );
    try {
      jobs.start( "orders", p -> {
        throw new AssertionError( "a second load started" );
      } );
      fail( "two loads of one dataset" );
    } catch ( DatasetApiException e ) {
      assertEquals( Code.ALREADY_EXISTS, e.getCode() );
    }

    release.countDown();
    await( job );
    assertEquals( StagingJobs.State.SUCCEEDED, job.getState() );
    assertEquals( "7", job.getVersion() );
    assertEquals( 3000, job.getRowsLoaded() );
    assertNotNull( job.getFinished() );
    assertEquals( job, jobs.last( "orders" ) );

    // As the API writes it: ISO timestamps, the table, no error.
    com.fasterxml.jackson.databind.JsonNode json = org.pentaho.platform.dataaccess.dataset.DatasetJson.mapper()
      .readTree( org.pentaho.platform.dataaccess.dataset.DatasetJson.mapper().writeValueAsString( job ) );
    assertEquals( "SUCCEEDED", json.get( "state" ).asText() );
    assertTrue( json.get( "started" ).asText().matches( "20\\d\\d-\\d\\d-\\d\\dT.*Z" ) );
    assertTrue( json.get( "finished" ).asText().endsWith( "Z" ) );
    assertEquals( "DS_ORDERS_1", json.at( "/table/table" ).asText() );
    assertEquals( "7", json.get( "version" ).asText() );
    assertNull( "no error when it succeeded", json.get( "error" ) );
  }

  @Test
  public void stopsWhenCancelledAndReportsFailures() throws Exception {
    CountDownLatch started = new CountDownLatch( 1 );
    StagingJobs.Job job = jobs.start( "orders", progress -> {
      started.countDown();
      for ( int i = 0; i < 500; i++ ) {
        if ( progress.cancelled() ) {
          throw new CsvStager.Cancelled();
        }
        sleep();
      }
      fail( "never cancelled" );
      return null;
    } );
    assertTrue( started.await( 5, TimeUnit.SECONDS ) );
    jobs.cancel( "orders" );
    await( job );
    assertEquals( StagingJobs.State.CANCELLED, job.getState() );

    StagingJobs.Job failed = jobs.start( "orders", p -> {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source", "The file could not be read", null, null );
    } );
    await( failed );
    assertEquals( StagingJobs.State.FAILED, failed.getState() );
    assertEquals( "source-failed", failed.getError().getCode() );
    assertEquals( "source", failed.getError().getPath() );
    assertNull( jobs.last( "other" ) );
  }

  private static void sleep() {
    try {
      Thread.sleep( 10 );
    } catch ( InterruptedException e ) {
      throw new IllegalStateException( e );
    }
  }


  /**
   * A pool thread is reused across users' loads, and the platform's session and Spring's security context are
   * inherited thread-locals: each load must run as the user who started it, never the one whose load made the thread.
   */
  @Test
  public void eachLoadRunsAsTheUserWhoStartedItOnAReusedThread() throws Exception {
    String strategy = org.springframework.security.core.context.SecurityContextHolder.getContextHolderStrategy().getClass().getName();
    org.springframework.security.core.context.SecurityContextHolder.setStrategyName(
      org.springframework.security.core.context.SecurityContextHolder.MODE_INHERITABLETHREADLOCAL );
    StagingJobs one = new StagingJobs( 1 ); // one thread: the second load reuses the first's
    try {
      List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
      for ( String user : List.of( "admin", "suzy" ) ) {
        // each request has a context of its own, as the platform's filters give it
        org.springframework.security.core.context.SecurityContextHolder.setContext( new org.springframework.security.core.context.SecurityContextImpl(
          new org.springframework.security.authentication.UsernamePasswordAuthenticationToken( user, "x", List.of(
            new org.springframework.security.core.authority.SimpleGrantedAuthority( "admin".equals( user ) ? "Administrator" : "Power User" ) ) ) ) );
        org.pentaho.platform.engine.core.system.PentahoSessionHolder.setSession(
          new org.pentaho.platform.engine.core.system.StandaloneSession( user ) );
        CountDownLatch done = new CountDownLatch( 1 );
        one.start( "ds-" + user, progress -> {
          seen.add( org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName() + "/"
            + org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getAuthorities().iterator().next()
            + "/" + org.pentaho.platform.engine.core.system.PentahoSessionHolder.getSession().getName() );
          done.countDown();
          return Map.entry( new StagedTable( "Staging", "T", 1, List.of(), List.of() ), "1" );
        } );
        assertTrue( done.await( 5, TimeUnit.SECONDS ) );
      }
      assertEquals( List.of( "admin/Administrator/admin", "suzy/Power User/suzy" ), seen );
      // and the thread is left with no one's context after a load
      CountDownLatch after = new CountDownLatch( 1 );
      List<Object> left = new java.util.concurrent.CopyOnWriteArrayList<>();
      org.springframework.security.core.context.SecurityContextHolder.clearContext();
      org.pentaho.platform.engine.core.system.PentahoSessionHolder.removeSession();
      one.start( "ds-anonymous", progress -> {
        left.add( String.valueOf( org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication() ) );
        left.add( String.valueOf( org.pentaho.platform.engine.core.system.PentahoSessionHolder.getSession() ) );
        after.countDown();
        return Map.entry( new StagedTable( "Staging", "T", 1, List.of(), List.of() ), "1" );
      } );
      assertTrue( after.await( 5, TimeUnit.SECONDS ) );
      assertEquals( List.of( "null", "null" ), left );
    } finally {
      org.springframework.security.core.context.SecurityContextHolder.clearContext();
      org.pentaho.platform.engine.core.system.PentahoSessionHolder.removeSession();
      org.springframework.security.core.context.SecurityContextHolder.setStrategyName(
        strategy.contains( "Inheritable" ) ? org.springframework.security.core.context.SecurityContextHolder.MODE_INHERITABLETHREADLOCAL
          : org.springframework.security.core.context.SecurityContextHolder.MODE_THREADLOCAL );
    }
  }
}
