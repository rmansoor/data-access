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
package org.pentaho.platform.dataaccess.dataset;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

/**
 * Captures everything logged under a logger name, at every level, while open: each event's message and, when it has
 * one, its exception's whole stack trace (messages and causes), as the server's log file would hold them.
 */
public final class LogCapture implements AutoCloseable {

  private final List<String> lines = new CopyOnWriteArrayList<>();
  private final LoggerContext context;
  private final String name;
  private final AbstractAppender appender;
  private final boolean added;
  private final Level before;

  public LogCapture( String loggerName ) {
    this.context = (LoggerContext) LogManager.getContext( false );
    this.name = loggerName;
    this.appender = new AbstractAppender( "capture-" + UUID.randomUUID(), null, null, true, Property.EMPTY_ARRAY ) {
      @Override
      public void append( LogEvent event ) {
        StringBuilder b = new StringBuilder( event.getLevel() + " [" + event.getLoggerName() + "] "
          + event.getMessage().getFormattedMessage() );
        if ( event.getThrown() != null ) {
          StringWriter w = new StringWriter();
          event.getThrown().printStackTrace( new PrintWriter( w ) );
          b.append( '\n' ).append( w );
        }
        lines.add( b.toString() );
      }
    };
    appender.start();
    Configuration config = context.getConfiguration();
    LoggerConfig own = config.getLoggerConfig( loggerName );
    if ( !own.getName().equals( loggerName ) ) {
      own = new LoggerConfig( loggerName, Level.ALL, true );
      config.addLogger( loggerName, own );
      added = true;
    } else {
      added = false;
    }
    before = own.getLevel();
    own.setLevel( Level.ALL );
    own.addAppender( appender, Level.ALL, null );
    context.updateLoggers();
  }

  /** Everything logged so far. */
  public List<String> lines() {
    return List.copyOf( lines );
  }

  @Override
  public void close() {
    Configuration config = context.getConfiguration();
    if ( added ) {
      config.removeLogger( name );
    } else {
      config.getLoggerConfig( name ).removeAppender( appender.getName() );
      config.getLoggerConfig( name ).setLevel( before );
    }
    context.updateLoggers();
    appender.stop();
  }
}
