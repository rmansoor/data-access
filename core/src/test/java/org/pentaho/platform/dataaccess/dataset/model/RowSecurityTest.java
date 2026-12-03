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

package org.pentaho.platform.dataaccess.dataset.model;

import org.junit.Test;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.concept.security.RowLevelSecurity;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RowRule;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.DatasetValidator;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-75: row rules as one metadata constraint on the reporting model; Analyzer not offered. */
public class RowSecurityTest {

  private static RowRule rule( String role, String user, String column, List<String> values, String attribute, boolean all ) {
    RowRule r = new RowRule();
    r.setRole( role );
    r.setUser( user );
    r.setColumn( column );
    if ( values != null ) {
      r.setValues( new ArrayList<>( values ) );
    }
    r.setAttribute( attribute );
    r.setAllRows( all );
    return r;
  }

  private static DatasetDefinition secured( RowRule... rules ) {
    DatasetDefinition d = DatasetModelGeneratorTest.star();
    DatasetDefinition.Security s = new DatasetDefinition.Security();
    s.setRules( new ArrayList<>( List.of( rules ) ) );
    d.setSecurity( s );
    return d;
  }

  @Test
  public void rulesBecomeOneFormulaInTheMetadataIdiom() {
    DatasetDefinition d = secured(
      rule( "Sales \"EU\"", null, "country", List.of( "France", "Spain" ), null, false ),
      rule( null, "suzy", "quantity", List.of( "50" ), null, false ),
      rule( "Admin", null, null, null, null, true ),
      rule( null, null, "country", null, "region", false ) );
    assertEquals( "OR(AND(IN(\"Sales \"\"EU\"\"\";ROLES());IN([country];\"France\";\"Spain\"));AND(IN(\"suzy\";USER());[quantity] = 50);"
      + "AND(IN(\"Admin\";ROLES());TRUE());[country] = \"SESSION(\"region\")\")", RowSecurity.formula( d, n -> "[" + n + "]" ) );
    assertNull( RowSecurity.formula( DatasetModelGeneratorTest.star(), n -> n ) );
  }

  @Test
  public void reportsGetTheRulesAndAnalyzerIsNotOffered() {
    DatasetDefinition d = secured( rule( "France team", null, "country", List.of( "France" ), null, false ) );
    DatasetModelGenerator.Generated g = new DatasetModelGenerator().generate( d,
      PhysicalSource.of( d, "SampleData", DatasetModelGeneratorTest.dataSource( "SampleData" ) ), PublishedIds.of( d ) );
    // An Analyzer cube would show every row to everyone: none is published, and publishing says why.
    assertNull( g.getMondrianSchema() );
    assertTrue( g.getWarnings().toString(), g.getWarnings().stream().anyMatch( w -> w.startsWith( "Not offered to Analyzer" ) ) );
    assertEquals( 1, g.getDomain().getLogicalModels().size() );
    LogicalModel reporting = g.getDomain().getLogicalModels().get( 0 );
    RowLevelSecurity rls = reporting.getRowLevelSecurity();
    assertEquals( RowLevelSecurity.Type.GLOBAL, rls.getType() );
    assertTrue( rls.getGlobalConstraint(), rls.getGlobalConstraint()
      .matches( "AND\\(IN\\(\"France team\";ROLES\\(\\)\\);\\[BT_CUSTOMER_W_TER_CUSTOMER_W_TER\\.[A-Z_]+COUNTRY\\] = \"France\"\\)" ) );
    // As the platform works it out for a session: ROLES() becomes the session's roles.
    assertTrue( RowSecurity.constraint( reporting, "joe", List.of( "Authenticated" ), a -> null )
      .startsWith( "AND(IN(\"France team\";\"Authenticated\");" ) );
    assertTrue( g.getXmi().contains( "France team" ) );
  }

