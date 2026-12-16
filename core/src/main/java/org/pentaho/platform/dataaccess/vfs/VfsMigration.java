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
package org.pentaho.platform.dataaccess.vfs;

import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Converts the cloud connections of CWBA-367 (a list of roles, a list of users and one "allow output" switch) into VFS
 * connections (CWBA-392: shares with permissions). Ids, names, settings, the root and the stamps are kept as they are,
 * and so are the encrypted secrets, byte for byte: they stay bound to the same id and field, so they decrypt with the
 * same key.
 *
 * <p>Sharing keeps its meaning:
 * <ul>
 *   <li>Everyone a connection was shared with, by role or by user, can still read.</li>
 *   <li>If scheduled output was allowed, every one of those shares also gets {@code SCHEDULED_OUTPUT}, because that is
 *   who could send output. Administrators could too (they could use every connection), so the administrator role gets a
 *   {@code SCHEDULED_OUTPUT} share. Nobody gets {@code WRITE}, which is new.</li>
 * </ul>
 */
public final class VfsMigration {
  static final String READ = "READ";
  static final String OUTPUT = "SCHEDULED_OUTPUT";

  private VfsMigration() {
  }

  public static List<VfsConnectionRecord> fromCloud( List<CloudConnection> old, String adminRole ) {
    List<VfsConnectionRecord> out = new ArrayList<>();
    for ( CloudConnection c : old ) {
      VfsConnectionRecord r = new VfsConnectionRecord();
      r.setId( c.getId() );
      r.setName( c.getName() );
      r.setType( c.getType() );
      r.setSettings( c.getSettings() );
      r.setSecrets( new LinkedHashMap<>( c.getSecrets() ) );
      r.setContainer( c.getBucket() );
      r.setPrefix( c.getPrefix() );
      r.setCreatedBy( c.getCreatedBy() );
      r.setCreated( c.getCreated() );
      r.setChangedBy( c.getChangedBy() );
      r.setChanged( c.getChanged() );
      List<VfsConnectionRecord.Share> shares = new ArrayList<>();
      for ( String role : c.getRoles() ) {
        shares.add( new VfsConnectionRecord.Share( VfsConnectionRecord.Share.ROLE, role, access( c.isAllowOutput() ) ) );
      }
      for ( String user : c.getUsers() ) {
        shares.add( new VfsConnectionRecord.Share( VfsConnectionRecord.Share.USER, user, access( c.isAllowOutput() ) ) );
      }
      if ( c.isAllowOutput() && adminRole != null ) {
        VfsConnectionRecord.Share admins = shares.stream()
          .filter( s -> VfsConnectionRecord.Share.ROLE.equals( s.getKind() ) && adminRole.equals( s.getName() ) ).findFirst().orElse( null );
        if ( admins == null ) {
          shares.add( new VfsConnectionRecord.Share( VfsConnectionRecord.Share.ROLE, adminRole, Set.of( OUTPUT ) ) );
        }
      }
      r.setShares( shares );
      out.add( r );
    }
    return out;
  }

  private static Set<String> access( boolean output ) {
    Set<String> a = new LinkedHashSet<>();
    a.add( READ );
    if ( output ) {
      a.add( OUTPUT );
    }
    return a;
  }
}
