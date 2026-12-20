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

/**
 * CWBA-516: why a dataset's source couldn't be read (a sample, a profile, a preview, a fetch, a load or a reload). The
 * caller gets the reason in the answer; this puts it in pentaho.log too, so administrators see it. Its own logger, at
 * WARN, because the server logs org.pentaho at ERROR only: the platform's log4j2.xml lists it.
 */
public final class SourceFailures {

  /** The logger's name, as log4j2.xml lists it. */
  public static final String LOGGER = "org.pentaho.platform.dataaccess.dataset.SourceFailures";
  private static final Log LOG = LogFactory.getLog( LOGGER );
  /** Where the lines go: the log; tests look at them here. */
  static volatile java.util.function.BiConsumer<String, Throwable> sink = ( text, cause ) -> {
    if ( cause == null ) {
      LOG.warn( text );
    } else {
      LOG.warn( text, cause );
    }
  };

  private SourceFailures() {
  }

  /**
   * Logs a refused read of the source, with what the caller was told; the cause's stack only when it isn't one of ours.
   *
   * @param op what was asked: sample, profile, preview, fetch, load, reload
   */
  public static void refused( String op, String datasetId, DatasetApiException e ) {
    if ( !isSourceProblem( e.getCode() ) ) {
      return;
    }
    String text = "Dataset " + datasetId + ": the " + op + " was refused (" + e.getCode().wire()
      + ( e.getPath() == null || e.getPath().isEmpty() ? "" : " at " + e.getPath() ) + "): " + e.getMessage();
    Throwable cause = e.getCause();
    sink.accept( text, cause == null || cause instanceof DatasetApiException ? null : cause );
  }

  /** Logs a failure that has no API code (a reload that couldn't fetch its file, for instance). */
  public static void failed( String op, String datasetId, Throwable e ) {
    if ( e instanceof DatasetApiException ) {
      refused( op, datasetId, (DatasetApiException) e );
    } else {
      sink.accept( "Dataset " + datasetId + ": the " + op + " failed: " + e.getMessage(), e );
    }
  }

  /** The source, not the request, was the problem: it couldn't be read, or it isn't complete yet. */
  static boolean isSourceProblem( DatasetApiException.Code code ) {
    return code == DatasetApiException.Code.SOURCE_FAILED || code == DatasetApiException.Code.VALIDATION_FAILED;
  }
}
