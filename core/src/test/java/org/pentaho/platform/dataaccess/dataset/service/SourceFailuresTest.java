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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-516: a refused read of a dataset's source is logged with its reason. */
public class SourceFailuresTest {
  private final List<String> lines = new ArrayList<>();
  private final List<Throwable> causes = new ArrayList<>();
  private BiConsumer<String, Throwable> before;

  @Before
  public void capture() {
    before = SourceFailures.sink;
    SourceFailures.sink = ( text, cause ) -> {
      lines.add( text );
      causes.add( cause );
    };
  }

  @After
  public void restore() {
    SourceFailures.sink = before;
  }

  @Test
  public void aSourceThatCantBeReadIsLoggedWithWhatTheCallerWasTold() {
    java.io.IOException io = new java.io.IOException( "Single line found" );
    SourceFailures.refused( "sample", "product-data-set", new DatasetApiException( DatasetApiException.Code.SOURCE_FAILED, "source",
      "Line 3 of the file can't be read: Single line found", null, io ) );
    assertEquals( List.of( "Dataset product-data-set: the sample was refused (source-failed at source): Line 3 of the file can't be "
      + "read: Single line found" ), lines );
    assertEquals( io, causes.get( 0 ) );
  }

  @Test
  public void anIncompleteSourceIsLoggedWithoutAStack() {
    SourceFailures.refused( "load", "orders", new DatasetApiException( DatasetApiException.Code.VALIDATION_FAILED, "source.file.path",
      "The source's file.path is required", null, null ) );
    assertTrue( lines.get( 0 ), lines.get( 0 ).contains( "the load was refused (validation-failed at source.file.path)" ) );
    assertNull( causes.get( 0 ) );
  }

  @Test
  public void requestsThatAreNotAboutTheSourceAreNotLogged() {
    SourceFailures.refused( "sample", "orders", new DatasetApiException( DatasetApiException.Code.FORBIDDEN, "", "No", null, null ) );
    SourceFailures.refused( "sample", "orders", new DatasetApiException( DatasetApiException.Code.NOT_FOUND, "", "No", null, null ) );
    assertEquals( List.of(), lines );
  }

  @Test
  public void aReloadThatCouldntFetchItsFileIsLogged() {
    RuntimeException e = new IllegalStateException( "bucket gone" );
    SourceFailures.failed( "reload", "orders", e );
    assertEquals( "Dataset orders: the reload failed: bucket gone", lines.get( 0 ) );
    assertNotNull( causes.get( 0 ) );
  }
}
