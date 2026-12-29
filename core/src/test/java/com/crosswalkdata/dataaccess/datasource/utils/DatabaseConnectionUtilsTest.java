/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.datasource.utils;

import org.junit.Before;
import org.junit.Test;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.di.core.variables.VariableSpace;
import org.pentaho.di.core.variables.Variables;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class DatabaseConnectionUtilsTest {

  private VariableSpace variables;

  @Before
  public void setUp() {
    variables = new Variables();
    variables.setVariable( "DB_HOST", "db.example.com" );
    variables.setVariable( "DB_PORT", "5433" );
    variables.setVariable( "DB_NAME", "sales" );
    variables.setVariable( "DB_USER", "reporter" );
    variables.setVariable( "DB_PASSWORD", "s3cret" );
    variables.setVariable( "INSTANCE", "SQLEXPRESS" );
    variables.setVariable( "IFX", "ol_server" );
    variables.setVariable( "CERT", "/etc/certs/db.pem" );
  }

  private static DatabaseConnection connection() {
    DatabaseConnection c = new DatabaseConnection();
    c.setId( "id-${DB_NAME}" );
    c.setName( "Sales ${DB_NAME}" );
    c.setHostname( "${DB_HOST}" );
    c.setDatabasePort( "%%DB_PORT%%" );
    c.setDatabaseName( "prefix_${DB_NAME}" );
    c.setUsername( "${DB_USER}" );
    c.setPassword( "${DB_PASSWORD}" );
    c.setSQLServerInstance( "${INSTANCE}" );
    c.setInformixServername( "${IFX}" );
    c.setConnectSql( "set search_path=${DB_NAME}" );
    return c;
  }

  @Test
  public void fieldsAreSubstituted() {
    DatabaseConnection c = connection();
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );
    assertEquals( "db.example.com", c.getHostname() );
    assertEquals( "5433", c.getDatabasePort() );
    assertEquals( "prefix_sales", c.getDatabaseName() );
    assertEquals( "reporter", c.getUsername() );
    assertEquals( "s3cret", c.getPassword() );
    assertEquals( "SQLEXPRESS", c.getSQLServerInstance() );
    assertEquals( "ol_server", c.getInformixServername() );
  }

  @Test
  public void identityAndOtherSettingsStayAsWritten() {
    DatabaseConnection c = connection();
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );
    assertEquals( "Sales ${DB_NAME}", c.getName() );
    assertEquals( "id-${DB_NAME}", c.getId() );
    assertEquals( "set search_path=${DB_NAME}", c.getConnectSql() );
  }

  @Test
  public void mapValuesChangeKeysAndOrderDoNot() {
    DatabaseConnection c = connection();
    Map<String, String> options = new LinkedHashMap<>();
    options.put( "POSTGRESQL.sslcert", "${CERT}" );
    options.put( "POSTGRESQL.${DB_NAME}", "plain" );
    options.put( "POSTGRESQL.empty", null );
    c.setExtraOptions( options );
    Map<String, String> attributes = new LinkedHashMap<>();
    attributes.put( "CUSTOM_URL", "jdbc:x://${DB_HOST}:${DB_PORT}/${DB_NAME}" );
    attributes.put( "unset", "${NOT_SET_ANYWHERE}" );
    attributes.put( "nothing", null );
    c.setAttributes( attributes );

    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );

    assertArrayEquals( new String[] { "POSTGRESQL.sslcert", "POSTGRESQL.${DB_NAME}", "POSTGRESQL.empty" },
      c.getExtraOptions().keySet().toArray() );
    assertEquals( "/etc/certs/db.pem", c.getExtraOptions().get( "POSTGRESQL.sslcert" ) );
    assertEquals( "plain", c.getExtraOptions().get( "POSTGRESQL.${DB_NAME}" ) );
    assertNull( c.getExtraOptions().get( "POSTGRESQL.empty" ) );
    assertEquals( Arrays.asList( "CUSTOM_URL", "unset", "nothing" ), new ArrayList<>( c.getAttributes().keySet() ) );
    assertEquals( "jdbc:x://db.example.com:5433/sales", c.getAttributes().get( "CUSTOM_URL" ) );
    assertEquals( "${NOT_SET_ANYWHERE}", c.getAttributes().get( "unset" ) );
    assertNull( c.getAttributes().get( "nothing" ) );
    // the caller's maps are left alone
    assertEquals( "${CERT}", options.get( "POSTGRESQL.sslcert" ) );
  }

  @Test
  public void unmodifiableMapsWork() {
    DatabaseConnection c = connection();
    c.setExtraOptions( Collections.unmodifiableMap( Collections.singletonMap( "a", "${DB_USER}" ) ) );
    c.setAttributes( Collections.unmodifiableMap( Collections.singletonMap( "b", "${DB_HOST}" ) ) );
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );
    assertEquals( "reporter", c.getExtraOptions().get( "a" ) );
    assertEquals( "db.example.com", c.getAttributes().get( "b" ) );
  }

  @Test
  public void nullMapsStayNull() {
    DatabaseConnection c = connection();
    c.setExtraOptions( null );
    c.setAttributes( null );
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );
    assertNull( c.getExtraOptions() );
    assertNull( c.getAttributes() );
    assertEquals( "db.example.com", c.getHostname() );
  }

  @Test
  public void sqlServerInstanceKeptInTheExtraOptionsIsSubstitutedOnce() {
    DatabaseConnection c = connection();
    // $[24] is "$": one pass gives the text "${INSTANCE}", a second pass would give "SQLEXPRESS"
    String original = "$[24]{INSTANCE}";
    c.setSQLServerInstance( original );
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );
    assertEquals( variables.environmentSubstitute( original ), c.getSQLServerInstance() );
    assertEquals( "${INSTANCE}", c.getSQLServerInstance() );
  }

  @Test
  public void unsetVariableStaysAsWritten() {
    DatabaseConnection c = connection();
    c.setHostname( "${NOT_SET_ANYWHERE}" );
    c.setExtraOptions( new LinkedHashMap<>( Collections.singletonMap( "k", "%%NOT_SET_ANYWHERE%%" ) ) );
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );
    assertEquals( "${NOT_SET_ANYWHERE}", c.getHostname() );
    assertEquals( "%%NOT_SET_ANYWHERE%%", c.getExtraOptions().get( "k" ) );
  }

  @Test
  public void nullAndEmptyTextsStayNullAndEmpty() {
    DatabaseConnection c = new DatabaseConnection();
    c.setHostname( null );
    c.setDatabasePort( "" );
    c.setUsername( null );
    c.setPassword( "" );
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );
    assertNull( c.getHostname() );
    assertEquals( "", c.getDatabasePort() );
    assertNull( c.getUsername() );
    assertEquals( "", c.getPassword() );
  }

  @Test
  public void nullConnectionOrVariablesDoNothing() {
    DatabaseConnectionUtils.applyEnvironmentSubstitution( null, variables );
    DatabaseConnection c = connection();
    Map<String, String> attributes = new LinkedHashMap<>( Collections.singletonMap( "a", "${DB_HOST}" ) );
    c.setAttributes( attributes );
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, null );
    assertEquals( "${DB_HOST}", c.getHostname() );
    assertSame( attributes, c.getAttributes() );
  }

  @Test
  public void variableSpaceIsNotChanged() {
    String[] before = variables.listVariables();
    Arrays.sort( before );
    DatabaseConnectionUtils.applyEnvironmentSubstitution( connection(), variables );
    String[] after = variables.listVariables();
    Arrays.sort( after );
    assertArrayEquals( before, after );
    assertEquals( "db.example.com", variables.getVariable( "DB_HOST" ) );
  }

  @Test
  public void savedPasswordThatIsAVariableIsResolvedAfterItIsFilledIn() {
    DatabaseConnection c = connection();
    c.setPassword( null );
    // the caller fills in the saved password first, then substitutes
    c.setPassword( "%%DB_PASSWORD%%" );
    DatabaseConnectionUtils.applyEnvironmentSubstitution( c, variables );
    assertEquals( "s3cret", c.getPassword() );
  }
}
