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

package org.pentaho.platform.dataaccess.dataset.source;

import org.pentaho.platform.api.data.DBDatasourceServiceException;
import org.pentaho.platform.api.data.IDBDatasourceService;
import org.pentaho.platform.engine.core.system.PentahoSystem;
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
    } catch ( DBDatasourceServiceException e ) {
      throw new NoSuchElementException( "No connection named \"" + name + "\"" );
    }
    if ( ds == null ) {
      throw new NoSuchElementException( "No connection named \"" + name + "\"" );
    }
    return ds.getConnection();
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