  @Test
  public void aRuleMayReadAHiddenColumn() {
    DatasetDefinition d = secured( rule( "East", null, "status", List.of( "Shipped" ), null, false ) );
    d.getColumns().stream().filter( c -> "status".equals( c.getName() ) ).forEach( c -> c.setHidden( true ) );
    d.getModel().getDimensions().removeIf( dim -> dim.getLevels().contains( "status" ) );
    DatasetModelGenerator.Generated g = new DatasetModelGenerator().generate( d,
      PhysicalSource.of( d, "SampleData", DatasetModelGeneratorTest.dataSource( "SampleData" ) ), PublishedIds.of( d ) );
    LogicalModel reporting = g.getDomain().getLogicalModels().get( 0 );
    assertTrue( reporting.getRowLevelSecurity().getGlobalConstraint(), reporting.getRowLevelSecurity().getGlobalConstraint().contains( "STATUS] = \"Shipped\"" ) );
    // Not offered to report authors.
    assertTrue( reporting.getCategories().stream().flatMap( c -> c.getLogicalColumns().stream() )
      .noneMatch( lc -> lc.getId().endsWith( "STATUS" ) ) );
  }

  @Test
  public void theValidatorSaysWhatARuleNeeds() {
    DatasetDefinition d = secured(
      rule( "A", "suzy", "country", List.of( "France" ), null, false ),
      rule( null, null, "country", List.of( "France" ), null, false ),
      rule( "B", null, "quantity", List.of( "many" ), null, false ),
      rule( "C", null, "country", List.of( "France" ), "region", false ),
      rule( null, null, null, null, null, true ),
      rule( "D", null, "country", null, null, true ) );
    Map<String, String> problems = new DatasetValidator().validate( d ).stream()
      .collect( Collectors.toMap( DatasetProblem::getPath, DatasetProblem::getMessage, ( a, b ) -> a + " | " + b ) );
    assertEquals( "needs either a role or a user, not both", problems.get( "security.rules[0]" ) );
    assertEquals( "needs a role or a user (a rule by user attribute may apply to everyone)", problems.get( "security.rules[1]" ) );
    assertEquals( "\"many\" is not a whole number", problems.get( "security.rules[2].values[0]" ) );
    assertEquals( "matches either values or a user attribute, not both", problems.get( "security.rules[3]" ) );
    assertEquals( "needs a role or a user (a rule by user attribute may apply to everyone) | needs a role or a user: all rows for "
      + "everyone is no security", problems.get( "security.rules[4]" ) );
    assertEquals( "grants all rows, so it takes no column, values or attribute", problems.get( "security.rules[5]" ) );
    assertEquals( "a rule can't match a date and time; use a date or text column", RowSecurity.valueProblem( "x", ColumnType.TIMESTAMP ) );
  }

  /** Review of #24: an attribute rule on a number column with a value that isn't a number grants no rows. */
  @Test
  public void aNumberColumnsAttributeMustBeANumber() {
    DatasetDefinition d = secured( rule( null, null, "quantity", null, "max_quantity", false ) );
    LogicalModel model = new LogicalModel();
    model.setRowLevelSecurity( new RowLevelSecurity( RowSecurity.formula( d, n -> "[" + n + "]" ) ) );
    assertEquals( "[quantity] = 40", RowSecurity.constraint( model, "sam", List.of( "Authenticated" ), a -> "40" ) );
    assertEquals( "FALSE()", RowSecurity.constraint( model, "sam", List.of( "Authenticated" ), a -> "forty" ) );
    // On a text column the value is quoted: any text will do.
    DatasetDefinition text = secured( rule( null, null, "country", null, "region", false ) );
    model.setRowLevelSecurity( new RowLevelSecurity( RowSecurity.formula( text, n -> "[" + n + "]" ) ) );
    assertEquals( "[country] = \"forty\"", RowSecurity.constraint( model, "sam", List.of( "Authenticated" ), a -> "forty" ) );
  }
}
