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

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import java.util.Locale;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * The staging connection settings.xml names, as the server can use it (CWBA-413). New servers load uploaded files into
 * a database of their own, {@value #DATASETS}. A server without that data source (one upgraded from an older zip whose
 * context.xml wasn't changed) keeps loading into {@value #LEGACY}, as before, and says so in its log; once the data
 * source is there, it is used. Any other name is used as written.
 */
public final class StagingDefault {
  private static final Log LOG = LogFactory.getLog( StagingDefault.class );

  /** The database of its own that uploaded files are loaded into. */
  public static final String DATASETS = "Datasets";
  /** Where uploaded files were loaded before CWBA-413: the platform's own database. */
  public static final String LEGACY = "Hibernate";
  private static final long CACHE_MILLIS = 60_000;

  private final Predicate<String> serverHas;
  private final LongSupplier clock;
  private volatile long checked = Long.MIN_VALUE;
  private volatile boolean has;
  private volatile boolean warned;

  public StagingDefault( Predicate<String> serverHas, LongSupplier clock ) {
    this.serverHas = serverHas;
    this.clock = clock;
  }

  private static final StagingDefault PLATFORM = new StagingDefault( PlatformConnectionProvider::serverHas, System::currentTimeMillis );

  /** The platform's: whether the server has the {@value #DATASETS} data source is looked up again every minute. */
  public static String resolve( String configured ) {
    return PLATFORM.of( configured );
  }

  /** The connection to use for what settings.xml names. */
  public String of( String configured ) {
    if ( configured == null || !DATASETS.equals( configured.trim() ) ) {
      return configured;
    }
    long now = clock.getAsLong();
    if ( now - checked >= CACHE_MILLIS || checked == Long.MIN_VALUE ) {
      has = serverHas.test( DATASETS );
      checked = now;
      if ( has ) {
        warned = false;
      }
    }
    if ( has ) {
      return DATASETS;
    }
    if ( !warned ) {
      warned = true;
      LOG.warn( "Uploaded files are loaded into " + LEGACY + ", the server's own database, because the server has no "
        + DATASETS + " data source (jdbc/" + DATASETS + " in META-INF/context.xml). Add it to keep uploaded data apart:"
        + " see docs/datasets-database.md." );
    }
    return LEGACY;
  }

  /** Whether a name is the platform's own database, however written. */
  public static boolean platformDatabase( String name ) {
    if ( name == null ) {
      return false;
    }
    String n = name.trim().toLowerCase( Locale.ROOT );
    int slash = n.lastIndexOf( '/' );
    n = slash >= 0 ? n.substring( slash + 1 ) : n;
    for ( String i : InternalDatabases.NAMES ) {
      if ( i.toLowerCase( Locale.ROOT ).equals( n ) ) {
        return true;
      }
    }
    return n.contains( "audit" );
  }
}
