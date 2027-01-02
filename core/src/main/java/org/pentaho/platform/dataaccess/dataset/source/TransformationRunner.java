/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.logging.KettleLogStore;
import org.pentaho.di.core.logging.LogLevel;
import org.pentaho.di.core.row.RowMetaInterface;
import org.pentaho.di.core.row.ValueMetaInterface;
import org.pentaho.di.trans.Trans;
import org.pentaho.di.trans.TransMeta;
import org.pentaho.di.trans.step.RowAdapter;
import org.pentaho.di.trans.step.StepInterface;
import org.pentaho.di.trans.step.StepMeta;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs a PDI transformation for a dataset (CWBA-78): its chosen step's rows written as CSV (a header, then one line per
 * row; dates as {@code yyyy-MM-dd HH:mm:ss}, numbers plain), and the run's log.
 */
public interface TransformationRunner {

  /** What a run did. */
  final class Result {
    public final boolean ok;
    public final long rows;
    public final String log;
    public final String error;

    public Result( boolean ok, long rows, String log, String error ) {
      this.ok = ok;
      this.rows = rows;
      this.log = log;
      this.error = error;
    }
  }

  /** What a transformation offers: its steps, and its parameters with their defaults. */
  final class Described {
    public final List<String> steps;
    public final Map<String, String> parameters;

    public Described( List<String> steps, Map<String, String> parameters ) {
      this.steps = steps;
      this.parameters = parameters;
    }

    public List<String> getSteps() {
      return steps;
    }

    public Map<String, String> getParameters() {
      return parameters;
    }
  }

  Described describe( byte[] ktr ) throws IOException;

  Result run( byte[] ktr, String step, Map<String, String> parameters, OutputStream csv ) throws IOException;

  /** The message when the server has no Kettle engine (CWBA-885), as the server's own answers word it. */
  String NO_ENGINE = "This needs the Pipelines plugin";

  /**
   * The server's runner (CWBA-885): Kettle's, when this plugin sees the engine (the server's Pipelines plugin is
   * installed, and data-access's class loader has it as parent), else one that answers {@link #NO_ENGINE}. Kettle's
   * runner is not even loaded without the engine, so data-access starts without it.
   */
  static TransformationRunner platform() {
    return engineInstalled( TransformationRunner.class.getClassLoader() ) ? new Kettle() : new NoEngine();
  }

  /** Whether {@code loader} sees Kettle's engine. */
  static boolean engineInstalled( ClassLoader loader ) {
    try {
      Class.forName( "org.pentaho.di.trans.Trans", false, loader );
      return true;
    } catch ( ClassNotFoundException | LinkageError e ) {
      return false;
    }
  }

  /** Without the engine: every call answers {@link #NO_ENGINE}. */
  final class NoEngine implements TransformationRunner {
    @Override
    public Described describe( byte[] ktr ) throws IOException {
      throw new IOException( NO_ENGINE );
    }

    @Override
    public Result run( byte[] ktr, String step, Map<String, String> parameters, OutputStream csv ) throws IOException {
      throw new IOException( NO_ENGINE );
    }
  }

  /** In this server, with its Kettle. */
  final class Kettle implements TransformationRunner {

    private static TransMeta meta( byte[] ktr ) throws IOException {
      try {
        if ( !KettleEnvironment.isInitialized() ) {
          KettleEnvironment.init( false );
        }
        return new TransMeta( new ByteArrayInputStream( ktr ), null, true, null, null );
      } catch ( Exception e ) {
        throw new IOException( "The transformation can't be read: " + e.getMessage(), e );
      }
    }

    @Override
    public Described describe( byte[] ktr ) throws IOException {
      TransMeta meta = meta( ktr );
      List<String> steps = new ArrayList<>();
      meta.getSteps().forEach( s -> steps.add( s.getName() ) );
      Map<String, String> params = new LinkedHashMap<>();
      for ( String p : meta.listParameters() ) {
        try {
          params.put( p, meta.getParameterDefault( p ) );
        } catch ( Exception e ) {
          params.put( p, null );
        }
      }
      return new Described( steps, params );
    }

