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
package org.pentaho.platform.dataaccess.connector;

import java.util.Optional;
import java.util.function.Supplier;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;

/**
 * Gives the server's native connector connections to the "Connector input" and "Connector output" steps (CWBA-624e):
 * sets {@code ConnectorHost.setNativeResolver} to answer, as the user of the current session, with the connections
 * shared with that user for the access the step needs. Only on a helix-plugin-core that has the interface: this class
 * names it only in {@link Publish}, so on an older one the plugin still loads and the steps find no connection.
 */
public class NativeConnectionResolverRegistrar {
  private static final Log LOG = LogFactory.getLog( NativeConnectionResolverRegistrar.class );
  static final String SPI = "org.pentaho.helix.plugins.connector.runtime.NativeConnectionResolver";
  private final Supplier<NativeConnectionService> service;
  private final Supplier<String> user;
  private boolean registered;

  public NativeConnectionResolverRegistrar(
    Supplier<org.pentaho.platform.dataaccess.dataset.service.DatasetService> datasets ) {
    this( () -> datasets.get().nativeConnections(),
      () -> PentahoSessionHolder.getSession() == null ? null : PentahoSessionHolder.getSession().getName() );
  }

  NativeConnectionResolverRegistrar( Supplier<NativeConnectionService> service, Supplier<String> user ) {
    this.service = service;
    this.user = user;
  }

  /** Spring's init-method. */
  public void register() {
    try {
      Class.forName( SPI, false, getClass().getClassLoader() );
    } catch ( ClassNotFoundException | LinkageError e ) {
      LOG.info( "This server's helix-plugin-core has no " + SPI + ": Connector input and output steps can't use "
        + "connector connections" );
      return;
    }
    try {
      Publish.set( service, user );
      registered = true;
      LOG.info( "Connector input and output steps use the connector connections shared with their user (CWBA-624e)" );
    } catch ( RuntimeException | LinkageError e ) {
      LOG.error( "Connector connections couldn't be offered to the Connector input and output steps", e );
    }
  }

  /** Spring's destroy-method. */
  public void unregister() {
    if ( registered ) {
      Publish.clear();
      registered = false;
    }
  }

  /** Loaded only once helix-plugin-core is known to have the interface. */
  static final class Publish {
    private Publish() {
    }

    static void set( Supplier<NativeConnectionService> service, Supplier<String> user ) {
      org.pentaho.helix.plugins.connector.runtime.ConnectorHost.setNativeResolver( resolver( service, user ) );
    }

    static org.pentaho.helix.plugins.connector.runtime.NativeConnectionResolver resolver(
      Supplier<NativeConnectionService> service, Supplier<String> user ) {
      return ( name, access ) -> {
        String who = user.get();
        if ( who == null || who.isBlank() ) {
          return Optional.empty();
        }
        NativeConnectionService.Access needs = access == org.pentaho.helix.plugins.connector.runtime
          .NativeConnectionResolver.Access.WRITE ? NativeConnectionService.Access.WRITE : NativeConnectionService.Access.READ;
        return service.get().forStep( who, name, needs ).map( o -> new org.pentaho.helix.plugins.connector.runtime
          .NativeConnectionResolver.Resolved( o.connector(), o.settings(), o.secrets() ) );
      };
    }

    static void clear() {
      org.pentaho.helix.plugins.connector.runtime.ConnectorHost.setNativeResolver( null );
    }
  }
}
