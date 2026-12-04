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
package org.pentaho.platform.dataaccess.dataset.model;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The Kettle database type a connection's JDBC product name maps to. */
public class PlatformModelPublisherDialectTest {

  @Test
  public void mapsProductNamesToKettleTypes() {
    assertEquals( "GENERIC", PlatformModelPublisher.dialect( null ) );
    assertEquals( "Hypersonic", PlatformModelPublisher.dialect( "HSQL Database Engine" ) );
    assertEquals( "MSSQLNATIVE", PlatformModelPublisher.dialect( "Microsoft SQL Server" ) );
    // CWBA-197: PDI Data Services' thin driver reports "PDI"; its Kettle type is the plugin's.
    assertEquals( "KettleThin", PlatformModelPublisher.dialect( "PDI" ) );
    assertEquals( "PostgreSQL", PlatformModelPublisher.dialect( "PostgreSQL" ) );
  }
}
