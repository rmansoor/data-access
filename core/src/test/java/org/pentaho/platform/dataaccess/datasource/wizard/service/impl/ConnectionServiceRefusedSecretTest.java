/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.wizard.service.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.lang.reflect.Constructor;

import org.junit.Test;
import org.pentaho.platform.dataaccess.datasource.wizard.service.ConnectionServiceException;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.ConnectorSecrets;

/** CWBA-801: a saved secret the repository won't keep is the sender's to fix (422), not a server error. */
public class ConnectionServiceRefusedSecretTest {

  private static RuntimeException refused( String message ) throws Exception {
    // the repository makes these; its constructor isn't public
    Constructor<ConnectorSecrets.Refused> c = ConnectorSecrets.Refused.class.getDeclaredConstructor( String.class );
    c.setAccessible( true );
    return c.newInstance( message );
  }

  @Test
  public void aRefusedSecretAnywhereInTheCausesIs422WithItsMessage() throws Exception {
    Exception wrapped = new RuntimeException( "wrapper", refused( "type password again" ) );
    try {
      ConnectionServiceImpl.refusedSecret( wrapped );
      fail( "a refused secret was let through" );
    } catch ( ConnectionServiceException e ) {
      assertEquals( 422, e.getStatusCode() );
      assertEquals( "type password again", e.getMessage() );
    }
  }

  @Test
  public void otherFailuresAreLeftToTheServerError() throws Exception {
    ConnectionServiceImpl.refusedSecret( new IllegalArgumentException( "something else" ) );
    ConnectionServiceImpl.refusedSecret( new RuntimeException( "outer", new IllegalStateException( "inner" ) ) );
  }
}
