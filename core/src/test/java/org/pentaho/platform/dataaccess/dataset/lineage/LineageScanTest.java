/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.lineage;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.LocalTime;
import java.util.Collections;

import org.junit.After;
import org.junit.Test;

/** CWBA-759: one lineage scan per server, stopped with the plugin. */
public class LineageScanTest {

  private static Lineage lineage() {
    LineageFiles none = new LineageFiles() {
      public java.util.List<File> list() {
        return Collections.emptyList();
      }

      public byte[] read( String path ) {
        return new byte[ 0 ];
      }

      public boolean visible( String path ) {
        return false;
      }
    };
    return new Lineage( none, new LineageIndex.InMemory() );
  }

  @After
  public void stop() {
    Lineage.stopScans();
  }

  @Test
  public void manyDatasetServicesShareOneScanThatStopsWithThePlugin() {
    assertFalse( Lineage.scanning() );
    lineage().scanNightly( LocalTime.of( 2, 0 ) );
    lineage().scanNightly( LocalTime.of( 2, 0 ) );
    assertTrue( Lineage.scanning() );
    Lineage.stopScans();
    assertFalse( Lineage.scanning() );
    lineage().scanNightly( LocalTime.of( 2, 0 ) ); // loaded again
    assertTrue( Lineage.scanning() );
  }
}
