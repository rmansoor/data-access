/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** CWDI-473: DuckDB's native library loads once per JVM, so the server warns when its plugins bring two versions. */
public class DuckDbVersionsTest {

  @Rule
  public TemporaryFolder tmp = new TemporaryFolder();

  private Path jar( String relative ) throws Exception {
    Path p = tmp.getRoot().toPath().resolve( relative );
    Files.createDirectories( p.getParent() );
    Files.write( p, new byte[] { 1 } );
    return p;
  }

  @Test
  public void twoVersionsAreNamedWithWhereTheyAre() throws Exception {
    jar( "data-access/lib/duckdb_jdbc-2.0.0.1.jar" );
    jar( "kettle/plugins/parquet-plugin/lib/duckdb_jdbc-2.0.1.0.jar" );
    jar( "connector-duckdb/connectors/duckdb/lib/duckdb_jdbc-2.0.1.0.jar" );
    String problem = DuckDbVersions.problem( tmp.getRoot().toPath() );
    assertTrue( problem, problem.contains( "2.0.0.1 (data-access/lib)" ) );
    assertTrue( problem, problem.contains( "2.0.1.0 (" ) );
    assertTrue( problem, problem.contains( "kettle/plugins/parquet-plugin/lib" ) );
    assertTrue( problem, problem.contains( "connector-duckdb/connectors/duckdb/lib" ) );
  }

  @Test
  public void oneVersionInManyPlacesIsFine() throws Exception {
    jar( "data-access/lib/duckdb_jdbc-2.0.1.0.jar" );
    jar( "kettle/plugins/parquet-plugin/lib/duckdb_jdbc-2.0.1.0.jar" );
    assertNull( DuckDbVersions.problem( tmp.getRoot().toPath() ) );
    assertEquals( 1, DuckDbVersions.find( tmp.getRoot().toPath() ).size() );
  }

  @Test
  public void packageCachesAndOtherJarsDoNotCount() throws Exception {
    jar( "data-access/lib/duckdb_jdbc-2.0.1.0.jar" );
    jar( ".plugin-manager/cache/parquet/lib/duckdb_jdbc-1.9.0.jar" );
    jar( "other/lib/duckdb_jdbc_extra-3.0.jar" );
    jar( "other/lib/notduckdb_jdbc-3.0.jar" );
    assertNull( DuckDbVersions.problem( tmp.getRoot().toPath() ) );
    assertNull( DuckDbVersions.problem( tmp.getRoot().toPath().resolve( "missing" ) ) );
  }
}
