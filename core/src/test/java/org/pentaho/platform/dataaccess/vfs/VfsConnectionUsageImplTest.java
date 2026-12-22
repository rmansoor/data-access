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
import org.pentaho.platform.api.vfs.IVfsConnectionUsage;
import org.pentaho.platform.api.vfs.VfsConnectionException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** CWBA-573: what data-access tells the cloud storage plugin, and how it reads the plugin's failures. */
public class VfsConnectionUsageImplTest {

  @Test
  public void theReservedNamesAreThePdiConnectionsNamesAsTheyAre() {
    IVfsConnectionUsage usage = new VfsConnectionUsageImpl( List::of, () -> List.of( "Sales", "etl", "Landing Zone" ) );
    assertEquals( List.of( "Sales", "etl", "Landing Zone" ), usage.reservedNames() );
  }

  /**
   * The plugin compares names ignoring case, so "sales" clashes with the PDI connection "Sales": the set holds the PDI
   * name as it is, and the plugin's check finds it either way. Shown here with the comparison the plugin makes.
   */
  @Test
  public void aNameThatDiffersOnlyInCaseIsFoundByThePluginsCheck() {
    IVfsConnectionUsage usage = new VfsConnectionUsageImpl( List::of, () -> List.of( "Sales" ) );
    assertTrue( usage.reservedNames().contains( "Sales" ) );
    assertTrue( usage.reservedNames().stream().anyMatch( n -> n.equalsIgnoreCase( "sales" ) ) );
    assertFalse( usage.reservedNames().stream().anyMatch( n -> n.equalsIgnoreCase( "sales 2" ) ) );
  }

  @Test
  public void noPdiConnectionsMeansNoReservedNames() {
    assertEquals( List.of(), new VfsConnectionUsageImpl( List::of ).reservedNames() );
    assertEquals( List.of(), new VfsConnectionUsageImpl( List::of, () -> null ).reservedNames() );
    assertEquals( List.of( "a" ), new VfsConnectionUsageImpl( List::of, () -> new ArrayList<>( Arrays.asList( "a", null ) ) ).reservedNames() );
  }

  /** The cloud storage plugin's own class of that name, from its own class loader: data-access goes by the name. */
  static final class Plugin {
    static final class VfsMissing extends VfsConnectionException {
      private static final long serialVersionUID = 1L;

      VfsMissing( String message ) {
        super( Kind.NOT_FOUND, message );
      }
    }
  }

  @Test
  public void aMissingBucketIsToldFromAMissingFolderAlsoWhenThePluginSaysIt() {
    assertTrue( org.pentaho.platform.dataaccess.vfs.VfsMissing.isMissingFolder(
      new VfsConnectionException( VfsConnectionException.Kind.NOT_FOUND, "There is no folder sales." ) ) );
    assertFalse( org.pentaho.platform.dataaccess.vfs.VfsMissing.isMissingFolder(
      new org.pentaho.platform.dataaccess.vfs.VfsMissing( "The bucket does not exist." ) ) );
    assertFalse( org.pentaho.platform.dataaccess.vfs.VfsMissing.isMissingFolder( new Plugin.VfsMissing( "There is no folder sales." ) ) );
    assertFalse( org.pentaho.platform.dataaccess.vfs.VfsMissing.isMissingFolder(
      new VfsConnectionException( VfsConnectionException.Kind.UNAVAILABLE, "The store is down." ) ) );
  }
}
