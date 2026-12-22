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

package org.pentaho.platform.dataaccess.datasource.utils;

import java.util.HashMap;
import java.util.Map;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.ConnectorSecrets;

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
    if ( isConnector( connection ) || ConnectorSecrets.isSealed( connection.getPassword() ) ) {
      connection.setPassword( null );
    }
    Map<String, String> attributes = connection.getAttributes();
    if ( attributes != null && attributes.values().stream().anyMatch( ConnectorSecrets::isSealed ) ) {
      // a copy: the map may be shared with the connection the server keeps
      Map<String, String> shown = new HashMap<>( attributes );
      shown.replaceAll( ( name, value ) -> ConnectorSecrets.isSealed( value ) ? "" : value );
      connection.setAttributes( shown );
    }
    return connection;
  }
}
