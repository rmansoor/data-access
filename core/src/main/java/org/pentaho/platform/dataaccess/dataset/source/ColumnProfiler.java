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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;

/**
 * Profiles one column from its values, one at a time: how many are empty, distinct, the smallest and largest, a
 * small histogram, how many fit the column's type (with examples of those that don't), and the problems that
 * make a file worth a second look, in codes the console words. Memory stays bounded whatever the row count:
 * distinct values are counted exactly up to {@link #MAX_DISTINCT}, and the histogram is drawn from a sample of
 * {@link #RESERVOIR} values.
 */
public final class ColumnProfiler {

  static final int MAX_DISTINCT = 10_000;
  static final int RESERVOIR = 5_000;
  static final int MAX_EXAMPLES = 5;
  static final int BINS = 10;
  static final int TOP = 5;

  /** Below this share of values that fit, a text column of mostly numbers is worth flagging. */
  private static final double MOSTLY = 0.8;

  private final String name;
  private final String table;
  private final ColumnType type;
  /** Whether the values are checked against the type (file text); a database's values already have it. */
  private final boolean checkType;
  /** Parses a value as the column's type: a Long, BigDecimal, Boolean, or an ISO date or timestamp string. */
  private final Function<String, Object> parser;

  private long count;
  private long empty;
  private long fitting;
  private long numeric;
  private final List<Example> misfits = new ArrayList<>();
  private final List<Example> nonNumeric = new ArrayList<>();
  private final Map<String, Long> distinct = new HashMap<>();
  private boolean distinctCapped;
  private Comparable<Object> min;
  private Comparable<Object> max;
  private int minLength = Integer.MAX_VALUE;
  private int maxLength = -1;
  private final double[] reservoir = new double[ RESERVOIR ];
  private long seen;
  private final Random random = new Random( 42 );

  /**
   * @param parser how text becomes the type's value (throwing when it doesn't fit); null for values that already
   *               have their type, as a database's do
   */
  public ColumnProfiler( String name, String table, ColumnType type, Function<String, Object> parser ) {
    this.name = name;
    this.table = table;
    this.type = type == null ? ColumnType.STRING : type;
    this.checkType = parser != null;
    this.parser = parser;
  }

  /** Adds a value read on {@code line} (0 when unknown): text from a file, or a database's typed value. */
  public void add( Object raw, long line ) {
    count++;
    String text = raw == null ? null : raw.toString();
    if ( text == null || text.trim().isEmpty() ) {
      empty++;
      return;
    }
    countDistinct( text );
    Object value = raw;
    if ( checkType ) {
      try {
        value = type == ColumnType.STRING ? text : parser.apply( text );
        fitting++;
      } catch ( RuntimeException e ) {
        if ( misfits.size() < MAX_EXAMPLES ) {
          misfits.add( new Example( text, line ) );
        }
        return;
      }
    } else {
      fitting++;
    }
    if ( type == ColumnType.STRING ) {
      minLength = Math.min( minLength, text.length() );
      maxLength = Math.max( maxLength, text.length() );
      if ( looksNumeric( text ) ) {
        numeric++;
      } else if ( nonNumeric.size() < MAX_EXAMPLES ) {
        nonNumeric.add( new Example( text, line ) );
      }
      return;
    }
    Comparable<Object> key = sortKey( value );
    if ( key != null ) {
      if ( min == null || key.compareTo( min ) < 0 ) {
        min = key;
      }
      if ( max == null || key.compareTo( max ) > 0 ) {
        max = key;
      }
      Double d = asNumber( value );
      if ( d != null ) {
        sample( d );
      }
    }
  }

  private void countDistinct( String text ) {
    Long n = distinct.get( text );
    if ( n != null ) {
      distinct.put( text, n + 1 );
    } else if ( distinct.size() < MAX_DISTINCT ) {
      distinct.put( text, 1L );
    } else {
      distinctCapped = true;
    }
  }

  /** Algorithm R: every value has the same chance of being in the reservoir. */
  private void sample( double d ) {
    if ( seen < RESERVOIR ) {
      reservoir[ (int) seen ] = d;
    } else {
      long j = (long) ( random.nextDouble() * ( seen + 1 ) );
      if ( j < RESERVOIR ) {
        reservoir[ (int) j ] = d;
      }
    }
    seen++;
  }

  @SuppressWarnings( "unchecked" )
  private static Comparable<Object> sortKey( Object v ) {
    if ( v instanceof Number ) {
      return (Comparable<Object>) (Comparable<?>) new BigDecimal( v.toString() );
    }
    if ( v instanceof Comparable ) {
      return (Comparable<Object>) v;
    }
    return v == null ? null : (Comparable<Object>) (Comparable<?>) v.toString();
  }

