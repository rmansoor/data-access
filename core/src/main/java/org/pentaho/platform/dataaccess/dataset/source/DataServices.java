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
package org.pentaho.platform.dataaccess.dataset.source;

import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RemoteSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * A transformation queried live (CWBA-197) through PDI Data Services: its step is a transient data service, one PDI
 * builds from the transformation when queried, so nothing has to be saved in the transformation or the repository.
 * Its name is the table SQL selects from through a Data Services (thin JDBC) connection.
 * <p>
 * Every report query on a live dataset runs the transformation in the server (a dashboard with 8 widgets runs it 8
 * times at once), and PDI Data Services has no per-service concurrency limit this plugin could set: live mode is for
 * small, fast transformations; anything heavier is staged. Who may choose one, and which file versions run, are as
 * for staged runs (DatasetService.requireLiveRunnable).
 */
public final class DataServices {

  private static final String PREFIX = "transient:";

  private DataServices() {
  }

  /**
   * The transient data service of a repository transformation's step: {@code transient:} then the transformation's
   * path (without {@code .ktr}, as the repository names it) and the step, each Base64, separated by a colon.
   */
  public static String serviceName( String transformation, String step ) {
    String path = transformation.trim();
    if ( path.toLowerCase( Locale.ROOT ).endsWith( ".ktr" ) ) {
      path = path.substring( 0, path.length() - 4 );
    }
    return PREFIX + encode( path ) + ":" + encode( step.trim() );
  }

  /** Whether a source is a transformation queried live. */
  public static boolean isLive( Source s ) {
    return s != null && s.getType() == SourceType.FILE && s.getFile() != null && s.getFile().getRemote() != null
      && s.getFile().getRemote().isLive();
  }

  /** The transient data service a live source reads. */
  public static String serviceName( Source s ) {
    RemoteSource r = s.getFile().getRemote();
    return serviceName( r.getTransformation(), r.getStep() );
  }

  /** What a live source is read as: SQL selecting the step's rows from its data service, through its connection. */
  public static Source asQuery( Source s ) {
    Source q = new Source();
    q.setType( SourceType.SQL );
    q.setConnection( s.getFile().getRemote().getDataServiceConnection().trim() );
    q.setSql( "SELECT * FROM \"" + serviceName( s ) + "\"" );
    return q;
  }

  /** A source as it is read: a live one as its query, any other as it is. */
  public static Source readable( Source s ) {
    return isLive( s ) ? asQuery( s ) : s;
  }

  private static String encode( String value ) {
    return Base64.getEncoder().encodeToString( value.getBytes( StandardCharsets.UTF_8 ) );
  }
}
