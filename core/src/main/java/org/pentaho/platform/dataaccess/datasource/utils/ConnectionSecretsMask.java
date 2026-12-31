/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.datasource.utils;

import java.util.HashMap;
import java.util.Map;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.platform.api.data.IConnectorSecrets;
import org.pentaho.platform.engine.core.system.PentahoSystem;

/**
 * What a connection's secrets look like in an API answer (CWBA-620): never there. A connector connection's password and
 * every stored (encrypted) setting are emptied; the client leaves them empty to keep the saved ones. Every endpoint that
 * returns a connection calls this last, after its own password handling.
 */
public final class ConnectionSecretsMask {

  private ConnectionSecretsMask() {
  }

  /** Whether the connection's type comes from a connector plugin. */
  public static boolean isConnector( IDatabaseConnection connection ) {
    String type = connection == null || connection.getDatabaseType() == null ? null : connection.getDatabaseType().getShortName();
    return type != null && type.startsWith( "CONNECTOR_" );
  }

  /** Empties the secrets of {@code connection} in place and returns it. */
  public static <C extends IDatabaseConnection> C mask( C connection ) {
    if ( connection == null ) {
      return null;
    }
    IConnectorSecrets secrets = PentahoSystem.required( IConnectorSecrets.class );
    if ( isConnector( connection ) || secrets.isSealed( connection.getPassword() ) ) {
      connection.setPassword( null );
    }
    Map<String, String> attributes = connection.getAttributes();
    if ( attributes != null && attributes.values().stream().anyMatch( secrets::isSealed ) ) {
      // a copy: the map may be shared with the connection the server keeps
      Map<String, String> shown = new HashMap<>( attributes );
      shown.replaceAll( ( name, value ) -> secrets.isSealed( value ) ? "" : value );
      connection.setAttributes( shown );
    }
    return connection;
  }
}
