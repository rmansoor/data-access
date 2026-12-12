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
package org.pentaho.platform.dataaccess.dataset.source.cloud;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** CWBA-367: secrets encrypted under a key outside the repository; paths that can't leave a connection's root. */
public class CloudSecretsAndPathsTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  @Test
  public void secretsRoundTripUnderAKeyFileOnlyTheServerReads() throws Exception {
    Path key = folder.getRoot().toPath().resolve( "keys/secrets.key" );
    CloudSecrets s = new CloudSecrets( () -> key );
    String a = s.seal( "wJalrXUtnFEMI/K7MDENG", "cloud-connection/1/secretKey" );
    String b = s.seal( "wJalrXUtnFEMI/K7MDENG", "cloud-connection/1/secretKey" );
    assertTrue( a.startsWith( CloudSecrets.PREFIX ) );
    assertFalse( a.contains( "wJalr" ) );
    assertNotEquals( "a fresh IV each time", a, b );
    assertEquals( "wJalrXUtnFEMI/K7MDENG", s.unseal( a, "cloud-connection/1/secretKey" ) );
    assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( key ) ) );

    // Bound to its connection and field: moved elsewhere, it doesn't decrypt.
    assertThrows( CloudSecrets.Unreadable.class, () -> s.unseal( a, "cloud-connection/2/secretKey" ) );
    assertThrows( CloudSecrets.Unreadable.class, () -> s.unseal( a, "cloud-connection/1/sessionToken" ) );
    // Changed, or never encrypted (edited into the file by hand): refused.
    String tampered = a.substring( 0, a.length() - 4 ) + ( a.endsWith( "AAAA" ) ? "BBBB" : "AAAA" );
    assertThrows( CloudSecrets.Unreadable.class, () -> s.unseal( tampered, "cloud-connection/1/secretKey" ) );
    assertThrows( CloudSecrets.Unreadable.class, () -> s.unseal( "plain", "cloud-connection/1/secretKey" ) );

    // Another server's key (or none) can't read it.
    CloudSecrets other = new CloudSecrets( () -> folder.getRoot().toPath().resolve( "other.key" ) );
    assertThrows( CloudSecrets.Unreadable.class, () -> other.unseal( a, "cloud-connection/1/secretKey" ) );
    other.seal( "x", "c" );
    assertThrows( CloudSecrets.Unreadable.class, () -> other.unseal( a, "cloud-connection/1/secretKey" ) );

    // A second instance on the same key file reads what the first wrote.
    assertEquals( "wJalrXUtnFEMI/K7MDENG", new CloudSecrets( () -> key ).unseal( a, "cloud-connection/1/secretKey" ) );
    assertNull( s.seal( null, "c" ) );
    assertEquals( "", s.seal( "", "c" ) );
  }

  @Test
  public void pathsStayUnderTheRoot() {
    for ( String ok : List.of( "", "exports", "exports/sales", "exports/sales/", "2026 Q4/files-v1.2_final" ) ) {
      assertNull( ok, CloudPaths.problem( ok ) );
    }
    for ( String bad : List.of( "..", "../other-bucket", "exports/../../x", "./exports", "/etc", "//x", "a//b",
      "%2e%2e/x", "%2E%2E%2Fx", "a\\..\\b", "${user.home}", "s3://other/x", "user:pass@host", "a?b", "a#b", "a\u0000b",
      "a\nb", " a", "a /b" ) ) {
      assertNotNull( bad, CloudPaths.problem( bad ) );
    }
    assertNotNull( CloudPaths.nameProblem( "a/b.csv" ) );
    assertNotNull( CloudPaths.nameProblem( "" ) );
    assertNull( CloudPaths.nameProblem( "sales-2026-12-01.csv" ) );

    CloudConnection c = new CloudConnection();
    c.setBucket( "data" );
    c.setPrefix( "exports/" );
    assertEquals( "exports", CloudPaths.underRoot( c, "" ) );
    assertEquals( "exports/sales", CloudPaths.underRoot( c, "sales/" ) );
    assertThrows( IllegalArgumentException.class, () -> CloudPaths.underRoot( c, "../private" ) );
    c.setPrefix( null );
    assertEquals( "sales", CloudPaths.underRoot( c, "sales" ) );
  }

  @Test
  public void onlyTheChosenAuthenticationMethodsSettingsReachPdi() {
    CloudConnection c = new CloudConnection();
    c.setType( "s3" );
    c.getSettings().put( "auth", "iam" );
    c.getSettings().put( "region", "us-east-2" );
    java.util.Map<String, Object> p = CloudTypes.pdiSettings( CloudTypes.S3, c, java.util.Map.of( "secretKey", "unused" ) );
    assertFalse( p.containsKey( "secretKey" ) );
    assertEquals( "us-east-2", p.get( "region" ) );
    assertEquals( "0", p.get( "connectionType" ) );

    c.getSettings().put( "auth", "keys" );
    c.getSettings().put( "accessKey", "AKIA1" );
    c.getSettings().put( "endpoint", "http://127.0.0.1:9000" );
    p = CloudTypes.pdiSettings( CloudTypes.S3, c, java.util.Map.of( "secretKey", "s3cr3t" ) );
    assertEquals( "s3cr3t", p.get( "secretKey" ) );
    assertEquals( "1", p.get( "connectionType" ) );
    assertEquals( "true", p.get( "pathStyleAccess" ) );

    assertEquals( List.of( CloudTypes.S3 ), CloudTypes.available( List.of( "s3", "hdfs" ) ) );
    assertEquals( 3, CloudTypes.available( List.of( "gs", "abfss", "s3" ) ).size() );
  }
}
