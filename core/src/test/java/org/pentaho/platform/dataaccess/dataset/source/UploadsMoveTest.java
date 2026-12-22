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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** CWBA-754: uploads move out of the plugin's folder; nothing is lost, deleted data stays deleted. */
public class UploadsMoveTest {
  private static final String A = "orders/0f8fad5b-d9cb-469f-a165-70867728950e.csv";
  private static final String B = "orders/7c9e6679-7425-40de-944b-e07fc1f90ae7.csv";
  private static final String C = "stock/16fd2706-8baf-433b-82eb-8c7fada847da.csv";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Path oldRoot;
  private Path newRoot;
  private DatasetFiles files;
  private UploadsMove move;

  @Before
  public void setUp() throws Exception {
    // as the plugin's folder holds it today
    oldRoot = folder.getRoot().toPath().resolve( "system/data-access/uploads" );
    newRoot = folder.getRoot().toPath().resolve( "system/helix-data/uploads" );
    for ( String n : new String[] { A, B, C } ) {
      Files.createDirectories( oldRoot.resolve( n ).getParent() );
      Files.writeString( oldRoot.resolve( n ), "id\n" + n + "\n" );
    }
    files = new DatasetFiles( () -> newRoot, () -> oldRoot, 1024 );
    move = new UploadsMove( () -> oldRoot, () -> newRoot );
  }

  private boolean posix() {
    return newRoot.getFileSystem().supportedFileAttributeViews().contains( "posix" );
  }

