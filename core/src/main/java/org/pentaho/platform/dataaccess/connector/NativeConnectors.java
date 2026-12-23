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

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.helix.connector.spi.SourceConnector;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.runtime.ConnectorRegistry;

/**
 * The native connectors installed on the server (CWBA-717): those whose connector.json says {@code "kind": "native"}.
 * They come from the platform's connector registry, each in its own class loader. The registry is found by name
 * ({@code org.pentaho.platform.plugin.services.connectors.Connectors.registry()}), so this plugin needs no platform
 * class at build time; only helix-plugin-core's types, which the server shares with every plugin.
 */
public interface NativeConnectors {

  /** A native connector: its descriptor and its entry point. */
  record Found( ConnectorDescriptor descriptor, SourceConnector source ) { }

  /** The native connector with this id, if it is installed and loaded. */
  Optional<Found> find( String connectorId );

  /** Every loaded native connector's descriptor. */
  List<ConnectorDescriptor> all();

  /** The platform's registry. */
  static NativeConnectors platform() {
    return new Platform();
  }

  /** Reads the registry the server loaded at start, or after a live install (CWBA-633). */
  final class Platform implements NativeConnectors {
    static final String CONNECTORS = "org.pentaho.platform.plugin.services.connectors.Connectors";
    private static final Log LOG = LogFactory.getLog( Platform.class );
    private volatile Method registry;
    private volatile boolean missing;

    Optional<ConnectorRegistry> registry() {
      if ( missing ) {
        return Optional.empty();
      }
      try {
        Method m = registry;
        if ( m == null ) {
          m = Class.forName( CONNECTORS, true, ConnectorRegistry.class.getClassLoader() ).getMethod( "registry" );
          registry = m;
        }
        Object r = m.invoke( null );
        return r instanceof Optional<?> o && o.orElse( null ) instanceof ConnectorRegistry cr ? Optional.of( cr )
          : Optional.empty();
      } catch ( ClassNotFoundException | NoSuchMethodException e ) {
        missing = true;
        LOG.info( "This server has no connector registry, so no native connector is available" );
        return Optional.empty();
      } catch ( ReflectiveOperationException | RuntimeException | LinkageError e ) {
        LOG.warn( "The connector registry couldn't be read: " + e.getClass().getSimpleName() );
        return Optional.empty();
      }
    }

    @Override
    public Optional<Found> find( String connectorId ) {
      if ( connectorId == null ) {
        return Optional.empty();
      }
      return registry().flatMap( r -> r.connector( connectorId ) )
        .filter( c -> c.descriptor().kind() == ConnectorDescriptor.Kind.NATIVE )
        .flatMap( c -> c.source().map( s -> new Found( c.descriptor(), s ) ) );
    }

    /**
     * The SQL dialect ({@code jdbc.platformDialect}, a Kettle database type such as {@code POSTGRESQL}) of the JDBC
     * connector whose URL prefixes the URL starts with, for a connection whose database Kettle has no type of its own
     * for; empty when there is none or the connector says {@code GENERIC}.
     */
    public static Optional<String> platformDialectOfUrl( String url ) {
      if ( url == null ) {
        return Optional.empty();
      }
      return new Platform().registry().flatMap( r -> r.connectors().stream()
        .map( ConnectorRegistry.Connector::descriptor )
        .filter( d -> d.kind() == ConnectorDescriptor.Kind.JDBC && d.jdbc() != null
          && d.jdbc().urlPrefixes().stream().anyMatch( url::startsWith ) )
        .map( d -> d.jdbc().platformDialect() )
        .filter( t -> t != null && !t.isBlank() && !"GENERIC".equals( t ) )
        .findFirst() );
    }

    @Override
    public List<ConnectorDescriptor> all() {
      return registry().map( r -> r.connectors().stream().map( ConnectorRegistry.Connector::descriptor )
        .filter( d -> d.kind() == ConnectorDescriptor.Kind.NATIVE ).toList() ).orElse( List.of() );
    }
  }
}
