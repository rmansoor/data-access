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
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.connector.spi.WriteMode;
import org.pentaho.helix.connector.spi.WriteRequest;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Capability;
import org.pentaho.platform.api.scheduler2.IConnectorRowTarget;
import org.pentaho.platform.api.scheduler2.RowSource;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService.Access;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;

/**
 * Where a schedule writes a report's rows (CWBA-729): a table of a native connector connection, as the platform's
 * {@link IConnectorRowTarget}. The same rules as a dataset's write (CWBA-628, {@link NativeDatasetWriter}): the user
 * (the schedule's owner) needs Write on the connection, read with their roles now; the connector must declare
 * {@code write}; REPLACE needs {@code replace} and {@code transactions}, so it swaps the rows in one transaction. The
 * table must exist. Connections are named by their name; tables as {@code namespace.table}.
 *
 * <p>Errors are masked as for reads: the connection's secrets never reach a message, the audit or the run's history.
 * A failed APPEND may have left rows; the most there can be (the rows handed to the connector) goes with the failure.</p>
 */
public class ConnectorRowTarget implements IConnectorRowTarget {
  private static final Log LOG = LogFactory.getLog( ConnectorRowTarget.class );

  private final Supplier<NativeConnectionService> connections;

  public ConnectorRowTarget( Supplier<NativeConnectionService> connections ) {
    this.connections = connections;
  }

  @Override
  public Check check( String connectionId, String table, Mode mode, String user ) {
    NativeConnectionService svc = connections.get();
    if ( svc == null || blank( user ) || blank( connectionId ) ) {
      return Check.NOT_SHARED;
    }
    NativeConnectionService.Summary s;
    try {
      // audits a refusal; one answer whether it doesn't exist or isn't shared
      s = svc.check( user, connectionId, Access.WRITE );
    } catch ( DatasetApiException e ) {
      return Check.NOT_SHARED;
    }
    ConnectorDescriptor d = svc.descriptor( s.connector() ).orElse( null );
    if ( d == null || !d.can( Capability.WRITE ) ) {
      return Check.CANNOT_WRITE;
    }
    if ( mode == Mode.REPLACE && !( d.can( Capability.REPLACE ) && d.can( Capability.TRANSACTIONS ) ) ) {
      return Check.MODE_NOT_SAFE;
    }
    TableRef ref = ref( table );
    if ( ref == null ) {
      return Check.BAD_TABLE;
    }
    try {
      boolean exists = svc.use( user, connectionId, Access.WRITE, "describe", session -> {
        try {
          session.describe( ref );
          return true;
        } catch ( ConnectorException e ) {
          if ( e.reason() == ConnectorException.Reason.NOT_FOUND ) {
            return false;
          }
          throw e;
        }
      } );
      return exists ? Check.OK : Check.BAD_TABLE;
    } catch ( DatasetApiException e ) {
      // the source can't be reached now: whether the table is there can't be told; the write says what went wrong
      LOG.warn( "Couldn't look for the table " + table + " of the connector connection \"" + connectionId + "\": "
        + e.getMessage() );
      return Check.OK;
    }
  }

  @Override
  public String describe( String connectionId ) {
    // the name is what the schedule holds: shown only to people who may already use it
    return blank( connectionId ) ? null : connectionId;
  }

  @Override
  public Written write( String connectionId, String table, Mode mode, String user, String scheduleName, RowSource rows )
    throws WriteFailed {
    Check check = check( connectionId, table, mode, user );
    if ( check != Check.OK ) {
      throw new WriteFailed( "The table " + table + " of \"" + connectionId + "\" can't be written (" + check + ").", 0,
        true, null );
    }
    NativeConnectionService svc = connections.get();
    TableRef ref = ref( table );
    TableSchema schema = schema( ref, rows.columns() );
    Stream stream = new Stream( schema, rows );
    WriteMode writeMode = mode == Mode.REPLACE ? WriteMode.REPLACE : WriteMode.APPEND;
    try {
      long n = svc.use( user, connectionId, Access.WRITE, "write", session ->
        session.write( ref, WriteRequest.of( writeMode ), stream ).rowsWritten() );
      LOG.info( "Schedule \"" + clean( scheduleName ) + "\" of " + clean( user ) + " wrote " + n + " rows to "
        + clean( table ) + " of the connector connection \"" + clean( connectionId ) + "\" (" + mode + ")" );
      return new Written( n );
    } catch ( DatasetApiException e ) {
      // a REPLACE is one transaction: nothing stayed; an APPEND may have kept what the connector was given
      boolean rolledBack = mode == Mode.REPLACE;
      long kept = rolledBack ? 0 : stream.handed;
      String why = stream.limit != null ? stream.limit.getMessage() : e.getMessage();
      LOG.warn( "Schedule \"" + clean( scheduleName ) + "\" of " + clean( user ) + " couldn't write to " + clean( table )
        + " of the connector connection \"" + clean( connectionId ) + "\" (" + mode + "): " + clean( why ) );
      throw new WriteFailed( why, kept, rolledBack, null );
    }
  }

