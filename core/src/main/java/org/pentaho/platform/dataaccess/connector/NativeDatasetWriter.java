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

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.connector.spi.WriteMode;
import org.pentaho.helix.connector.spi.WriteRequest;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Capability;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService.Access;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ConnectorOutput;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;

/**
 * Writes a dataset's rows to a table of a native connector connection (CWBA-628). The same shape as reading
 * ({@link NativeDatasetReader}), for Write: choosing the table needs Write for the caller and the dataset's owner; each
 * write checks the caller, then writes as the owner, who must still have Write. Roles and shares are read at each write,
 * so a share revoked between two scheduled writes refuses the next one.
 *
 * <p>Only connectors that declare {@code write} are written to. REPLACE needs {@code replace} and {@code transactions}:
 * the connector swaps the rows in one transaction, so a reader sees the old rows or the new ones, never a table emptied
 * by a write that failed halfway. A connector that can't promise that isn't offered REPLACE.
 *
 * <p>UPSERT (CWBA-728) needs {@code upsert}, and key columns that are columns of the dataset. The keys go to the
 * connector in a {@link WriteRequest}; a connector that implements only the older {@code write(table, mode, rows)}
 * would match on its own key instead, so UPSERT through it is refused rather than matched on the wrong columns.
 */
public class NativeDatasetWriter {

  private final Supplier<String> currentUser;
  private final Supplier<NativeConnectionService> connections;

  public NativeDatasetWriter( Supplier<String> currentUser, Supplier<NativeConnectionService> connections ) {
    this.currentUser = currentUser;
    this.connections = connections;
  }

  /** A column written: its name in the target, its type, and the staged column it comes from. */
  public record Out( String name, ColumnType type, String staged ) { }

  /** Opens the staged rows, in the order of the columns, for the length of {@code reading}. */
  @FunctionalInterface
  public interface Staged {
    <T> T read( StagedReading<T> reading );
  }

  @FunctionalInterface
  public interface StagedReading<T> {
    T read( ResultSet rows ) throws SQLException;
  }

  /**
   * Refuses, before anything is saved, a target the caller or the owner can't write to, or a mode the connector doesn't
   * offer safely.
   */
  public void check( ConnectorOutput o, String owner ) {
    NativeConnectionService svc = connections.get();
    String caller = currentUser.get();
    NativeConnectionService.Summary s = svc.check( caller, o.getNativeConnection(), Access.WRITE );
    requireOwner( svc, o, owner, caller, null );
    requireMode( svc, s, o );
  }

  /** Writes the rows; returns how many the connector wrote. */
  public long write( ConnectorOutput o, String owner, String datasetName, List<Out> columns, Staged staged ) {
    NativeConnectionService svc = connections.get();
    String caller = currentUser.get();
    NativeConnectionService.Summary s = svc.check( caller, o.getNativeConnection(), Access.WRITE );
    String actor = requireOwner( svc, o, owner, caller, datasetName );
    requireMode( svc, s, o );
    TableRef ref = NativeDatasetReader.ref( o.getNativeTable() );
    List<Column> cols = new ArrayList<>();
    for ( Out c : columns ) {
      cols.add( new Column( c.name(), portable( c.type() ), 0, 0, true ) );
    }
    TableSchema schema = new TableSchema( ref, cols );
    WriteRequest request = request( o, schema );
    return svc.use( actor, o.getNativeConnection(), Access.WRITE, "write", session -> {
      if ( request.mode() == WriteMode.UPSERT && !takesRequests( session ) ) {
        throw new DatasetApiException( Code.VALIDATION_FAILED, "connectorOutput.mode", "The connector of \""
          + o.getNativeConnection() + "\" can't be told which columns to match on; use APPEND or REPLACE", null, null );
      }
      return staged.read( rs -> {
        try ( RowStream rows = new Rows( schema, columns, rs ) ) {
          return session.write( ref, request, rows ).rowsWritten();
        }
      } );
    } );
  }

