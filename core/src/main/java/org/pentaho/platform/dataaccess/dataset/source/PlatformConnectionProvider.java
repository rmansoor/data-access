/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import org.pentaho.platform.api.data.DBDatasourceServiceException;
import org.pentaho.platform.api.data.IDBDatasourceService;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.DriverNotInitializedException;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.PooledDatasourceHelper;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.NoSuchElementException;

/** Connections from the platform's pooled data sources, the same ones reports use. */
public class PlatformConnectionProvider implements ConnectionProvider {

  @Override
  public Connection open( String name ) throws SQLException {
    IDBDatasourceService service = PentahoSystem.get( IDBDatasourceService.class );
    if ( service == null ) {
      throw new SQLException( "The platform's data source service is not available" );
    }
    DataSource ds;
    try {
      ds = service.getDataSource( name );
    } catch ( DBDatasourceServiceException | DriverNotInitializedException e ) {
      // CWBA-1054: a connection that exists but whose driver is missing or fails says so; only a missing connection is
      // "no connection named", which InternalDatabases and the readers take as such
      if ( driverProblem( e ) ) {
        throw new DriverUnavailableException( message( e, name ), e );
      }
      throw new NoSuchElementException( "No connection named \"" + name + "\"" );
    }
    if ( ds == null ) {
      throw new NoSuchElementException( "No connection named \"" + name + "\"" );
    }
    return ds.getConnection();
  }

  /** Whether the failure is the connection's driver: missing (ERROR_0013), or there and failing to start (ERROR_0009). */
  static boolean driverProblem( Throwable failure ) {
    int depth = 0;
    for ( Throwable t = failure; t != null && depth < 20; t = t.getCause(), depth++ ) {
      if ( t instanceof DriverNotInitializedException || t instanceof ClassNotFoundException
        || t instanceof LinkageError ) {
        return true;
      }
    }
    return false;
  }

  /**
   * The server's message for a driver problem: the driver exception's own, else the outermost one, unless that is only
   * a wrapped exception's class name and text.
   */
  static String message( Throwable failure, String name ) {
    int depth = 0;
    for ( Throwable t = failure; t != null && depth < 20; t = t.getCause(), depth++ ) {
      if ( t instanceof DriverNotInitializedException && t.getMessage() != null ) {
        return t.getMessage();
      }
    }
    String top = failure.getMessage();
    if ( top == null || top.isBlank() || top.matches( "(?s)^[\\w.$]+(Exception|Error)(: .*)?$" ) ) {
      return "The connection \"" + name + "\" can't load its JDBC driver, which may not be installed on this server";
    }
    return top;
  }

  /**
   * A connection of the server's own configuration (JNDI). {@link #open} looks at the saved connections first, so a
   * saved connection of the same name would answer there.
   */
  static Connection openServerConnection( String name ) throws SQLException {
    Thread thread = Thread.currentThread();
    ClassLoader before = thread.getContextClassLoader();
    DataSource ds;
    try {
      // the directory belongs to the web application: background threads find it too
      thread.setContextClassLoader( PentahoSystem.class.getClassLoader() );
      ds = PooledDatasourceHelper.getJndiDataSource( name );
    } catch ( DBDatasourceServiceException e ) {
      throw new NoSuchElementException( "The server has no connection named \"" + name + "\"" );
    } finally {
      thread.setContextClassLoader( before );
    }
    return ds.getConnection();
  }

  /** Whether the server's own configuration (JNDI) has a data source of this name; nothing is opened. */
  static boolean serverHas( String name ) {
    Thread thread = Thread.currentThread();
    ClassLoader before = thread.getContextClassLoader();
    try {
      thread.setContextClassLoader( PentahoSystem.class.getClassLoader() );
      return PooledDatasourceHelper.getJndiDataSource( name ) != null;
    } catch ( DBDatasourceServiceException | RuntimeException e ) {
      return false;
    } finally {
      thread.setContextClassLoader( before );
    }
  }
}
