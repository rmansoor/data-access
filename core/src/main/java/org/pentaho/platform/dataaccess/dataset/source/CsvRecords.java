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

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.Reader;

/**
 * Reads a delimited text file record by record (CWBA-516). A line may end in CRLF, LF or CR, also mixed in one file,
 * and a record goes on over the next lines while a quoted value is open; its line breaks come out as LF.
 * <p>
 * Where a quoted value starts and ends is decided as {@code CSVTokenizer} decides it, which then splits the record:
 * only a quote that starts a value opens it, so a lone quote inside a value ({@code 5" pipe}) is just text. Kettle's
 * own reader counts every quote, joins such a line with the ones after it, and drops a record that is still open at the
 * end of the file.
 */
final class CsvRecords implements Closeable {

  /** The longest record read, in characters: one unclosed quote must not take the rest of a big file into memory. */
  static final int MAX_RECORD = 8 * 1024 * 1024;

  private final BufferedReader reader;
  private final String delimiter;
  private final String quote;
  private final int maxRecord;
  private final StringBuilder record = new StringBuilder( 1000 );
  private long lines;
  private long line;

  CsvRecords( Reader reader, String delimiter, String quote ) {
    this( reader, delimiter, quote, MAX_RECORD );
  }

  CsvRecords( Reader reader, String delimiter, String quote, int maxRecord ) {
    this.reader = reader instanceof BufferedReader ? (BufferedReader) reader : new BufferedReader( reader );
    this.delimiter = delimiter;
    this.quote = quote == null ? "" : quote;
    this.maxRecord = maxRecord;
  }

  /** The line of the file the last record started on, from 1. */
  long line() {
    return line;
  }

  /** The next record without its line end, or null at the end of the file. */
  String next() throws IOException {
    record.setLength( 0 );
    line = lines + 1;
    if ( !readLine() ) {
      return null;
    }
    // The tokenizer trims the record, so a first value after spaces may be quoted too.
    int at = 0;
    while ( at < record.length() && record.charAt( at ) <= ' ' ) {
      at++;
    }
    while ( !quote.isEmpty() && !delimiter.isEmpty() && at < record.length() ) {
      if ( !quoteAt( at ) ) {
        int end = record.indexOf( delimiter, at );
        if ( end < 0 ) {
          break;
        }
        at = end + delimiter.length();
        continue;
      }
      at = afterQuoted( at + quote.length() ) + delimiter.length();
    }
    return record.toString();
  }

  /** Where the quoted value whose text starts at {@code from} ends, after its closing quote; reads on until it closes. */
  private int afterQuoted( int from ) throws IOException {
    long opened = lines;
    int at = from;
    while ( true ) {
      int end = record.indexOf( quote, at );
      if ( end >= 0 ) {
        int after = end + quote.length();
        if ( !quoteAt( after ) ) {
          return after;
        }
        at = after + quote.length();
        continue;
      }
      at = record.length();
      record.append( '\n' );
      if ( !readLine() ) {
        throw new IOException( "the quoted value that starts on line " + opened + " is never closed" );
      }
    }
  }

  private boolean quoteAt( int at ) {
    return at + quote.length() <= record.length() && quote.contentEquals( record.subSequence( at, at + quote.length() ) );
  }

  /** Appends the next line to the record; false at the end of the file. */
  private boolean readLine() throws IOException {
    int before = record.length();
    int c;
    while ( ( c = reader.read() ) >= 0 ) {
      if ( c == '\n' || c == '\r' ) {
        if ( c == '\r' ) {
          reader.mark( 1 );
          if ( reader.read() != '\n' ) {
            reader.reset();
          }
        }
        lines++;
        return true;
      }
      if ( record.length() >= maxRecord ) {
        throw new IOException( "the record that starts on line " + line + " is longer than " + maxRecord
          + " characters; a quoted value may not be closed" );
      }
      record.append( (char) c );
    }
    if ( record.length() == before ) {
      return false;
    }
    lines++;
    return true;
  }

  @Override
  public void close() throws IOException {
    reader.close();
  }
}
