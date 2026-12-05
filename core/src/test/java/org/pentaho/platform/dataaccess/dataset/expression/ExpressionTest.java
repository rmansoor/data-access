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

package org.pentaho.platform.dataaccess.dataset.expression;

import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/** CWBA-74: one calculation language, translated for Pentaho Metadata, SQL and MDX. */
public class ExpressionTest {

  @Test
  public void readsAndTranslatesACalculatedMeasure() {
    Expression e = Expression.parse( "[Profit] / [Sales]" );
    assertEquals( List.of( "Profit", "Sales" ), e.references() );
    assertEquals( "CASE([LT.Sales] = 0; NULL(); ([LT.Profit] * 1.0000000000) / [LT.Sales])", e.toOpenFormula( n -> "[LT." + n + "]" ) );
    assertEquals( "(CASE WHEN S = 0 THEN NULL ELSE (P * 1.0000000000) / S END)", e.toSql( n -> n.substring( 0, 1 ) ) );
    assertEquals( "IIf([Measures].[Sales] = 0, NULL, [Measures].[Profit] / [Measures].[Sales])",
      e.toMdx( n -> "[Measures].[" + n + "]" ) );
  }

  @Test
  public void readsAndTranslatesACalculatedColumn() {
    Expression e = Expression.parse( "IF([Status] = 'Shipped' AND NOT [Cancelled], [Qty] * [Price], 0) + COALESCE([Fee], -1.5)" );
    assertEquals( List.of( "Status", "Cancelled", "Qty", "Price", "Fee" ), e.references() );
    assertEquals( "(CASE(AND(([STATUS] = \"Shipped\"); NOT([CANCELLED])); ([QTY] * [PRICE]); 0) + COALESCE([FEE]; (-1.5)))",
      e.toOpenFormula( n -> "[" + n.toUpperCase() + "]" ) );
    assertEquals( "((CASE WHEN ((\"T\".\"Status\" = 'Shipped') AND (NOT \"T\".\"Cancelled\")) THEN (\"T\".\"Qty\" * \"T\".\"Price\") "
      + "ELSE 0 END) + COALESCE(\"T\".\"Fee\", (-1.5)))", e.toSql( n -> "\"T\".\"" + n + "\"" ) );
  }

  @Test
  public void operatorsBindAsInArithmetic() {
    assertEquals( "([A] + ([B] * [C]))", Expression.parse( "[A] + [B] * [C]" ).toSql( n -> "[" + n + "]" ) );
    assertEquals( "(([A] - [B]) - [C])", Expression.parse( "[A] - [B] - [C]" ).toSql( n -> "[" + n + "]" ) );
    assertEquals( "(([A] = 1) OR (([B] = 2) AND ([C] = 3)))", Expression.parse( "[A] = 1 or [B] = 2 AND [C] = 3" ).toSql( n -> "[" + n + "]" ) );
    assertEquals( "'it''s'", Expression.parse( "'it''s'" ).toSql( n -> n ) );
    assertEquals( "(1 = 1)", Expression.parse( "true" ).toSql( n -> n ) );
    assertEquals( "TRUE()", Expression.parse( "TRUE" ).toOpenFormula( n -> n ) );
  }

  @Test
  public void saysWhatIsWrongAndWhere() {
    problem( "[Profit] / ", 11, "ends too soon: a value is missing" );
    problem( "[Profit] / Sales", 11, "\"Sales\" is not a value: put names in square brackets, such as [Sales]" );
    problem( "([A] + [B]", 10, "a \")\" is missing" );
    problem( "[A] != [B]", 4, "write <> for \"is not\"" );
    problem( "SUM([A])", 0, "there is no function SUM; use IF or COALESCE" );
    problem( "IF([A] > 1, 2)", 0, "IF takes 3 values (condition, then, else), not 2" );
    problem( "\"Shipped\"", 0, "put text in single quotes ('…'), and names in square brackets ([…])" );
    problem( "[A] [B]", 4, "unexpected \"[\"" );
    problem( "  ", 0, "is empty" );
    problem( "[A", 0, "a \"]\" is missing" );
  }

  @Test
  public void checksTheNamesItUses() {
    Expression e = Expression.parse( "[Profit] / [Sale]" );
    try {
      e.checkReferences( Set.of( "Profit", "Sales" )::contains, n -> "is not a measure of the model" );
      fail();
    } catch ( Expression.Problem p ) {
      assertEquals( 11, p.getPosition() );
      assertEquals( "at 12: [Sale] is not a measure of the model", p.describe() );
    }
  }

  private static void problem( String text, int position, String message ) {
    try {
      Expression.parse( text );
      fail( text );
    } catch ( Expression.Problem p ) {
      assertEquals( text, message, p.getMessage() );
      assertEquals( text, position, p.getPosition() );
    }
  }
}
