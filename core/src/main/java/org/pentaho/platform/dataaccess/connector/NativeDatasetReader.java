/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.connector;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Supplier;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService.Access;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.NativeTable;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RemoteSource;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

/**
 * Datasets read through native connector connections (CWBA-627). Browsing and previewing act as the caller. A load
 * checks that the caller may read the connection, then reads as the dataset's <b>owner</b>, who must still be allowed
 * to: a dataset whose owner lost access fails rather than reading as someone else. Every check reads roles and shares
 * at that moment, so a share revoked between two scheduled loads refuses the next one.
 *
 * <p>A load writes the rows as CSV (a header, commas, double quotes, UTF-8), which the dataset stages like any fetched
 * file: the staging table is swapped in only when every row loaded.
 */
public class NativeDatasetReader {

  /** The most tables one listing returns. */
  static final int MAX_TABLES = 5_000;

  private final Supplier<String> currentUser;
  private final Supplier<NativeConnectionService> connections;
  private final long maxRows;

  public NativeDatasetReader( Supplier<String> currentUser, Supplier<NativeConnectionService> connections, long maxRows ) {
    this.currentUser = currentUser;
    this.connections = connections;
    this.maxRows = maxRows;
  }

  /** A table a connection offers: its namespace and name. */
  public record Table( List<String> namespace, String name ) { }

  /** A column as the connector describes it. */
  public record ColumnInfo( String name, String type, boolean nullable ) { }

  /** The first rows of a table, for a preview. */
  public record Preview( List<ColumnInfo> columns, List<List<Object>> rows, boolean truncated ) { }

  /** The tables the connection offers, as the caller (who needs Read on it). */
  public List<Table> tables( String connection ) {
    return connections.get().use( currentUser.get(), connection, Access.READ, "browse", session -> {
      List<Table> out = new ArrayList<>();
      for ( Namespace ns : session.namespaces() ) {
        for ( TableRef t : session.tables( ns ) ) {
          out.add( new Table( t.namespace() == null ? ns.path() : t.namespace().path(), t.name() ) );
          if ( out.size() >= MAX_TABLES ) {
            return out;
          }
        }
      }
      return out;
    } );
  }

  /** A table's columns, as the caller. */
  public List<ColumnInfo> columns( String connection, NativeTable table ) {
    TableRef ref = ref( table );
    return connections.get().use( currentUser.get(), connection, Access.READ, "describe",
      session -> info( session.describe( ref ) ) );
  }

  /** A table's first {@code limit} rows, as the caller. */
  public Preview preview( String connection, NativeTable table, int limit ) {
    TableRef ref = ref( table );
    return connections.get().use( currentUser.get(), connection, Access.READ, "preview", session -> {
      try ( RowStream rows = session.read( ref, request( table, limit + 1L ) ) ) {
        List<List<Object>> out = new ArrayList<>();
        Object[] row;
        boolean more = false;
        while ( ( row = rows.next() ) != null ) {
          if ( out.size() == limit ) {
            more = true;
            rows.cancel();
            break;
          }
          List<Object> values = new ArrayList<>( row.length );
          for ( Object v : row ) {
            values.add( v == null ? null : text( v ) );
          }
          out.add( values );
        }
        return new Preview( info( rows.schema() ), out, more );
      }
    } );
  }

