/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.datasource.utils;

import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.di.core.variables.VariableSpace;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Helpers for database connections.
 */
public final class DatabaseConnectionUtils {

  private DatabaseConnectionUtils() {
  }

  /**
   * Replaces Kettle variables ({@code ${NAME}}, {@code %%NAME%%}, {@code $[hex]}) in the parts of the connection
   * used to open it: host, port, database name, user name, password, SQL Server instance, Informix server name and
   * the values of the extra options and attributes. The connection is changed in place; the name, id, type and
   * every other setting stay as they are. Variables that are not set stay as written.
   * Nothing happens when the connection or the variable space is null.
   */
  public static void applyEnvironmentSubstitution( IDatabaseConnection connection, VariableSpace variables ) {
    if ( connection == null || variables == null ) {
      return;
    }
    substitute( connection.getHostname(), connection::setHostname, variables );
    substitute( connection.getDatabasePort(), connection::setDatabasePort, variables );
    substitute( connection.getDatabaseName(), connection::setDatabaseName, variables );
    substitute( connection.getUsername(), connection::setUsername, variables );
    substitute( connection.getPassword(), connection::setPassword, variables );
    substitute( connection.getInformixServername(), connection::setInformixServername, variables );
    Map<String, String> extraOptions = connection.getExtraOptions();
    // The model's DatabaseConnection keeps the SQL Server instance among the extra options (and can't read it when
    // there are none). Read it before the options change and set it after, so it is substituted once.
    String instance = extraOptions == null && connection instanceof DatabaseConnection
      ? null : connection.getSQLServerInstance();
    if ( extraOptions != null ) {
      connection.setExtraOptions( substituteValues( extraOptions, variables ) );
    }
    substitute( instance, connection::setSQLServerInstance, variables );
    Map<String, String> attributes = connection.getAttributes();
    if ( attributes != null ) {
      connection.setAttributes( substituteValues( attributes, variables ) );
    }
  }

  private static void substitute( String text, Consumer<String> setter, VariableSpace variables ) {
    if ( text != null ) {
      setter.accept( variables.environmentSubstitute( text ) );
    }
  }

  // a new map with the same keys in the same order; the old map may be shared or unmodifiable
  private static Map<String, String> substituteValues( Map<String, String> values, VariableSpace variables ) {
    Map<String, String> result = new LinkedHashMap<>();
    for ( Map.Entry<String, String> entry : values.entrySet() ) {
      String value = entry.getValue();
      result.put( entry.getKey(), value == null ? null : variables.environmentSubstitute( value ) );
    }
    return result;
  }
}
