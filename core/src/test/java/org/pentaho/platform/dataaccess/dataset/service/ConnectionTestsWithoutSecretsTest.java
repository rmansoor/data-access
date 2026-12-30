/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;
import static org.mockito.Mockito.when;

import java.util.Set;
import java.util.TreeMap;
import org.junit.Test;
import org.pentaho.database.dialect.GenericDatabaseDialect;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.DatabaseType;
import org.pentaho.platform.api.data.IConnectorDialect;
import org.pentaho.platform.api.data.IConnectorSecrets;
import org.pentaho.platform.dataaccess.datasource.utils.ConnectionSecretsMask;

import java.util.List;

/**
 * CWBA-1285: with nothing on the server providing {@link IConnectorSecrets}, a connector connection is refused (fail
 * closed), and the message names the missing interface.
 */
public class ConnectionTestsWithoutSecretsTest {

  private static DatabaseConnection connection() {
    DatabaseConnection c = new DatabaseConnection();
    c.setName( "Sales" );
    c.setDatabaseType( new DatabaseType( "H2 (test connector)", "CONNECTOR_H2", List.of( DatabaseAccessType.NATIVE ), -1, "" ) );
    c.setAccessType( DatabaseAccessType.NATIVE );
    c.setDatabaseName( "sales" );
    c.setUsername( "ann" );
    c.setPassword( "typed" );
    c.setAttributes( new TreeMap<>() );
    c.setExtraOptions( new TreeMap<>() );
    return c;
  }

  @Test
  public void testingAConnectorConnectionIsRefusedAndNamesTheMissingInterface() {
    GenericDatabaseDialect dialect = mock( GenericDatabaseDialect.class,
      withSettings().extraInterfaces( IConnectorDialect.class ) );
    when( ( (IConnectorDialect) dialect ).secretProperties() ).thenReturn( Set.of( "password" ) );
    DatasetPermissions permissions = new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true;
      }
    };
    ConnectionTests tests = new ConnectionTests( permissions, name -> null, null, 1_000, c -> dialect );

    IllegalStateException e = assertThrows( IllegalStateException.class, () -> tests.test( connection() ) );
    assertTrue( e.getMessage(), e.getMessage().contains( IConnectorSecrets.class.getName() ) );
  }

  @Test
  public void maskingAConnectionIsRefusedAndNamesTheMissingInterface() {
    IllegalStateException e = assertThrows( IllegalStateException.class, () -> ConnectionSecretsMask.mask( connection() ) );
    assertTrue( e.getMessage(), e.getMessage().contains( IConnectorSecrets.class.getName() ) );
  }
}
