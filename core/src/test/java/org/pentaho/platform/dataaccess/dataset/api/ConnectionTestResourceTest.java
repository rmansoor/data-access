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

package org.pentaho.platform.dataaccess.dataset.api;

import jakarta.ws.rs.core.Response;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.platform.dataaccess.dataset.service.ConnectionTests;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** POST /data-access/api/v2/connections/test (CWBA-438). */
public class ConnectionTestResourceTest {

  private final ConnectionTests tests = mock( ConnectionTests.class );
  private final ConnectionsResource resource = new ConnectionsResource( () -> null, tests );

  @Test
  public void readsTheBodyTheConsoleSaves() {
    when( tests.test( any() ) ).thenThrow( new DatasetApiException( Code.BUSY, "later" ) );
    Response r = resource.test( "{\"name\":\"Sales\",\"databaseType\":{\"name\":\"Hypersonic\",\"shortName\":\"HYPERSONIC\"},\"accessType\":\"NATIVE\","
      + "\"hostname\":\"db\",\"databasePort\":\"9001\",\"databaseName\":\"sales\",\"username\":\"ann\",\"password\":\"p\",\"extraOptions\":{\"a\":\"b\"},"
      + "\"somethingNew\":true}" );
    ArgumentCaptor<DatabaseConnection> sent = ArgumentCaptor.forClass( DatabaseConnection.class );
    verify( tests ).test( sent.capture() );
    assertEquals( "HYPERSONIC", sent.getValue().getDatabaseType().getShortName() );
    assertEquals( "db", sent.getValue().getHostname() );
    assertEquals( "b", sent.getValue().getExtraOptions().get( "a" ) );
    assertEquals( 429, r.getStatus() );
    assertTrue( String.valueOf( r.getEntity() ).contains( "\"busy\"" ) );
  }

  @Test
  public void aBodyThatIsNotReadableIsRefusedWithoutRepeatingIt() {
    for ( String body : new String[] { null, "", "{\"password\":\"hunter2\",", "{\"password\":\"hunter2\",\"accessType\":\"hunter2\"}" } ) {
      Response r = resource.test( body );
      assertEquals( String.valueOf( body ), 400, r.getStatus() );
      assertFalse( String.valueOf( r.getEntity() ).contains( "hunter2" ) );
    }
    verifyNoInteractions( tests );
  }
}
