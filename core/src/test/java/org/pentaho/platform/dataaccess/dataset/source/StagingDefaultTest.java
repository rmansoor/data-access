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

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-413: settings.xml's Datasets, on servers with and without that data source. */
public class StagingDefaultTest {

  @Test
  public void datasetsIsUsedWhenTheServerHasIt() {
    StagingDefault d = new StagingDefault( name -> name.equals( "Datasets" ), () -> 0 );
    assertEquals( "Datasets", d.of( "Datasets" ) );
    assertEquals( "Datasets", d.of( " Datasets " ) );
  }

  @Test
  public void aServerWithoutItKeepsLoadingIntoHibernateUntilItIsAdded() {
    AtomicBoolean has = new AtomicBoolean( false );
    AtomicLong clock = new AtomicLong( 1_000 );
    List<String> asked = new ArrayList<>();
    StagingDefault d = new StagingDefault( name -> {
      asked.add( name );
      return has.get();
    }, clock::get );
    assertEquals( "Hibernate", d.of( "Datasets" ) );
    has.set( true );
    clock.addAndGet( 30_000 );
    assertEquals( "looked up once a minute, not on every load", "Hibernate", d.of( "Datasets" ) );
    assertEquals( 1, asked.size() );
    clock.addAndGet( 30_000 );
    assertEquals( "Datasets", d.of( "Datasets" ) );
  }

  @Test
  public void anyOtherNameIsUsedAsWritten() {
    StagingDefault d = new StagingDefault( name -> {
      throw new AssertionError( "not looked up" );
    }, () -> 0 );
    assertEquals( "Hibernate", d.of( "Hibernate" ) );
    assertEquals( "Warehouse", d.of( "Warehouse" ) );
    assertNull( d.of( null ) );
  }

  @Test
  public void theServersOwnDatabasesAreKnownHoweverWritten() {
    for ( String own : List.of( "Hibernate", "hibernate", "Quartz", "java:comp/env/jdbc/jackrabbit", "jdbc/Hibernate", "Audit",
      "pentaho_operations_mart", "PDI_Operations_Mart", "live_logging_info" ) ) {
      assertTrue( own, StagingDefault.platformDatabase( own ) );
    }
    for ( String other : List.of( "Datasets", "SampleData", "Warehouse" ) ) {
      assertFalse( other, StagingDefault.platformDatabase( other ) );
    }
    assertFalse( StagingDefault.platformDatabase( null ) );
  }
}
