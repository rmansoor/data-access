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

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.FileSource;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;
import org.pentaho.platform.dataaccess.dataset.source.ColumnProfiler.ColumnProfile;
import org.pentaho.platform.dataaccess.dataset.source.ColumnProfiler.Problem;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-70: profiling a column's values, and a file's columns. */
public class DatasetProfileTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private CsvSourceAdapter csv;

  @Before
  public void setUp() {
    csv = new CsvSourceAdapter( name -> {
      Path p = folder.getRoot().toPath().resolve( name );
      return Files.exists( p ) ? Optional.of( p ) : Optional.empty();
    }, SourceLimits.standard() );
  }

  private Source file( String name, String text ) throws Exception {
    Files.write( folder.getRoot().toPath().resolve( name ), text.getBytes( StandardCharsets.UTF_8 ) );
    FileSource f = new FileSource();
    f.setPath( name );
    f.setHeaderRow( true );
    f.setDelimiter( "," );
    f.setEncoding( "UTF-8" );
    Source s = new Source();
    s.setType( SourceType.FILE );
    s.setFile( f );
    return s;
  }

  private static ColumnProfile column( DatasetProfile p, String name ) {
    return p.getColumns().stream().filter( c -> c.getName().equals( name ) ).findFirst().orElseThrow();
  }

  private static List<String> kinds( ColumnProfile c ) {
    return c.getProblems().stream().map( Problem::getKind ).collect( Collectors.toList() );
  }

  @Test
  public void countsEmptyAndDistinctValuesAndTheRange() {
    ColumnProfiler p = new ColumnProfiler( "amount", null, ColumnType.DECIMAL, null );
    for ( Object v : new Object[] { new java.math.BigDecimal( "10.5" ), 3L, null, "", new java.math.BigDecimal( "10.5" ), 99L } ) {
      p.add( v, 0 );
    }
    ColumnProfile c = p.result();
    assertEquals( 6, c.getValues() );
    assertEquals( 2, c.getEmpty() );
    assertEquals( 3, c.getDistinct() );
    assertEquals( "3", c.getMin() );
    assertEquals( "99", c.getMax() );
    assertEquals( 1.0, c.getTypeConfidence(), 0 );
    assertEquals( "RANGE", c.getHistogram().getKind() );
    assertEquals( 4, c.getHistogram().getBins().stream().mapToLong( ColumnProfiler.Bin::getCount ).sum() );
    assertEquals( List.of(), kinds( c ) );
  }

  @Test
  public void flagsAMixedColumnWithExamplesOfTheOddValuesAndTheirLines() throws Exception {
    StringBuilder text = new StringBuilder( "ID,ORDERED,AMOUNT,CODE,NOTE,REGION\n" );
    for ( int i = 1; i <= 200; i++ ) {
      // Past the first 100 lines, which types are detected from: what a sample alone would miss.
      String date = i > 100 && i % 10 == 0 ? "not a date" : String.format( "2026-01-%02d", 1 + i % 28 );
      String code = i > 100 && i % 25 == 0 ? "N/A" : String.valueOf( 1000 + i );
      text.append( i ).append( ',' ).append( date ).append( ',' ).append( i * 1.5 ).append( ',' ).append( code ).append( ',' )
        .append( i % 3 == 0 ? "x" : "" ).append( ",East\n" );
    }
    DatasetProfile p = csv.profile( file( "orders.csv", text.toString() ), 100_000, null );
    assertEquals( 200, p.getRows() );
    assertFalse( p.isTruncated() );
    assertEquals( DatasetProfile.TypesFrom.FILE, p.getTypesFrom() );

    // Detection reads the first lines, where every date parses; 10 of the 200 don't.
    ColumnProfile ordered = column( p, "ORDERED" );
    assertEquals( ColumnType.DATE, ordered.getType() );
    assertEquals( 0.95, ordered.getTypeConfidence(), 0.001 );
    Problem mismatch = ordered.getProblems().get( 0 );
    assertEquals( "TYPE_MISMATCH", mismatch.getKind() );
    assertEquals( 0.05, mismatch.getShare(), 0.001 );
    assertEquals( "not a date", mismatch.getExamples().get( 0 ).getValue() );
    // Row 110 is line 111: the header is line 1.
    assertEquals( 111, mismatch.getExamples().get( 0 ).getLine() );
    assertEquals( ColumnProfiler.MAX_EXAMPLES, mismatch.getExamples().size() );
    assertNotNull( ordered.getMin() );

    // A whole-number column whose later values include text.
    ColumnProfile code = column( p, "CODE" );
    assertTrue( kinds( code ).toString(), kinds( code ).contains( "TYPE_MISMATCH" ) );
    assertEquals( "N/A", code.getProblems().get( 0 ).getExamples().get( 0 ).getValue() );
    assertEquals( 126, code.getProblems().get( 0 ).getExamples().get( 0 ).getLine() );

    assertEquals( List.of( "MOSTLY_EMPTY" ), kinds( column( p, "NOTE" ) ) );
    assertEquals( List.of( "CONSTANT" ), kinds( column( p, "REGION" ) ) );
    assertEquals( "TOP", column( p, "REGION" ).getHistogram().getKind() );
    assertEquals( 200, column( p, "REGION" ).getHistogram().getBins().get( 0 ).getCount() );
    assertEquals( "1", column( p, "ID" ).getMin() );
    assertEquals( "200", column( p, "ID" ).getMax() );
    assertEquals( 1.0, column( p, "ID" ).getTypeConfidence(), 0 );
  }

  @Test
  public void flagsATextColumnOfMostlyNumbers() {
    ColumnProfiler p = new ColumnProfiler( "zip", null, ColumnType.STRING, t -> t );
    for ( int i = 0; i < 95; i++ ) {
      p.add( String.valueOf( 10000 + i ), i + 2 );
    }
    for ( int i = 0; i < 5; i++ ) {
      p.add( "unknown", 100 + i );
    }
    ColumnProfile c = p.result();
    assertEquals( List.of( "MOSTLY_NUMBERS" ), kinds( c ) );
    assertEquals( 0.05, c.getProblems().get( 0 ).getShare(), 0.0001 );
    assertEquals( 100, c.getProblems().get( 0 ).getExamples().get( 0 ).getLine() );
    assertEquals( Integer.valueOf( 5 ), c.getMinLength() );
    assertEquals( Integer.valueOf( 7 ), c.getMaxLength() );
  }

  @Test
  public void stopsAtTheLimitAndSaysThereIsMore() throws Exception {
    StringBuilder text = new StringBuilder( "N\n" );
    for ( int i = 0; i < 50; i++ ) {
      text.append( i ).append( '\n' );
    }
    DatasetProfile p = csv.profile( file( "n.csv", text.toString() ), 20, null );
    assertEquals( 20, p.getRows() );
    assertTrue( p.isTruncated() );
    assertEquals( 20, p.getColumns().get( 0 ).getValues() );
  }

  @Test
  public void flagsAnEmptyColumn() {
    ColumnProfiler p = new ColumnProfiler( "x", null, ColumnType.STRING, t -> t );
    p.add( "", 2 );
    p.add( null, 3 );
    ColumnProfile c = p.result();
    assertEquals( List.of( "ALL_EMPTY" ), kinds( c ) );
    assertNull( c.getHistogram() );
    assertNull( c.getTypeConfidence() );
  }

  /** A CSV of {@code rows} orders: 8 columns, every NOTE distinct. */
  private static String orders( int rows ) {
    StringBuilder text = new StringBuilder( "ORDERNUMBER,ORDERDATE,STATUS,QUANTITY,PRICE,CUSTOMER,COUNTRY,NOTE\n" );
    String[] statuses = { "Shipped", "On Hold", "Cancelled", "Resolved" };
    for ( int i = 0; i < rows; i++ ) {
      text.append( 10_000 + i ).append( ',' ).append( String.format( "2026-%02d-%02d", 1 + i % 12, 1 + i % 28 ) ).append( ',' )
        .append( statuses[ i % 4 ] ).append( ',' ).append( i % 97 ).append( ',' ).append( 10 + ( i % 500 ) / 7.0 ).append( ',' )
        .append( "Customer " ).append( i % 3000 ).append( ',' ).append( i % 2 == 0 ? "USA" : "France" ).append( ",note " ).append( i )
        .append( '\n' );
    }
    return text.toString();
  }

  private long nanosToProfile( Source source, int rows ) throws Exception {
    long start = System.nanoTime();
    assertEquals( rows, csv.profile( source, rows, null ).getRows() );
    return System.nanoTime() - start;
  }

  /**
   * Profiling grows with the file, not faster. Measured against a file a tenth of the size in the same run, so a slow
   * or busy machine slows both alike: each is timed several times, alternately, and its fastest time counts. Ten times
   * the rows takes about ten times as long; a cost that grew with the square of the rows would take a hundred times.
   */
  @Test
  public void profilingAHundredThousandRowsTakesAboutTenTimesAsLongAsTenThousand() throws Exception {
    Source small = file( "small.csv", orders( 10_000 ) );
    Source big = file( "big.csv", orders( 100_000 ) );
    nanosToProfile( small, 10_000 );                    // warm up: the first run also compiles the code
    long fastestSmall = Long.MAX_VALUE;
    long fastestBig = Long.MAX_VALUE;
    for ( int i = 0; i < 3; i++ ) {
      fastestSmall = Math.min( fastestSmall, nanosToProfile( small, 10_000 ) );
      fastestBig = Math.min( fastestBig, nanosToProfile( big, 100_000 ) );
      fastestSmall = Math.min( fastestSmall, nanosToProfile( small, 10_000 ) );
    }
    double ratio = (double) fastestBig / fastestSmall;
    System.out.printf( "Profiled 10,000 rows in %d ms and 100,000 in %d ms (x%.1f)%n", fastestSmall / 1_000_000, fastestBig / 1_000_000,
      ratio );
    assertTrue( "100,000 rows took " + String.format( "%.1f", ratio ) + " times as long as 10,000", ratio < 30 );
  }

  @Test
  public void aHundredThousandRowProfileCountsDistinctValuesOnlyUpToItsLimit() throws Exception {
    DatasetProfile p = csv.profile( file( "big.csv", orders( 100_000 ) ), 100_000, null );
    assertEquals( 100_000, p.getRows() );
    assertEquals( 1.0, column( p, "ORDERDATE" ).getTypeConfidence(), 0 );
    // More distinct values than are counted: a lower bound.
    assertEquals( Boolean.TRUE, column( p, "NOTE" ).getDistinctAtLeast() );
    assertEquals( ColumnProfiler.MAX_DISTINCT, column( p, "NOTE" ).getDistinct() );
    assertEquals( Boolean.TRUE, column( p, "PRICE" ).getHistogram().getApproximate() );
  }
}
