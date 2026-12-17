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
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Managing datasets needs Manage Data Sources and Create Content, each alone not enough. */
public class PlatformDatasetPermissionsTest {
  private final java.util.function.BooleanSupplier manage = PlatformDatasetPermissions.manageDataSources;
  private final java.util.function.Predicate<String> allowed = PlatformDatasetPermissions.allowed;

  @After
  public void restore() {
    PlatformDatasetPermissions.manageDataSources = manage;
    PlatformDatasetPermissions.allowed = allowed;
  }

  private static boolean canManage( boolean manageDataSources, boolean createContent ) {
    PlatformDatasetPermissions.manageDataSources = () -> manageDataSources;
    PlatformDatasetPermissions.allowed = a -> createContent && PlatformDatasetPermissions.CREATE_CONTENT.equals( a );
    return new PlatformDatasetPermissions().canManage();
  }

  @Test
  public void bothPermissionsAreNeeded() {
    assertTrue( canManage( true, true ) );
    assertFalse( "Manage Data Sources alone", canManage( true, false ) );
    assertFalse( "Create Content alone", canManage( false, true ) );
    assertFalse( canManage( false, false ) );
  }
}
