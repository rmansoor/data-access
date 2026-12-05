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
package org.pentaho.platform.dataaccess.dataset;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.di.core.encryption.Encr;
import org.pentaho.di.core.encryption.KettleTwoWayPasswordEncoder;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAce;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Settings files that hold secrets (the assistant's API key, API connections' header values): kept in
 * {@value #FOLDER}, which with each file gets its own administrator-only permissions instead of what it would inherit
 * from /etc, and checked before use, so a later change to /etc's permissions can't expose them. Secret values are
 * encrypted with PDI's password encoder ({@link Encr}, the one the server is configured with), so repository exports
 * and backups don't carry them in clear text. All calls run as the caller; callers wrap them in the system session.
 */
public final class SecureFiles {

  private static final Log LOG = LogFactory.getLog( SecureFiles.class );
  public static final String FOLDER = DatasetPaths.ROOT + "/secure";
  private static final String PREFIX = KettleTwoWayPasswordEncoder.PASSWORD_ENCRYPTED_PREFIX;

  private SecureFiles() {
  }

  /**
   * A file's text, or null when there is none. One kept at {@code legacyPath} (before it moved here) is read when
   * there's none here yet; the next {@link #write} moves it.
   *
   * @throws IllegalStateException when the file or folder no longer has administrator-only permissions
   */
  public static String read( IUnifiedRepository repo, String name, String legacyPath ) throws Exception {
    RepositoryFile f = repo.getFile( FOLDER + "/" + name );
    if ( f == null ) {
      RepositoryFile legacy = legacyPath == null ? null : repo.getFile( legacyPath );
      return legacy == null ? null : text( repo, legacy );
    }
    if ( !trusted( repo, f ) ) {
      LOG.error( FOLDER + "/" + name + " or its folder no longer has administrator-only permissions: its secrets aren't used. "
        + "Save the settings again as an administrator to restore them." );
      throw new IllegalStateException( "The settings file " + name + " isn't administrator-only any more" );
    }
    return text( repo, f );
  }

  /** Writes a file, giving it and {@value #FOLDER} administrator-only permissions; one at {@code legacyPath} goes. */
  public static void write( IUnifiedRepository repo, String name, byte[] json, String comment, String legacyPath ) {
    String role = adminRole();
    RepositoryFile folder = repo.getFile( FOLDER );
    if ( folder == null ) {
      RepositoryFile root = repo.getFile( DatasetPaths.ROOT );
      if ( root == null ) {
        root = repo.createFolder( repo.getFile( "/etc" ).getId(), new RepositoryFile.Builder( "datasets" ).folder( true ).build(),
          "Create the datasets folder" );
      }
      folder = repo.createFolder( root.getId(), new RepositoryFile.Builder( "secure" ).folder( true ).build(),
        "Create the folder for datasets' secrets" );
    }
    lockDown( repo, folder, role );
    SimpleRepositoryFileData data = new SimpleRepositoryFileData( new ByteArrayInputStream( json ), StandardCharsets.UTF_8.name(),
      "application/json" );
    RepositoryFile f = repo.getFile( FOLDER + "/" + name );
    if ( f != null ) {
      f = repo.updateFile( f, data, comment );
    } else {
      f = repo.createFile( folder.getId(), new RepositoryFile.Builder( name ).build(), data, comment );
    }
    lockDown( repo, f, role );
    RepositoryFile legacy = legacyPath == null ? null : repo.getFile( legacyPath );
    if ( legacy != null ) {
      repo.deleteFile( legacy.getId(), true, "Moved to " + FOLDER );
    }
  }

  /** A secret as stored: encrypted (marked with PDI's prefix); null and blank as they are. */
  public static String seal( String plain ) {
    if ( plain == null || plain.isEmpty() || plain.startsWith( PREFIX ) ) {
      return plain;
    }
    try {
      String e = Encr.encryptPasswordIfNotUsingVariables( plain );
      if ( e != null && e.startsWith( PREFIX ) ) {
        return e;
      }
    } catch ( RuntimeException notInitialised ) {
      // outside a running server: PDI's default encoder
    }
    return PREFIX + KettleTwoWayPasswordEncoder.encryptPassword( plain );
  }

  /** A stored secret in clear: decrypted when it is encrypted; one saved before encryption as it is. */
  public static String unseal( String stored ) {
    if ( stored == null || !stored.startsWith( PREFIX ) ) {
      return stored;
    }
    try {
      String d = Encr.decryptPasswordOptionallyEncrypted( stored );
      if ( d != null && !d.startsWith( PREFIX ) ) {
        return d;
      }
    } catch ( RuntimeException notInitialised ) {
      // outside a running server: PDI's default encoder
    }
    return KettleTwoWayPasswordEncoder.decryptPassword( stored.substring( PREFIX.length() ) );
  }

  static boolean trusted( IUnifiedRepository repo, RepositoryFile f ) {
    String role = adminRole();
    RepositoryFile folder = repo.getFile( FOLDER );
    return folder != null && isAdminOnly( repo.getAcl( f.getId() ), role ) && isAdminOnly( repo.getAcl( folder.getId() ), role );
  }

  private static String text( IUnifiedRepository repo, RepositoryFile f ) throws Exception {
    try ( InputStream in = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
      return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
    }
  }

  private static void lockDown( IUnifiedRepository repo, RepositoryFile f, String role ) {
    RepositoryFileAcl acl = repo.getAcl( f.getId() );
    if ( !isAdminOnly( acl, role ) ) {
      repo.updateAcl( adminOnly( acl, role ) );
    }
  }

  /** The platform's administrator role. */
  public static String adminRole() {
    String r = null;
    try {
      r = PentahoSystem.get( String.class, "singleTenantAdminRoleName", null );
    } catch ( RuntimeException e ) {
      // no such bean: the default
    }
    return r == null || r.isBlank() ? "Administrator" : r;
  }

  /** {@code current} with every entry replaced by full control for the administrator role, nothing inherited. */
  static RepositoryFileAcl adminOnly( RepositoryFileAcl current, String role ) {
    return new RepositoryFileAcl.Builder( current ).entriesInheriting( false ).clearAces()
      .ace( new RepositoryFileSid( role, RepositoryFileSid.Type.ROLE ), RepositoryFilePermission.ALL ).build();
  }

  /** Whether an ACL lets only the administrator role in: no inherited entries, and only that role's. */
  public static boolean isAdminOnly( RepositoryFileAcl acl, String role ) {
    if ( acl == null || acl.isEntriesInheriting() || acl.getAces().isEmpty() ) {
      return false;
    }
    for ( RepositoryFileAce ace : acl.getAces() ) {
      RepositoryFileSid sid = ace.getSid();
      if ( sid.getType() != RepositoryFileSid.Type.ROLE || !role.equals( sid.getName() ) ) {
        return false;
      }
    }
    return true;
  }
}