  /** {@code a.b.table}: the namespace's path, then the table; null when there is no table name. */
  static TableRef ref( String table ) {
    if ( blank( table ) ) {
      return null;
    }
    List<String> parts = Arrays.asList( table.trim().split( "\\.", -1 ) );
    String name = parts.get( parts.size() - 1 ).trim();
    if ( name.isEmpty() || parts.stream().anyMatch( p -> p.trim().isEmpty() ) ) {
      return null;
    }
    List<String> path = new ArrayList<>();
    for ( String p : parts.subList( 0, parts.size() - 1 ) ) {
      path.add( p.trim() );
    }
    return new TableRef( path.isEmpty() ? Namespace.DEFAULT : new Namespace( path ), name );
  }

  /** The rows' columns with portable types, from the classes of their values. */
  static TableSchema schema( TableRef ref, List<RowSource.Column> columns ) {
    List<Column> out = new ArrayList<>();
    for ( RowSource.Column c : columns ) {
      out.add( new Column( c.name(), portable( c.type() ), 0, 0, true ) );
    }
    return new TableSchema( ref, out );
  }

  static PortableType portable( Class<?> t ) {
    if ( t == null ) {
      return PortableType.STRING;
    }
    if ( t == Long.class || t == Integer.class || t == Short.class || t == Byte.class || t == BigInteger.class ) {
      return PortableType.INTEGER;
    }
    if ( t == Double.class || t == Float.class ) {
      return PortableType.DOUBLE;
    }
    if ( BigDecimal.class.isAssignableFrom( t ) ) {
      return PortableType.DECIMAL;
    }
    if ( t == Boolean.class ) {
      return PortableType.BOOLEAN;
    }
    if ( t == java.sql.Date.class || t == LocalDate.class ) {
      return PortableType.DATE;
    }
    if ( t == OffsetDateTime.class ) {
      return PortableType.TIMESTAMP_TZ;
    }
    if ( java.util.Date.class.isAssignableFrom( t ) || t == LocalDateTime.class ) {
      return PortableType.TIMESTAMP;
    }
    return PortableType.STRING;
  }

  /** A value as its column's portable type wants it. */
  static Object value( Object v, PortableType type ) {
    if ( v == null ) {
      return null;
    }
    return switch ( type ) {
      case INTEGER -> v instanceof Number n ? (Object) n.longValue() : Long.valueOf( v.toString().trim() );
      case DOUBLE -> v instanceof Number n ? (Object) n.doubleValue() : Double.valueOf( v.toString().trim() );
      case DECIMAL -> v instanceof BigDecimal b ? b : new BigDecimal( v.toString().trim() );
      case BOOLEAN -> v instanceof Boolean b ? b : Boolean.valueOf( v.toString().trim() );
      case DATE -> v instanceof java.sql.Date d ? d.toLocalDate() : v instanceof LocalDate d ? d
        : v instanceof java.util.Date d ? d.toInstant().atZone( ZoneId.systemDefault() ).toLocalDate() : LocalDate.parse( v.toString() );
      case TIMESTAMP -> v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime() : v instanceof LocalDateTime d ? d
        : v instanceof java.util.Date d ? LocalDateTime.ofInstant( d.toInstant(), ZoneId.systemDefault() )
        : LocalDateTime.parse( v.toString() );
      case TIMESTAMP_TZ -> v instanceof OffsetDateTime o ? o : OffsetDateTime.parse( v.toString() );
      default -> v instanceof BigDecimal b ? b.toPlainString() : v.toString();
    };
  }

  /** The report's rows as the connector reads them; counts what it handed over and keeps a row-limit refusal. */
  private static final class Stream implements RowStream {
    private final TableSchema schema;
    private final RowSource rows;
    private volatile boolean cancelled;
    volatile long handed;
    volatile RowSource.RowLimitExceeded limit;

    Stream( TableSchema schema, RowSource rows ) {
      this.schema = schema;
      this.rows = rows;
    }

    @Override
    public TableSchema schema() {
      return schema;
    }

    @Override
    public Object[] next() {
      try {
        if ( cancelled || !rows.hasNext() ) {
          return null;
        }
        Object[] in = rows.next();
        Object[] out = new Object[ schema.columns().size() ];
        for ( int i = 0; i < out.length; i++ ) {
          out[ i ] = value( i < in.length ? in[ i ] : null, schema.columns().get( i ).type() );
        }
        handed++;
        return out;
      } catch ( RowSource.RowLimitExceeded e ) {
        limit = e;
        throw e;
      }
    }

    @Override
    public void cancel() {
      cancelled = true;
    }

    @Override
    public void close() {
      // the source is closed by the caller
    }
  }

  private static boolean blank( String s ) {
    return s == null || s.isBlank();
  }

  private static String clean( String s ) {
    return s == null ? "" : s.replaceAll( "\\p{Cntrl}", "?" );
  }
}