    @Override
    public Result run( byte[] ktr, String stepName, Map<String, String> parameters, OutputStream csv ) throws IOException {
      TransMeta meta = meta( ktr );
      StepMeta stepMeta = meta.findStep( stepName );
      if ( stepMeta == null ) {
        throw new IOException( "The transformation has no step named \"" + stepName + "\"" );
      }
      Writer out = new OutputStreamWriter( csv, StandardCharsets.UTF_8 );
      AtomicLong rows = new AtomicLong();
      AtomicReference<IOException> failed = new AtomicReference<>();
      Trans trans = new Trans( meta );
      trans.setLogLevel( LogLevel.BASIC );
      try {
        for ( Map.Entry<String, String> p : parameters.entrySet() ) {
          try {
            trans.setParameterValue( p.getKey(), p.getValue() );
          } catch ( org.pentaho.di.core.parameters.UnknownParamException e ) {
            throw new IOException( "The transformation has no parameter \"" + p.getKey() + "\"" );
          }
        }
        trans.activateParameters();
        // The header from the step's fields, so a run that writes no rows still names its columns.
        RowMetaInterface fields = meta.getStepFields( stepMeta );
        out.write( line( fields.getFieldNames(), null, null ) );
        trans.prepareExecution( null );
        StepInterface step = trans.findRunThread( stepName );
        step.addRowListener( new RowAdapter() {
          @Override
          public void rowWrittenEvent( RowMetaInterface rowMeta, Object[] row ) {
            if ( failed.get() != null ) {
              return;
            }
            try {
              out.write( line( null, rowMeta, row ) );
              rows.incrementAndGet();
            } catch ( IOException e ) {
              failed.set( e );
              trans.stopAll();
            }
          }
        } );
        trans.startThreads();
        trans.waitUntilFinished();
        out.flush();
      } catch ( IOException e ) {
        throw e;
      } catch ( Exception e ) {
        return new Result( false, rows.get(), log( trans ), e.getMessage() );
      }
      if ( failed.get() != null ) {
        throw failed.get();
      }
      String log = log( trans );
      return trans.getErrors() > 0 ? new Result( false, rows.get(), log, trans.getErrors() + " error(s) in the run" )
        : new Result( true, rows.get(), log, null );
    }

    private static String log( Trans trans ) {
      try {
        String id = trans.getLogChannelId();
        String text = KettleLogStore.getAppender().getBuffer( id, false ).toString();
        KettleLogStore.discardLines( id, true );
        return text.length() > 100_000 ? text.substring( text.length() - 100_000 ) : text;
      } catch ( RuntimeException e ) {
        return "";
      }
    }

    /** A CSV line: the names, or the row's values as plain text. */
    static String line( String[] names, RowMetaInterface rowMeta, Object[] row ) {
      StringBuilder b = new StringBuilder();
      int n = names != null ? names.length : rowMeta.size();
      for ( int i = 0; i < n; i++ ) {
        if ( i > 0 ) {
          b.append( ',' );
        }
        String v = names != null ? names[ i ] : text( rowMeta.getValueMeta( i ), i < row.length ? row[ i ] : null );
        if ( v != null ) {
          b.append( v.contains( "," ) || v.contains( "\"" ) || v.contains( "\n" ) || v.contains( "\r" ) ? "\"" + v.replace( "\"", "\"\"" ) + "\"" : v );
        }
      }
      return b.append( '\n' ).toString();
    }

    private static String text( ValueMetaInterface vm, Object v ) {
      if ( v == null ) {
        return null;
      }
      try {
        switch ( vm.getType() ) {
          case ValueMetaInterface.TYPE_DATE:
          case ValueMetaInterface.TYPE_TIMESTAMP:
            java.util.Date d = vm.getDate( v );
            return d == null ? null : new SimpleDateFormat( "yyyy-MM-dd HH:mm:ss" ).format( d );
          case ValueMetaInterface.TYPE_NUMBER:
            Double n = vm.getNumber( v );
            return n == null ? null : BigDecimal.valueOf( n ).stripTrailingZeros().toPlainString();
          case ValueMetaInterface.TYPE_BIGNUMBER:
            BigDecimal big = vm.getBigNumber( v );
            return big == null ? null : big.toPlainString();
          case ValueMetaInterface.TYPE_INTEGER:
            Long l = vm.getInteger( v );
            return l == null ? null : l.toString();
          case ValueMetaInterface.TYPE_BOOLEAN:
            Boolean bo = vm.getBoolean( v );
            return bo == null ? null : bo.toString();
          default:
            return vm.getString( v );
        }
      } catch ( Exception e ) {
        return String.valueOf( v );
      }
    }
  }
}
