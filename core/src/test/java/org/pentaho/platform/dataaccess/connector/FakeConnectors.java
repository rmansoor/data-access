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

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectionSettings;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.SecretResolver;
import org.pentaho.helix.connector.spi.SourceConnector;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Property;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.PropertyType;

/**
 * A native connector for tests, "fake": settings {@code host} (required) and {@code account}, secret {@code token}
 * (required). One table, {@code orders} (id, customer, amount, day), of {@link #rows} rows. A host of "bad" fails with
 * the token in the message, "crash" throws a plain exception with it: what a careless connector might do.
 */
public final class FakeConnectors implements NativeConnectors {

  public static final String ID = "fake";
  public static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor( 1, ID, "Fake", "A connector for tests",
    ConnectorDescriptor.Category.API, ConnectorDescriptor.Kind.NATIVE, null, new ConnectorDescriptor.Native(
      Source.class.getName() ), null, List.of(
      new Property( "host", "Host", PropertyType.STRING, true, null, false, null, null, null, null ),
      new Property( "account", "Account", PropertyType.STRING, false, null, false, null, null, null, null ),
      new Property( "token", "Token", PropertyType.STRING, true, null, true, null, null, null, null ) ),
    List.of(), List.of( ConnectorDescriptor.Capability.READ, ConnectorDescriptor.Capability.TEST ), null );

  /** Every session opened: its settings and the token it was given. */
  public final List<Map<String, String>> opened = new ArrayList<>();
  public final Map<String, String> tokens = new ConcurrentHashMap<>();
  public final AtomicInteger reads = new AtomicInteger();
  public volatile int rows = 3;
  public volatile boolean installed = true;
  private final Source source = new Source();

  @Override
  public Optional<Found> find( String connectorId ) {
    return installed && ID.equals( connectorId ) ? Optional.of( new Found( DESCRIPTOR, source ) ) : Optional.empty();
  }

  @Override
  public List<ConnectorDescriptor> all() {
    return installed ? List.of( DESCRIPTOR ) : List.of();
  }

  public static final TableRef ORDERS = new TableRef( Namespace.of( "shop" ), "orders" );
  public static final TableSchema SCHEMA = new TableSchema( ORDERS, List.of( Column.of( "id", PortableType.INTEGER ),
    Column.of( "customer", PortableType.STRING ), new Column( "amount", PortableType.DECIMAL, 10, 2, true ),
    Column.of( "day", PortableType.DATE ) ) );

  /** The connector's entry point. */
  public final class Source implements SourceConnector {
    @Override
    public ConnectorSession open( ConnectionSettings settings, SecretResolver secrets, ConnectorContext context ) {
      String host = settings.required( "host" );
      String token = secrets.secret( "token" );
      synchronized ( opened ) {
        opened.add( settings.values() );
      }
      tokens.put( host, token == null ? "" : token );
      if ( "bad".equals( host ) ) {
        throw new ConnectorException( ConnectorException.Reason.AUTH, "token " + token + " was refused by " + host );
      }
      if ( "crash".equals( host ) ) {
        throw new IllegalStateException( "unexpected reply for Bearer " + token );
      }
      return new Session();
    }
  }

  private final class Session implements ConnectorSession {
    @Override
    public void test() {
    }

    @Override
    public List<Namespace> namespaces() {
      return List.of( Namespace.of( "shop" ) );
    }

    @Override
    public List<TableRef> tables( Namespace namespace ) {
      return List.of( ORDERS );
    }

    @Override
    public TableSchema describe( TableRef table ) {
      if ( !table.name().equals( ORDERS.name() ) ) {
        throw new ConnectorException( ConnectorException.Reason.NOT_FOUND, "no table " + table.name() );
      }
      return SCHEMA;
    }

    @Override
    public RowStream read( TableRef table, ReadRequest request ) {
      describe( table );
      reads.incrementAndGet();
      long max = request.limit() > 0 ? Math.min( request.limit(), rows ) : rows;
      return new RowStream() {
        long n;

        @Override
        public TableSchema schema() {
          return SCHEMA;
        }

        @Override
        public Object[] next() {
          if ( n >= max ) {
            return null;
          }
          n++;
          return new Object[] { n, "c" + n, new java.math.BigDecimal( n + ".50" ), LocalDate.of( 2026, 1, 1 ).plusDays( n ) };
        }

        @Override
        public void cancel() {
        }

        @Override
        public void close() {
        }
      };
    }

    @Override
    public void close() {
    }
  }
}
