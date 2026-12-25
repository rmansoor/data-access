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

package org.pentaho.platform.dataaccess.vfs;

import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-542: the former cloud connections file, one test per rule. */
public class FormerCloudConnectionsTest {

  /** The two files, as the rules see them; records whether the former one was deleted. */
  static class Fake implements FormerCloudConnections.Files {
    Long changed = 1_798_000_000_000L;
    List<CloudConnection> former = new ArrayList<>();
    RuntimeException formerFails;
    List<VfsConnectionRecord> current = new ArrayList<>();
    boolean currentMissing;
    RuntimeException currentFails;
    int versions = 2;
    boolean deleted;

    @Override public Optional<Long> formerChanged() {
      return Optional.ofNullable( deleted ? null : changed );
    }

    @Override public List<CloudConnection> former() {
      if ( formerFails != null ) {
        throw formerFails;
      }
      return former;
    }

    @Override public int formerVersions() {
      return versions;
    }

    @Override public Optional<List<VfsConnectionRecord>> current() {
      if ( currentFails != null ) {
        throw currentFails;
      }
      return currentMissing ? Optional.empty() : Optional.of( current );
    }

    @Override public void deleteFormer() {
      deleted = true;
    }
  }

  private Fake files;

  private static CloudConnection cloud( String id, String name, String type ) {
    CloudConnection c = new CloudConnection();
    c.setId( id );
    c.setName( name );
    c.setType( type );
    return c;
  }

  private static VfsConnectionRecord vfs( String id ) {
    VfsConnectionRecord r = new VfsConnectionRecord();
    r.setId( id );
    return r;
  }

  @Before
  public void setUp() {
    files = new Fake();
    // two former connections; the upgrade copied both, and one was deleted as a VFS connection since
    files.former.add( cloud( "c1", "Sales Bucket", "s3" ) );
    files.former.add( cloud( "c2", "Old Archive", "gcs" ) );
    files.current.add( vfs( "c1" ) );
    files.current.add( vfs( "v9" ) );
  }

  private FormerCloudConnections.Status status() {
    return new FormerCloudConnections( files ).status();
  }

  @Test
  public void noFormerFile_nothingToShow() {
    files.changed = null;
    FormerCloudConnections.Status s = status();
    assertFalse( s.present() );
    assertFalse( s.removable() );
    assertTrue( s.connections().isEmpty() );
  }

  @Test
  public void listsWhatItHolds_withoutSecrets_andWhetherEachIsStillAVfsConnection() {
    FormerCloudConnections.Status s = status();
    assertTrue( s.present() );
    assertEquals( Long.valueOf( 1_798_000_000_000L ), s.changed() );
    assertEquals( List.of( new FormerCloudConnections.Entry( "Sales Bucket", "s3", true ),
      new FormerCloudConnections.Entry( "Old Archive", "gcs", false ) ), s.connections() );
    assertEquals( 2, s.versions() );
    assertTrue( s.removable() );
    assertNull( s.refusal() );
  }

  @Test
  public void refusedWhileTheConnectionsHaventBeenCopied() {
    files.currentMissing = true;
    FormerCloudConnections.Status s = status();
    assertFalse( s.removable() );
    assertEquals( FormerCloudConnections.NOT_COPIED, s.refusal() );
    assertRefused( FormerCloudConnections.NOT_COPIED );
  }

  @Test
  public void refusedWhenTheNewFileCantBeRead() {
    files.currentFails = new IllegalStateException( "it isn't administrator-only any more" );
    FormerCloudConnections.Status s = status();
    assertFalse( s.removable() );
    assertTrue( s.refusal(), s.refusal().startsWith( FormerCloudConnections.UNREADABLE ) );
    assertEquals( "the list still shows what the former file holds", 2, s.connections().size() );
    assertRefused( s.refusal() );
  }

  @Test
  public void refusedWhenTheFormerFileItselfCantBeRead() {
    files.formerFails = new IllegalStateException( "untrusted" );
    FormerCloudConnections.Status s = status();
    assertTrue( s.present() );
    assertFalse( s.removable() );
    assertTrue( s.refusal().startsWith( FormerCloudConnections.FORMER_UNREADABLE ) );
    assertRefused( s.refusal() );
  }

  @Test
  public void removeDeletesIt_andAnswersWhatItHeld() {
    FormerCloudConnections.Status removed = new FormerCloudConnections( files ).remove();
    assertTrue( files.deleted );
    assertEquals( 2, removed.connections().size() );
    assertFalse( "afterwards there is nothing", status().present() );
  }

  @Test
  public void removeWithNoFormerFileIsRefused() {
    files.changed = null;
    try {
      new FormerCloudConnections( files ).remove();
      fail( "refused" );
    } catch ( FormerCloudConnections.Refused expected ) {
      assertFalse( files.deleted );
    }
  }

  private void assertRefused( String reason ) {
    try {
      new FormerCloudConnections( files ).remove();
      fail( "remove() should refuse" );
    } catch ( FormerCloudConnections.Refused r ) {
      assertEquals( reason, r.getMessage() );
      assertFalse( "nothing deleted", files.deleted );
    }
  }
}