  /**
   * Loads the source's table as CSV into {@code out}, as the dataset's owner after checking the caller.
   *
   * @return the rows written
   */
  public long load( RemoteSource r, String owner, String datasetName, OutputStream out, long maxBytes ) {
    NativeConnectionService svc = connections.get();
    String caller = currentUser.get();
    String name = r.getNativeConnection();
    svc.check( caller, name, Access.READ );
    String actor = caller;
    if ( owner != null && !owner.isBlank() && !owner.equals( caller ) ) {
      try {
        svc.check( owner, name, Access.READ );
      } catch ( DatasetApiException refused ) {
        throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.nativeConnection", "The dataset "
          + ( datasetName == null ? "" : "\"" + datasetName + "\" " ) + "can't be loaded: its owner, " + owner
          + ", may no longer use the connector connection \"" + name + "\". An administrator can share it with them again, "
          + "or give the dataset to someone who may use it", null, null );
      }
      actor = owner;
    }
    TableRef ref = ref( r.getNativeTable() );
    return svc.use( actor, name, Access.READ, "load", session -> write( session, ref, r.getNativeTable(), out, maxBytes ) );
  }

  /**
   * CWBA-1055: the rows of {@code table} on an open session, as a load writes them, keeping the first {@code keep}; for
   * comparing with another way of reading the same source. Stops past the rows a dataset may stage.
   */
  public org.pentaho.platform.dataaccess.dataset.source.RowsSample sample( ConnectorSession session, NativeTable table,
                                                                           int keep ) {
    TableRef ref = ref( table );
    List<String> names = new ArrayList<>();
    List<List<String>> kept = new ArrayList<>();
    long n = 0;
    try ( RowStream rows = session.read( ref, request( table, maxRows + 1 ) ) ) {
      for ( Column c : rows.schema().columns() ) {
        names.add( c.name() );
      }
      Object[] row;
      while ( ( row = rows.next() ) != null ) {
        if ( ++n > maxRows ) {
          rows.cancel();
          throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote.nativeTable", ref.name()
            + " has more than " + maxRows + " rows, the most a dataset stages", null, null );
        }
        if ( kept.size() < keep ) {
          List<String> values = new ArrayList<>( names.size() );
          for ( int i = 0; i < names.size(); i++ ) {
            Object v = i < row.length ? row[ i ] : null;
            values.add( v == null ? "" : text( v ) );
          }
          kept.add( values );
        }
      }
    }
    return new org.pentaho.platform.dataaccess.dataset.source.RowsSample( names, kept, n );
  }

  private long write( ConnectorSession session, TableRef ref, NativeTable table, OutputStream out, long maxBytes ) {
    Counting counted = new Counting( out );
    Writer w = new BufferedWriter( new OutputStreamWriter( counted, StandardCharsets.UTF_8 ) );
    long n = 0;
    try ( RowStream rows = session.read( ref, request( table, maxRows + 1 ) ) ) {
      TableSchema schema = rows.schema();
      List<Column> columns = schema.columns();
      for ( int i = 0; i < columns.size(); i++ ) {
        cell( w, i, columns.get( i ).name() );
      }
      w.write( "\r\n" );
      Object[] row;
      while ( ( row = rows.next() ) != null ) {
        if ( ++n > maxRows ) {
          rows.cancel();
          throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote.nativeTable", ref.name() + " has more than "
            + maxRows + " rows, the most a dataset stages; choose fewer columns or a narrower table", null, null );
        }
        for ( int i = 0; i < columns.size(); i++ ) {
          Object v = i < row.length ? row[ i ] : null;
          if ( v != null ) {
            cell( w, i, text( v ) );
          } else if ( i > 0 ) {
            w.write( ',' );
          }
        }
        w.write( "\r\n" );
        if ( counted.count > maxBytes ) {
          rows.cancel();
          throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote.nativeTable", ref.name() + " is larger than "
            + maxBytes / ( 1024 * 1024 ) + " MB, the most this server accepts", null, null );
        }
      }
      w.flush();
      if ( counted.count > maxBytes ) {
        throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote.nativeTable", ref.name() + " is larger than "
          + maxBytes / ( 1024 * 1024 ) + " MB, the most this server accepts", null, null );
      }
      return n;
    } catch ( IOException e ) {
      throw new UncheckedIOException( "The rows couldn't be written", e );
    }
  }

  private static void cell( Writer w, int i, String value ) throws IOException {
    if ( i > 0 ) {
      w.write( ',' );
    }
    w.write( '"' );
    w.write( value.replace( "\"", "\"\"" ) );
    w.write( '"' );
  }

  /** A value as the CSV and the preview show it. */
  static String text( Object v ) {
    if ( v instanceof BigDecimal d ) {
      return d.toPlainString();
    }
    if ( v instanceof byte[] b ) {
      return Base64.getEncoder().encodeToString( b );
    }
    return v.toString();
  }

  private ReadRequest request( NativeTable table, long limit ) {
    ReadRequest r = ReadRequest.ALL.withLimit( limit );
    return table.getColumns().isEmpty() ? r : r.withColumns( table.getColumns().toArray( new String[ 0 ] ) );
  }

  private static List<ColumnInfo> info( TableSchema schema ) {
    List<ColumnInfo> out = new ArrayList<>();
    for ( Column c : schema.columns() ) {
      out.add( new ColumnInfo( c.name(), c.type().name(), c.nullable() ) );
    }
    return out;
  }

  static TableRef ref( NativeTable t ) {
    if ( t == null || t.getName() == null || t.getName().isBlank() ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.file.remote.nativeTable.name", "Choose the table to read",
        null, null );
    }
    return new TableRef( t.getNamespace().isEmpty() ? Namespace.DEFAULT : new Namespace( List.copyOf( t.getNamespace() ) ),
      t.getName() );
  }

  /** Counts the bytes written. */
  private static final class Counting extends java.io.FilterOutputStream {
    long count;

    Counting( OutputStream out ) {
      super( out );
    }

    @Override
    public void write( int b ) throws IOException {
      out.write( b );
      count++;
    }

    @Override
    public void write( byte[] b, int off, int len ) throws IOException {
      out.write( b, off, len );
      count += len;
    }
  }
}