  /** A number to draw the histogram with: numbers as they are, dates as days since 1970, timestamps as seconds. */
  private static Double asNumber( Object v ) {
    if ( v instanceof Number ) {
      return ( (Number) v ).doubleValue();
    }
    if ( v instanceof Boolean ) {
      return null;
    }
    String s = v.toString();
    try {
      if ( s.length() == 10 ) {
        return (double) LocalDate.parse( s ).toEpochDay();
      }
      return (double) LocalDateTime.parse( s.replace( ' ', 'T' ) ).toEpochSecond( java.time.ZoneOffset.UTC );
    } catch ( RuntimeException e ) {
      return null;
    }
  }

  static boolean looksNumeric( String text ) {
    String t = text.trim().replace( ",", "" );
    if ( t.startsWith( "$" ) || t.startsWith( "€" ) || t.startsWith( "£" ) ) {
      t = t.substring( 1 );
    }
    if ( t.endsWith( "%" ) ) {
      t = t.substring( 0, t.length() - 1 );
    }
    try {
      new BigDecimal( t );
      return true;
    } catch ( NumberFormatException e ) {
      return false;
    }
  }

  // ------------------------------------------------------------------------------------------------

  /** The column's profile so far. */
  public ColumnProfile result() {
    ColumnProfile p = new ColumnProfile();
    p.name = name;
    p.table = table;
    p.type = type;
    p.values = count;
    p.empty = empty;
    long present = count - empty;
    p.distinct = distinct.size();
    p.distinctAtLeast = distinctCapped;
    if ( checkType && present > 0 ) {
      p.typeConfidence = round( (double) fitting / present );
    } else if ( present > 0 ) {
      p.typeConfidence = 1.0;
    }
    if ( type == ColumnType.STRING ) {
      if ( maxLength >= 0 ) {
        p.minLength = minLength;
        p.maxLength = maxLength;
      }
    } else {
      p.min = min == null ? null : display( min );
      p.max = max == null ? null : display( max );
    }
    p.histogram = histogram( present );

    List<Problem> problems = new ArrayList<>();
    if ( count > 0 && present == 0 ) {
      problems.add( new Problem( "ALL_EMPTY", null, null ) );
    } else if ( count > 0 && empty * 2 > count ) {
      problems.add( new Problem( "MOSTLY_EMPTY", round( (double) empty / count ), null ) );
    }
    long misfit = present - fitting;
    if ( checkType && misfit > 0 && type != ColumnType.STRING ) {
      problems.add( new Problem( "TYPE_MISMATCH", round( (double) misfit / present ), new ArrayList<>( misfits ) ) );
    }
    if ( type == ColumnType.STRING && present > 0 && numeric < present && numeric >= MOSTLY * present ) {
      problems.add( new Problem( "MOSTLY_NUMBERS", round( (double) ( present - numeric ) / present ), new ArrayList<>( nonNumeric ) ) );
    }
    // Every value the same says something only of a column that is mostly filled in (else it's a marker).
    if ( present > 1 && empty * 2 <= count && distinct.size() == 1 && !distinctCapped ) {
      Problem constant = new Problem( "CONSTANT", null, List.of( new Example( distinct.keySet().iterator().next(), 0 ) ) );
      problems.add( constant );
    }
    p.problems = problems;
    return p;
  }

  private static Object display( Comparable<Object> v ) {
    Object o = v;
    return o instanceof BigDecimal ? ( (BigDecimal) o ).stripTrailingZeros().toPlainString() : o.toString();
  }

  private Histogram histogram( long present ) {
    if ( present == 0 ) {
      return null;
    }
    int n = (int) Math.min( seen, RESERVOIR );
    if ( n > 0 && type != ColumnType.BOOLEAN ) {
      double lo = Double.MAX_VALUE;
      double hi = -Double.MAX_VALUE;
      for ( int i = 0; i < n; i++ ) {
        lo = Math.min( lo, reservoir[ i ] );
        hi = Math.max( hi, reservoir[ i ] );
      }
      int bins = lo == hi ? 1 : BINS;
      long[] counts = new long[ bins ];
      double width = ( hi - lo ) / bins;
      for ( int i = 0; i < n; i++ ) {
        int b = width == 0 ? 0 : (int) Math.min( bins - 1, ( reservoir[ i ] - lo ) / width );
        counts[ b ]++;
      }
      // Scaled to every value that fit, not just the sampled ones.
      double scale = (double) seen / n;
      List<Bin> out = new ArrayList<>();
      for ( int b = 0; b < bins; b++ ) {
        out.add( new Bin( lo + b * width, b == bins - 1 ? hi : lo + ( b + 1 ) * width, null, Math.round( counts[ b ] * scale ) ) );
      }
      return new Histogram( "RANGE", out, seen > RESERVOIR );
    }
    List<Bin> top = new ArrayList<>();
    distinct.entrySet().stream()
      .sorted( Map.Entry.<String, Long>comparingByValue( Comparator.reverseOrder() ).thenComparing( Map.Entry.comparingByKey() ) )
      .limit( TOP )
      .forEach( e -> top.add( new Bin( null, null, e.getKey(), e.getValue() ) ) );
    return top.isEmpty() ? null : new Histogram( "TOP", top, distinctCapped );
  }

