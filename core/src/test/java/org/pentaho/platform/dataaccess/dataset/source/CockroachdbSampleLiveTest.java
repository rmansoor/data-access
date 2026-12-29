/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Source;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.SourceType;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * CWBA-1256 against a real CockroachDB 26.2, when one is given; skipped otherwise (the build has no such database).
 * <p>
 * By hand: start {@code cockroachdb/cockroach:v26.2.12 start-single-node --insecure}, then run this class with
 * {@code -Dcrdb.url=jdbc:postgresql://127.0.0.1:<port>/<database>?sslmode=disable} (user {@code root}, no password;
 * override with {@code -Dcrdb.user}) and the PostgreSQL driver on the test class path
 * ({@code -Dmaven.test.additionalClasspath=<postgresql.jar>}). The connection is made with no driver option, so the
 * sample must not depend on {@code multiple_active_portals_enabled}.
 * <p>
 * CockroachDB 26.2.10 to 26.2.12 can't parse the table lookup of plain pgjdbc 42.7.15 (CWBA-1244); Helix connects through
 * the connector's {@code HelixPostgresDriver}, which works around that. Pass it, from a build without the portals setting,
 * as {@code -Dcrdb.driver=com.crosswalkdata.helix.connectors.postgresql.HelixPostgresDriver} (its classes on the test
 * class path too), to test the table sample on such a release.
 */
public class CockroachdbSampleLiveTest {

  private ConnectionProvider connections;

  @Before
  public void setUp() throws Exception {
    String url = System.getProperty( "crdb.url" );
    Assume.assumeNotNull( url );
    String user = System.getProperty( "crdb.user", "root" );
    try ( Connection c = open( url, user );
          Statement st = c.createStatement() ) {
      st.execute( "DROP TABLE IF EXISTS cwba1256" );
      st.execute( "CREATE TABLE cwba1256 (id BIGINT PRIMARY KEY, name VARCHAR(40) NOT NULL, amount NUMERIC(10,2))" );
      st.execute( "INSERT INTO cwba1256 SELECT g, 'n' || g::STRING, g * 1.5 FROM generate_series(1, 200) g" );
    }
    connections = name -> open( url, user );
  }

  private static Connection open( String url, String user ) throws java.sql.SQLException {
    java.util.Properties p = new java.util.Properties();
    p.setProperty( "user", user );
    p.setProperty( "password", System.getProperty( "crdb.password", "" ) );
    String driver = System.getProperty( "crdb.driver" );
    if ( driver == null ) {
      return DriverManager.getConnection( url, p );
    }
    try {
      return ( (java.sql.Driver) Class.forName( driver ).getDeclaredConstructor().newInstance() ).connect( url, p );
    } catch ( ReflectiveOperationException e ) {
      throw new java.sql.SQLException( "No driver " + driver, e );
    }
  }

  private static Source tables() {
    Source s = new Source();
    s.setType( SourceType.TABLES );
    s.setConnection( "Cockroach" );
    s.setTables( new ArrayList<>( List.of( "cwba1256" ) ) );
    return s;
  }

  private static Source sql() {
    Source s = new Source();
    s.setType( SourceType.SQL );
    s.setConnection( "Cockroach" );
    s.setSql( "SELECT id, name, amount FROM cwba1256" );
    return s;
  }

  @Test
  public void aTableSampleWorks() {
    Sample s = new TablesSourceAdapter( connections, SourceLimits.standard() ).sample( tables(), 11, null );
    assertEquals( "[id:INTEGER, name:STRING, amount:DECIMAL]", s.getColumns().toString() );
    assertEquals( 11, s.getRows().size() );
    assertTrue( s.isTruncated() );
    assertEquals( Boolean.FALSE, s.getColumns().get( 1 ).getNullable() );
    assertEquals( Boolean.TRUE, s.getColumns().get( 2 ).getNullable() );
  }

  @Test
  public void aSqlSampleWorks() {
    Sample s = new SqlSourceAdapter( connections, SourceLimits.standard() ).sample( sql(), 11, null );
    assertEquals( "[id:INTEGER, name:STRING, amount:DECIMAL]", s.getColumns().toString() );
    assertEquals( 11, s.getRows().size() );
  }
}
