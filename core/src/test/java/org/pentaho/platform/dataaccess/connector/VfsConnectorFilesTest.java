/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.connector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorException.Reason;
import org.pentaho.helix.connector.spi.ConnectorFiles;
import org.pentaho.platform.api.vfs.IVfsConnectionService;
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsConnectionException.Kind;
import org.pentaho.platform.api.vfs.VfsConnectionSummary;
import org.pentaho.platform.api.vfs.VfsEntryInfo;
import org.pentaho.platform.api.vfs.VfsListing;

/** CWBA-652: a connector's files are one VFS connection, as one user, with the hosts' path rules. */
public class VfsConnectorFilesTest {

  private final IVfsConnectionService vfs = mock( IVfsConnectionService.class );
  private final VfsConnectorFiles files = new VfsConnectorFiles( vfs, "suzy", "vfs-1", "Sales bucket" );

  private static Reason reason( Runnable r ) {
    try {
      r.run();
      fail( "expected a ConnectorException" );
      return null;
    } catch ( ConnectorException e ) {
      assertFalse( e.getMessage(), e.getMessage().contains( "s3://" ) || e.getMessage().contains( "AKIA" ) );
      return e.reason();
    }
  }

  @Test
  public void everyCallIsTheBoundConnectionAndUser() throws Exception {
    VfsEntryInfo f = new VfsEntryInfo( "t/a.csv", "a.csv", false, 3, Instant.EPOCH );
    when( vfs.list( "suzy", "vfs-1", "t", "*.csv", 10, null ) ).thenReturn( new VfsListing( List.of( f ), "p2" ) );
    when( vfs.stat( "suzy", "vfs-1", "t/a.csv" ) ).thenReturn( f );
    when( vfs.read( "suzy", "vfs-1", "t/a.csv" ) ).thenReturn( new ByteArrayInputStream( new byte[] { 1 } ) );
    when( vfs.write( eq( "suzy" ), eq( "vfs-1" ), eq( "t/b.csv" ), any(), eq( 1L ), anyString(), eq( false ) ) ).thenReturn(
      new VfsEntryInfo( "t/b.csv", "b.csv", false, 1, Instant.EPOCH ) );

    ConnectorFiles.Listing l = files.list( "t/", "*.csv", 10, null );
    assertEquals( "t/a.csv", l.entries().get( 0 ).path() );
    assertEquals( "p2", l.nextPage() );
    assertEquals( 3, files.stat( "t/a.csv" ).orElseThrow().size() );
    assertEquals( 1, files.read( "t/a.csv" ).read() );
    assertEquals( "t/b.csv", files.write( "t/b.csv", new ByteArrayInputStream( new byte[] { 2 } ), 1, false ).path() );
    files.delete( "t/a.csv" );
    verify( vfs ).delete( "suzy", "vfs-1", "t/a.csv" );
    assertEquals( List.of( "suzy", "vfs-1" ), files.boundTo() );
    assertEquals( "the VFS connection \"Sales bucket\"", files.describe() );
  }

  @Test
  public void badPathsNeverReachTheService() {
    for ( String bad : List.of( "../x", "/etc/passwd", "a/../b", "a\\b", "a//b", "a\u202e" ) ) {
      assertEquals( bad, Reason.CONFIG, reason( () -> files.read( bad ) ) );
      assertEquals( bad, Reason.CONFIG, reason( () -> files.delete( bad ) ) );
      assertEquals( bad, Reason.CONFIG, reason( () -> files.write( bad, new ByteArrayInputStream( new byte[ 0 ] ), 0, true ) ) );
      assertEquals( bad, Reason.CONFIG, reason( () -> files.list( bad, null, 10, null ) ) );
    }
    assertEquals( Reason.CONFIG, reason( () -> files.list( "", "a/*", 10, null ) ) );
    assertEquals( Reason.CONFIG, reason( () -> files.list( "", null, 0, null ) ) );
    assertEquals( Reason.CONFIG, reason( () -> files.read( "" ) ) );
    verifyNoInteractions( vfs );
  }

  @Test
  public void theServicesRefusalsBecomeReasonsWithoutItsMessage() throws Exception {
    String leak = "s3://AKIAEXAMPLE@bucket/x";
    Object[][] cases = { { Kind.NOT_FOUND, Reason.NOT_FOUND }, { Kind.FORBIDDEN, Reason.AUTH },
      { Kind.STORAGE_DENIED, Reason.AUTH }, { Kind.ALREADY_EXISTS, Reason.CONFIG }, { Kind.INVALID_PATH, Reason.CONFIG },
      { Kind.UNAVAILABLE, Reason.UNREACHABLE }, { Kind.UNSUPPORTED, Reason.UNSUPPORTED },
      { Kind.SECRETS_UNREADABLE, Reason.CONFIG } };
    for ( Object[] c : cases ) {
      org.mockito.Mockito.doThrow( new VfsConnectionException( (Kind) c[ 0 ], leak ) ).when( vfs ).read( anyString(), anyString(),
        anyString() );
      assertEquals( c[ 0 ].toString(), c[ 1 ], reason( () -> files.read( "x.csv" ) ) );
    }
    org.mockito.Mockito.doThrow( new VfsConnectionException( Kind.NOT_FOUND, leak ) ).when( vfs ).stat( anyString(), anyString(),
      anyString() );
    assertTrue( files.stat( "x.csv" ).isEmpty() );
  }

  @Test
  public void aFolderIsNeverDeleted() throws Exception {
    when( vfs.stat( "suzy", "vfs-1", "t" ) ).thenReturn( new VfsEntryInfo( "t", "t", true, -1, null ) );
    assertEquals( Reason.CONFIG, reason( () -> files.delete( "t" ) ) );
    verify( vfs, never() ).delete( anyString(), anyString(), anyString() );
  }

  /** The connection's id and the user are fixed when the session opens: nothing a connector passes changes them. */
  @Test
  public void theBindingCantBeChanged() throws Exception {
    when( vfs.list( anyString(), anyString(), anyString(), any(), anyInt(), any() ) ).thenReturn( new VfsListing( List.of(), null ) );
    files.list( "", null, 5, null );
    verify( vfs ).list( "suzy", "vfs-1", "", null, 5, null );
    verify( vfs, never() ).write( anyString(), eq( "vfs-2" ), anyString(), any(), anyLong(), anyString(), anyBoolean() );
    when( vfs.usable( "suzy", null ) ).thenReturn( List.of( new VfsConnectionSummary( "vfs-1", "Sales bucket", "s3",
      Set.of( VfsAccess.READ ) ) ) );
  }
}