  private static double round( double share ) {
    return Math.round( share * 1000 ) / 1000.0;
  }

  // ------------------------------------------------------------------------------------------------

  /** One column's profile. Shares are from 0 to 1, rounded to a tenth of a percent. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "name", "table", "type", "values", "empty", "distinct", "distinctAtLeast", "typeConfidence", "min", "max",
    "minLength", "maxLength", "histogram", "problems" } )
  public static final class ColumnProfile {
    private String name;
    private String table;
    private ColumnType type;
    private long values;
    private long empty;
    private long distinct;
    private Boolean distinctAtLeast;
    private Double typeConfidence;
    private Object min;
    private Object max;
    private Integer minLength;
    private Integer maxLength;
    private Histogram histogram;
    private List<Problem> problems;

    public String getName() {
      return name;
    }

    public String getTable() {
      return table;
    }

    /** The type the column is read as. */
    public ColumnType getType() {
      return type;
    }

    /** Values read, empty ones included. */
    public long getValues() {
      return values;
    }

    public long getEmpty() {
      return empty;
    }

    public long getDistinct() {
      return distinct;
    }

    /** True when there were more distinct values than were counted ({@code distinct} is then a lower bound). */
    public Boolean getDistinctAtLeast() {
      return distinctAtLeast ? Boolean.TRUE : null;
    }

    /** The share of non-empty values that read as {@code type}; 1 for a database's values. */
    public Double getTypeConfidence() {
      return typeConfidence;
    }

    /** Numbers, dates and timestamps: the smallest value (dates as ISO text). */
    public Object getMin() {
      return min;
    }

    public Object getMax() {
      return max;
    }

    /** Text: the shortest and longest value's length. */
    public Integer getMinLength() {
      return minLength;
    }

    public Integer getMaxLength() {
      return maxLength;
    }

    public Histogram getHistogram() {
      return histogram;
    }

    public List<Problem> getProblems() {
      return problems;
    }
  }

  /**
   * RANGE: equal-width bins between the smallest and largest value (dates in days since 1970, timestamps in
   * seconds), counts scaled from a sample when {@code approximate}. TOP: the most frequent values.
   */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "kind", "bins", "approximate" } )
  public static final class Histogram {
    private final String kind;
    private final List<Bin> bins;
    private final boolean approximate;

    Histogram( String kind, List<Bin> bins, boolean approximate ) {
      this.kind = kind;
      this.bins = bins;
      this.approximate = approximate;
    }

    public String getKind() {
      return kind;
    }

    public List<Bin> getBins() {
      return bins;
    }

    public Boolean getApproximate() {
      return approximate ? Boolean.TRUE : null;
    }
  }

  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "from", "to", "value", "count" } )
  public static final class Bin {
    private final Double from;
    private final Double to;
    private final String value;
    private final long count;

    Bin( Double from, Double to, String value, long count ) {
      this.from = from;
      this.to = to;
      this.value = value;
      this.count = count;
    }

    public Double getFrom() {
      return from;
    }

    public Double getTo() {
      return to;
    }

    public String getValue() {
      return value;
    }

    public long getCount() {
      return count;
    }
  }

  /**
   * Something to look at, as a code the console words: ALL_EMPTY, MOSTLY_EMPTY (share empty), TYPE_MISMATCH (share
   * of non-empty values that don't read as the type, with examples), MOSTLY_NUMBERS (a text column whose values
   * are mostly numbers: share that aren't, with examples), CONSTANT (every value the same, as the example).
   */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  @JsonPropertyOrder( { "kind", "share", "examples" } )
  public static final class Problem {
    private final String kind;
    private final Double share;
    private final List<Example> examples;

    Problem( String kind, Double share, List<Example> examples ) {
      this.kind = kind;
      this.share = share;
      this.examples = examples;
    }

    public String getKind() {
      return kind;
    }

    public Double getShare() {
      return share;
    }

    public List<Example> getExamples() {
      return examples;
    }
  }

  /** A value and the line it was read on (in the file, header included; absent when unknown). */
  @JsonInclude( JsonInclude.Include.NON_DEFAULT )
  @JsonPropertyOrder( { "value", "line" } )
  public static final class Example {
    private final String value;
    private final long line;

    Example( String value, long line ) {
      this.value = value.length() > 80 ? value.substring( 0, 80 ) + "…" : value;
      this.line = line;
    }

    public String getValue() {
      return value;
    }

    public long getLine() {
      return line;
    }
  }
}