  @Test
  public void aNewServerStoresOnlyInTheNewFolder() throws Exception {
    DatasetFiles fresh = new DatasetFiles( () -> newRoot, () -> folder.getRoot().toPath().resolve( "none" ), 1024 );
    String name = fresh.store( "sales", "s.csv", new ByteArrayInputStream( "a,b\n1,2\n".getBytes( StandardCharsets.UTF_8 ) ) );
    assertTrue( Files.isRegularFile( newRoot.resolve( name ) ) );
    assertFalse( Files.exists( oldRoot.resolve( "sales" ) ) );
    if ( posix() ) {
      assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( newRoot.resolve( name ) ) ) );
      assertEquals( "rwx------", PosixFilePermissions.toString( Files.getPosixFilePermissions( newRoot.resolve( "sales" ) ) ) );
    }
  }

  @Test
  public void copiesEverythingOnceAndDeletesNothing() throws Exception {
    Files.createDirectories( newRoot.resolve( "orders" ) );
    Files.writeString( newRoot.resolve( B ), "already here" );

    UploadsMove.Result r = move.run();
    assertEquals( 2, r.getCopied() );
    assertEquals( 1, r.getKept() );
    assertEquals( 0, r.getFailed() );
    assertEquals( "id\n" + A + "\n", Files.readString( newRoot.resolve( A ) ) );
    assertEquals( "a file already there is kept", "already here", Files.readString( newRoot.resolve( B ) ) );
    for ( String n : new String[] { A, B, C } ) {
      assertTrue( "nothing is deleted from the old folder: " + n, Files.exists( oldRoot.resolve( n ) ) );
    }
    if ( posix() ) {
      assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( newRoot.resolve( A ) ) ) );
      assertEquals( "rwx------", PosixFilePermissions.toString( Files.getPosixFilePermissions( newRoot.resolve( "stock" ) ) ) );
    }
    assertTrue( Files.exists( newRoot.resolve( UploadsMove.MARKER ) ) );

    Files.writeString( oldRoot.resolve( "stock/2c1b0f3e-6d4a-4a51-9a51-2b2b2b2b2b2b.csv" ), "late" );
    assertTrue( "a second start doesn't look again", move.run().isSkipped() );
    assertFalse( Files.exists( newRoot.resolve( "stock/2c1b0f3e-6d4a-4a51-9a51-2b2b2b2b2b2b.csv" ) ) );
  }

  @Test
  public void aFileOnlyInTheOldFolderIsStillRead() throws Exception {
    assertEquals( oldRoot.resolve( A ), files.locate( A ).orElseThrow() );
    move.run();
    assertEquals( newRoot.resolve( A ), files.locate( A ).orElseThrow() );
  }

  @Test
  public void replacingThePluginFolderAfterTheCopyLosesNothing() throws Exception {
    move.run();
    // an upgrade replaces system/data-access with the new plugin's folder
    try ( java.util.stream.Stream<Path> s = Files.walk( oldRoot ) ) {
      s.sorted( java.util.Comparator.reverseOrder() ).forEach( p -> p.toFile().delete() );
    }
    for ( String n : new String[] { A, B, C } ) {
      assertTrue( n, files.locate( n ).isPresent() );
    }
  }

  @Test
  public void deletedDataStaysDeletedInBothFolders() throws Exception {
    move.run();
    files.delete( A );
    assertFalse( Files.exists( newRoot.resolve( A ) ) );
    assertFalse( "nor does it come back through the old folder", Files.exists( oldRoot.resolve( A ) ) );
    assertFalse( files.locate( A ).isPresent() );

    files.deleteAll( "stock" );
    assertFalse( Files.exists( newRoot.resolve( "stock" ) ) );
    assertFalse( Files.exists( oldRoot.resolve( "stock" ) ) );
    assertFalse( files.locate( C ).isPresent() );
  }

  @Test
  public void deletingBeforeTheCopyKeepsItFromComingBack() throws Exception {
    files.deleteAll( "stock" ); // the copy hasn't run yet
    move.run();
    assertFalse( Files.exists( newRoot.resolve( "stock" ) ) );
    assertFalse( files.locate( C ).isPresent() );
  }

  @Test
  public void copiesNothingThatLeavesTheFolderOrIsntAStoredFile() throws Exception {
    Path outside = folder.getRoot().toPath().resolve( "secret.txt" );
    Files.writeString( outside, "not an upload" );
    Files.createDirectories( oldRoot.resolve( "evil" ) );
    Files.writeString( oldRoot.resolve( "evil/notes.txt" ), "x" );
    Files.writeString( oldRoot.resolve( "loose.csv" ), "x" );
    Files.createSymbolicLink( oldRoot.resolve( "evil/9b2f2d39-2f7b-4c2c-9d55-0d7e1a3c4b5a.csv" ), outside );
    Files.createSymbolicLink( oldRoot.resolve( "linked" ), folder.getRoot().toPath() );
    Files.createDirectories( oldRoot.resolve( "Bad..Name" ) );

    UploadsMove.Result r = move.run();
    assertEquals( 3, r.getCopied() );
    assertEquals( 5, r.getRefused() );
    assertFalse( Files.exists( newRoot.resolve( "evil/9b2f2d39-2f7b-4c2c-9d55-0d7e1a3c4b5a.csv" ) ) );
    assertFalse( Files.exists( newRoot.resolve( "evil/notes.txt" ) ) );
    assertFalse( Files.exists( newRoot.resolve( "loose.csv" ) ) );
    assertFalse( Files.exists( newRoot.resolve( "linked" ) ) );
    assertFalse( "locate doesn't follow a link either", files.locate( "evil/9b2f2d39-2f7b-4c2c-9d55-0d7e1a3c4b5a.csv" ).isPresent() );
    assertFalse( files.locate( "../secret.txt" ).isPresent() );
  }

  @Test
  public void aReadOnlyOldFolderDoesntStopTheCopy() throws Exception {
    if ( !posix() ) {
      return;
    }
    Files.setPosixFilePermissions( oldRoot.resolve( "orders" ), PosixFilePermissions.fromString( "r-x------" ) );
    try {
      assertEquals( 3, move.run().getCopied() );
    } finally {
      Files.setPosixFilePermissions( oldRoot.resolve( "orders" ), PosixFilePermissions.fromString( "rwx------" ) );
    }
  }

  @Test
  public void nothingToCopyFromIsFine() {
    UploadsMove none = new UploadsMove( () -> folder.getRoot().toPath().resolve( "absent" ), () -> newRoot );
    assertTrue( none.run().isSkipped() );
  }
}
