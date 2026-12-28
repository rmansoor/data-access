/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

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

  /** What it declares; tests change it. */
  public final List<ConnectorDescriptor.Capability> capabilities = new java.util.concurrent.CopyOnWriteArrayList<>(
    List.of( ConnectorDescriptor.Capability.READ, ConnectorDescriptor.Capability.TEST ) );
  /** The rows written, by table name; a REPLACE swaps them only once every row arrived. */
  public final Map<String, List<Object[]>> written = new ConcurrentHashMap<>();
  /** The schemas the rows were written with, by table name. */
  public final Map<String, TableSchema> writtenSchemas = new ConcurrentHashMap<>();
  /** When set, a write fails after this many rows, with the token in its message (a careless connector). */
  public volatile Integer failWriteAfter;
  /** The keys of every UPSERT the connector was asked for. */
  public final List<List<String>> upsertKeys = new java.util.concurrent.CopyOnWriteArrayList<>();

  /** CWBA-652: with a vfs-connection setting "storage". */
  public volatile boolean withStorage;
  /** The files each session was given (CWBA-652), in order; null for none. */
  public final List<org.pentaho.helix.connector.spi.ConnectorFiles> files = new java.util.concurrent.CopyOnWriteArrayList<>();

  public ConnectorDescriptor descriptor() {
    List<Property> props = new ArrayList<>( DESCRIPTOR.properties() );
    if ( withStorage ) {
      props.add( new Property( "storage", "Storage", PropertyType.VFS_CONNECTION, false, null, false, null, null, null,
        null ) );
    }
    return new ConnectorDescriptor( 1, ID, "Fake", "A connector for tests", ConnectorDescriptor.Category.API,
      ConnectorDescriptor.Kind.NATIVE, null, DESCRIPTOR.nativeImpl(), null, props, List.of(),
      List.copyOf( capabilities ), null );
  }

  /** Every session opened: its settings and the token it was given. */
  public final List<Map<String, String>> opened = new ArrayList<>();
  public final Map<String, String> tokens = new ConcurrentHashMap<>();
  public final AtomicInteger reads = new AtomicInteger();
  public volatile int rows = 3;
  public volatile boolean installed = true;
  private final Source source = new Source();

  @Override
  public Optional<Found> find( String connectorId ) {
    return installed && ID.equals( connectorId ) ? Optional.of( new Found( descriptor(), source ) ) : Optional.empty();
  }

  @Override
  public List<ConnectorDescriptor> all() {
    return installed ? List.of( descriptor() ) : List.of();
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
      files.add( context.files().orElse( null ) );
      if ( "bad".equals( host ) ) {
        throw new ConnectorException( ConnectorException.Reason.AUTH, "token " + token + " was refused by " + host );
      }
      if ( "crash".equals( host ) ) {
        throw new IllegalStateException( "unexpected reply for Bearer " + token );
      }
      return new Session( token );
    }
  }

  private final class Session implements ConnectorSession {
    private final String token;

    Session( String token ) {
      this.token = token;
    }

    @Override
    public org.pentaho.helix.connector.spi.WriteResult write( TableRef table, org.pentaho.helix.connector.spi.WriteMode mode,
                                                             RowStream rows ) {
      if ( !capabilities.contains( ConnectorDescriptor.Capability.WRITE ) ) {
        throw new ConnectorException( ConnectorException.Reason.UNSUPPORTED, "This connector can't write" );
      }
      String key = String.join( ".", table.namespace().path() ) + "." + table.name();
      List<Object[]> got = new ArrayList<>();
      Object[] row;
      while ( ( row = rows.next() ) != null ) {
        if ( failWriteAfter != null && got.size() >= failWriteAfter ) {
          throw new ConnectorException( ConnectorException.Reason.DATA, "row " + got.size() + " refused for token " + token );
        }
        got.add( row );
      }
      writtenSchemas.put( key, rows.schema() );
      if ( mode == org.pentaho.helix.connector.spi.WriteMode.REPLACE ) {
        written.put( key, got ); // in one step: a reader sees the old rows or the new ones
      } else {
        written.computeIfAbsent( key, k -> new java.util.concurrent.CopyOnWriteArrayList<>() ).addAll( got );
      }
      return new org.pentaho.helix.connector.spi.WriteResult( got.size() );
    }

    /** UPSERT matched on the request's keys, swapped in one step; other modes as before (CWBA-728). */
    @Override
    public org.pentaho.helix.connector.spi.WriteResult write( TableRef table,
                                                             org.pentaho.helix.connector.spi.WriteRequest request,
                                                             RowStream rows ) {
      if ( request.mode() != org.pentaho.helix.connector.spi.WriteMode.UPSERT ) {
        return write( table, request.mode(), rows );
      }
      if ( !capabilities.contains( ConnectorDescriptor.Capability.WRITE )
        || !capabilities.contains( ConnectorDescriptor.Capability.UPSERT ) ) {
        throw new ConnectorException( ConnectorException.Reason.UNSUPPORTED, "This connector can't upsert" );
      }
      request.checkAgainst( rows.schema() );
      upsertKeys.add( request.keys() );
      List<Integer> at = new ArrayList<>();
      for ( String k : request.keys() ) {
        at.add( rows.schema().indexOf( k ) );
      }
      String key = String.join( ".", table.namespace().path() ) + "." + table.name();
      List<Object[]> next = new ArrayList<>( written.getOrDefault( key, List.of() ) );
      long n = 0;
      Object[] row;
      while ( ( row = rows.next() ) != null ) {
        if ( failWriteAfter != null && n >= failWriteAfter ) {
          throw new ConnectorException( ConnectorException.Reason.DATA, "row " + n + " refused for token " + token );
        }
        Object[] r = row;
        next.removeIf( old -> at.stream().allMatch( i -> java.util.Objects.equals( old[ i ], r[ i ] ) ) );
        next.add( r );
        n++;
      }
      writtenSchemas.put( key, rows.schema() );
      written.put( key, new java.util.concurrent.CopyOnWriteArrayList<>( next ) );
      return new org.pentaho.helix.connector.spi.WriteResult( n );
    }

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
