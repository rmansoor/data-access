/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.NoSuchElementException;

/** CWBA-1377: what an imported model's connection answers when it can't be opened says why. */
public class InternalDatabasesModelReasonTest {

  private static InternalDatabases with( ConnectionProvider provider ) {
    return new InternalDatabases( provider, () -> null, System::currentTimeMillis );
  }

  @Test
  public void aConnectionThatOpensIsAccepted() throws Exception {
    String url = "jdbc:hsqldb:mem:model" + java.util.UUID.randomUUID();
    // the server's own names open nothing here, so the ordinary one is not mistaken for one of them
    InternalDatabases databases = with( name -> {
      if ( InternalDatabases.NAMES.contains( name ) ) {
        throw new NoSuchElementException( name );
      }
      return DriverManager.getConnection( url, "SA", "" );
    } );
    assertNull( databases.modelReason( "mine" ) );
  }

  @Test
  public void aNameTheServerDoesNotKnowIsSaidToBeUnknown() {
    String reason = with( name -> {
      throw new NoSuchElementException( "No connection named \"" + name + "\"" );
    } ).modelReason( "SampleData" );
    assertEquals( "The server has no connection named \"SampleData\"; create it first, or name another connection", reason );
  }

  @Test
  public void aConnectionThatCannotBeOpenedIsSaidToHaveBadSettings() {
    String reason = with( name -> {
      throw new SQLException( "invalid authorization specification - not found: SA2", "28000" );
    } ).modelReason( "mine" );
    assertEquals( "The connection \"mine\" can't be opened with its saved settings; check its URL, user name and password", reason );
    assertTrue( !reason.contains( "SA2" ) );
  }

  @Test
  public void aMissingDriverKeepsTheDriversMessage() {
    String reason = with( name -> {
      throw new DriverUnavailableException( "The connection \"mine\" can't load its JDBC driver", null );
    } ).modelReason( "mine" );
    assertEquals( "The connection \"mine\" can't be checked: The connection \"mine\" can't load its JDBC driver", reason );
  }

  @Test
  public void aProviderThatGivesNothingCannotBeChecked() {
    Connection none = null;
    assertEquals( "The connection \"mine\" can't be checked right now", with( name -> none ).modelReason( "mine" ) );
  }
}