  /** The SPI request for the output: its mode, and UPSERT's keys checked against the columns written. */
  static WriteRequest request( ConnectorOutput o, TableSchema schema ) {
    try {
      return switch ( o.getMode() ) {
        case REPLACE -> WriteRequest.of( WriteMode.REPLACE );
        case UPSERT -> new WriteRequest( WriteMode.UPSERT, o.getKeys() ).checkAgainst( schema );
        default -> WriteRequest.of( WriteMode.APPEND );
      };
    } catch ( ConnectorException e ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "connectorOutput.keys", e.getMessage(), null, null );
    }
  }

  /** Whether the session overrides the {@link WriteRequest} form of write, so it sees UPSERT's keys. */
  static boolean takesRequests( ConnectorSession session ) {
    try {
      return session.getClass().getMethod( "write", TableRef.class, WriteRequest.class, RowStream.class )
        .getDeclaringClass() != ConnectorSession.class;
    } catch ( NoSuchMethodException e ) {
      return false;
    }
  }

  private static String requireOwner( NativeConnectionService svc, ConnectorOutput o, String owner, String caller,
                                      String datasetName ) {
    if ( owner == null || owner.isBlank() || owner.equals( caller ) ) {
      return caller;
    }
    try {
      svc.check( owner, o.getNativeConnection(), Access.WRITE );
    } catch ( DatasetApiException refused ) {
      throw new DatasetApiException( Code.FORBIDDEN, "connectorOutput.nativeConnection", "The dataset "
        + ( datasetName == null ? "" : "\"" + datasetName + "\" " ) + "can't be written: its owner, " + owner
        + ", may not write to the connector connection \"" + o.getNativeConnection() + "\". An administrator can share "
        + "it with them for Write, or give the dataset to someone who may write to it", null, null );
    }
    return owner;
  }

  private static void requireMode( NativeConnectionService svc, NativeConnectionService.Summary s, ConnectorOutput o ) {
    ConnectorDescriptor d = svc.descriptor( s.connector() ).orElseThrow( () -> new DatasetApiException( Code.SOURCE_FAILED,
      "connectorOutput.nativeConnection", "The connector \"" + s.connector() + "\" of the connection \"" + s.name()
      + "\" isn't installed", null, null ) );
    if ( !d.can( Capability.WRITE ) ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "connectorOutput.nativeConnection", "The connector "
        + d.name() + " can't write; choose a connection whose connector can", null, null );
    }
    if ( o.getMode() == ConnectorOutput.Mode.REPLACE && !( d.can( Capability.REPLACE ) && d.can( Capability.TRANSACTIONS ) ) ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "connectorOutput.mode", "The connector " + d.name()
        + " can't replace a table's rows in one transaction, so a failed write could leave it half written; use APPEND",
        null, null );
    }
    if ( o.getMode() == ConnectorOutput.Mode.UPSERT && !d.can( Capability.UPSERT ) ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "connectorOutput.mode", "The connector " + d.name()
        + " can't update rows by key; use APPEND" + ( d.can( Capability.REPLACE ) && d.can( Capability.TRANSACTIONS )
        ? " or REPLACE" : "" ), null, null );
    }
  }

  static PortableType portable( ColumnType t ) {
    if ( t == null ) {
      return PortableType.STRING;
    }
    return switch ( t ) {
      case INTEGER -> PortableType.INTEGER;
      case DECIMAL -> PortableType.DECIMAL;
      case BOOLEAN -> PortableType.BOOLEAN;
      case DATE -> PortableType.DATE;
      case TIMESTAMP -> PortableType.TIMESTAMP;
      default -> PortableType.STRING;
    };
  }

  /** The staged rows as portable values: Long, BigDecimal, Boolean, LocalDate, LocalDateTime or String. */
  private static final class Rows implements RowStream {
    private final TableSchema schema;
    private final List<Out> columns;
    private final ResultSet rs;
    private volatile boolean cancelled;

    Rows( TableSchema schema, List<Out> columns, ResultSet rs ) {
      this.schema = schema;
      this.columns = columns;
      this.rs = rs;
    }

    @Override
    public TableSchema schema() {
      return schema;
    }

    @Override
    public Object[] next() {
      try {
        if ( cancelled || !rs.next() ) {
          return null;
        }
        Object[] row = new Object[ columns.size() ];
        for ( int i = 0; i < row.length; i++ ) {
          row[ i ] = value( rs, i + 1, columns.get( i ).type() );
        }
        return row;
      } catch ( SQLException e ) {
        throw new DatasetApiException( Code.SOURCE_FAILED, "", "The staged rows couldn't be read: " + e.getMessage(), null, null );
      }
    }

    private static Object value( ResultSet rs, int i, ColumnType t ) throws SQLException {
      Object v;
      switch ( t == null ? ColumnType.STRING : t ) {
        case INTEGER -> {
          long l = rs.getLong( i );
          v = l;
        }
        case DECIMAL -> v = rs.getBigDecimal( i );
        case BOOLEAN -> {
          boolean b = rs.getBoolean( i );
          v = b;
        }
        case DATE -> {
          java.sql.Date d = rs.getDate( i );
          v = d == null ? null : d.toLocalDate();
        }
        case TIMESTAMP -> {
          java.sql.Timestamp ts = rs.getTimestamp( i );
          v = ts == null ? null : ts.toLocalDateTime();
        }
        default -> {
          Object o = rs.getObject( i );
          v = o == null ? null : o instanceof BigDecimal bd ? bd.toPlainString() : o.toString();
        }
      }
      return rs.wasNull() ? null : v;
    }

    @Override
    public void cancel() {
      cancelled = true;
    }

    @Override
    public void close() {
      // the staged result set is closed by its reader
    }
  }
}
