/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import java.util.List;

/**
 * A source's rows as text, for comparing two ways of reading it (CWBA-1055): the column names, the first rows (an
 * absent value is {@code ""}) and how many rows there were in all. Never logged or reported: only counts and names leave
 * the server's memory.
 */
public record RowsSample( List<String> columns, List<List<String>> rows, long total ) {

  /** The first difference: its row (1 is the first) and column; or null when the two are equal. */
  public record Difference( String what, long row, String column ) { }

  /**
   * Compares {@code this} (read the old way) with {@code other}: the same column names in the same order, the same row
   * count, and the same kept rows, values equal as text or as numbers ({@code 1.50} is {@code 1.5}). Only where they
   * differ is reported, never a value.
   */
  public Difference compare( RowsSample other ) {
    if ( !columns.equals( other.columns ) ) {
      for ( int i = 0; i < Math.max( columns.size(), other.columns.size() ); i++ ) {
        String a = i < columns.size() ? columns.get( i ) : null;
        String b = i < other.columns.size() ? other.columns.get( i ) : null;
        if ( a == null || !a.equals( b ) ) {
          return new Difference( "columns", 0, a != null ? a : b );
        }
      }
    }
    if ( total != other.total ) {
      return new Difference( "rows", 0, null );
    }
    int kept = Math.min( rows.size(), other.rows.size() );
    for ( int r = 0; r < kept; r++ ) {
      List<String> x = rows.get( r );
      List<String> y = other.rows.get( r );
      for ( int c = 0; c < columns.size(); c++ ) {
        if ( !same( c < x.size() ? x.get( c ) : "", c < y.size() ? y.get( c ) : "" ) ) {
          return new Difference( "value", r + 1L, columns.get( c ) );
        }
      }
    }
    return null;
  }

  static boolean same( String a, String b ) {
    String x = a == null ? "" : a.trim();
    String y = b == null ? "" : b.trim();
    if ( x.equals( y ) ) {
      return true;
    }
    try {
      return new java.math.BigDecimal( x ).compareTo( new java.math.BigDecimal( y ) ) == 0;
    } catch ( NumberFormatException e ) {
      return false;
    }
  }
}
