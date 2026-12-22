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

import java.util.List;
import java.util.Objects;
import org.pentaho.database.IDatabaseDialect;
import org.pentaho.database.dialect.GenericDatabaseDialect;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.database.service.DatabaseDialectService;

/**
 * When a connection is saved or tried without its password, the saved one is used, but only while the connection
 * still goes to the same place as the same user: the same type and access, host, port, database, instance, server,
 * user, driver and address with its options. Otherwise the password has to be typed again, so a saved password is
 * never sent somewhere else. Values are compared as written, so the same variables count as the same place.
 */
public final class SavedPasswords {

  private static final DatabaseDialectService DIALECTS = new DatabaseDialectService( false );

  private SavedPasswords() {
  }

  /** Thrown when the saved password may not be used; the message has no value in it. */
  public static final class Refused extends Exception {
    private static final long serialVersionUID = 1L;

    Refused() {
      super( "The connection now goes elsewhere or signs in as someone else: type the password again" );
    }
  }

  /**
   * The saved password for {@code incoming}, which was sent without one.
   *
   * @param saved the stored connection of that name or id, or null
   * @return the saved password, or null when there is none
   * @throws Refused when it would go to another place or user
   */
  public static String keep( IDatabaseConnection incoming, IDatabaseConnection saved ) throws Refused {
    if ( saved == null || saved.getPassword() == null || saved.getPassword().isEmpty() ) {
      return saved == null ? null : saved.getPassword();
    }
    if ( !sameDestination( incoming, saved ) ) {
      throw new Refused();
    }
    return saved.getPassword();
  }

  /** Whether both connections go to the same place as the same user. */
  public static boolean sameDestination( IDatabaseConnection a, IDatabaseConnection b ) {
    if ( a.getAccessType() != b.getAccessType() || a.getDatabaseType() == null || b.getDatabaseType() == null
      || !Objects.equals( a.getDatabaseType().getShortName(), b.getDatabaseType().getShortName() ) ) {
      return false;
    }
    return same( a.getHostname(), b.getHostname() )
      && same( a.getDatabasePort(), b.getDatabasePort() )
      && same( a.getDatabaseName(), b.getDatabaseName() )
      && same( a.getUsername(), b.getUsername() )
      && same( a.getConnectionId(), b.getConnectionId() )
      && same( a.getInformixServername(), b.getInformixServername() )
      && same( a.getSQLServerInstance(), b.getSQLServerInstance() )
      && Objects.equals( target( a ), target( b ) );
  }

  private static boolean same( String a, String b ) {
    return Objects.toString( a, "" ).trim().equals( Objects.toString( b, "" ).trim() );
  }

  /** The driver and the address with its options: what finally decides where the password goes. */
  private static List<String> target( IDatabaseConnection c ) {
    try {
      IDatabaseDialect dialect = DIALECTS.getDialect( c );
      if ( dialect == null ) {
        return null;
      }
      String driver = "GENERIC".equals( c.getDatabaseType().getShortName() ) && c.getAttributes() != null
        ? c.getAttributes().get( GenericDatabaseDialect.ATTRIBUTE_CUSTOM_DRIVER_CLASS ) : dialect.getNativeDriver();
      return List.of( String.valueOf( driver ), String.valueOf( dialect.getURLWithExtraOptions( c ) ) );
    } catch ( Exception noAddress ) {
      return List.of( "?" );
    }
  }
}
