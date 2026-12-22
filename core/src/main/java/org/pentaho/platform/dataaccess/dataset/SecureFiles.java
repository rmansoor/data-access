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
import org.pentaho.platform.api.engine.IUserRoleListService;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.pdi.AdminOnly;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;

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
  private static final String DEFAULT_ADMIN_ROLE = "Administrator";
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
    String role = adminRole();
    if ( !role.equals( DEFAULT_ADMIN_ROLE ) ) {
      correctRole( repo, repo.getFile( FOLDER ), role );
      correctRole( repo, f, role );
    }
    if ( !trusted( repo, f ) ) {
      LOG.error( FOLDER + "/" + name + " or its folder no longer has administrator-only permissions: its secrets aren't used. "
        + "Restore its permissions (only the role " + role + ", nothing inherited), or restore the file from a backup." );
      throw new IllegalStateException( "The settings file " + name + " isn't administrator-only any more" );
    }
    return text( repo, f );
  }

  /**
   * Writes a file, giving it and {@value #FOLDER} administrator-only permissions; one at {@code legacyPath} goes.
   *
   * <p>A new file, and the folder when it is new, are <b>created with</b> their administrator-only permissions, in one
   * repository call each. They are never there for a moment with the permissions they inherit: a server that stops
   * between two calls would leave a file that {@link #read} refuses as untrusted, and anyone reading in that moment
   * would find it empty. An existing file or folder that isn't administrator-only is locked down as before.
   */
  public static void write( IUnifiedRepository repo, String name, byte[] json, String comment, String legacyPath ) {
    String role = adminRole();
    RepositoryFile folder = repo.getFile( FOLDER );
    if ( folder == null ) {
      RepositoryFile root = repo.getFile( DatasetPaths.ROOT );
      if ( root == null ) {
        root = repo.createFolder( repo.getFile( "/etc" ).getId(), new RepositoryFile.Builder( "datasets" ).folder( true ).build(),
          "Create the datasets folder" );
      }
      folder = repo.createFolder( root.getId(), new RepositoryFile.Builder( "secure" ).folder( true ).build(), newAdminOnly( role ),
        "Create the folder for datasets' secrets" );
    }
    lockDown( repo, folder, role );
    SimpleRepositoryFileData data = new SimpleRepositoryFileData( new ByteArrayInputStream( json ), StandardCharsets.UTF_8.name(),
      "application/json" );
    RepositoryFile f = repo.getFile( FOLDER + "/" + name );
    if ( f != null ) {
      f = repo.updateFile( f, data, comment );
    } else {
      f = repo.createFile( folder.getId(), new RepositoryFile.Builder( name ).build(), data, newAdminOnly( role ), comment );
    }
    lockDown( repo, f, role );
    RepositoryFile legacy = legacyPath == null ? null : repo.getFile( legacyPath );
    if ( legacy != null ) {
      repo.deleteFile( legacy.getId(), true, "Moved to " + FOLDER );
    }
  }

  /**
   * Deletes a file of {@value #FOLDER} (permanently, not to the trash); false when there is none. The folder and the
   * other files stay.
   */
  public static boolean delete( IUnifiedRepository repo, String name, String comment ) {
    RepositoryFile f = repo.getFile( FOLDER + "/" + name );
    if ( f == null ) {
      return false;
    }
    repo.deleteFile( f.getId(), true, comment );
    return true;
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
    RepositoryFileAcl fileAcl = repo.getAcl( f.getId() );
    RepositoryFileAcl folderAcl = folder == null ? null : repo.getAcl( folder.getId() );
    boolean ok = isAdminOnly( fileAcl, role ) && isAdminOnly( folderAcl, role );
    if ( !ok ) {
      // say why, never what is in it (CWBA-206)
      LOG.warn( FOLDER + "/" + f.getName() + " is not administrators-only (file: " + describe( fileAcl ) + "; folder: "
        + describe( folderAcl ) + "; administrator role: " + role + ")" );
    }
    return ok;
  }

  /** An ACL in a log line: its owner, whether it inherits, and its entries' recipients; nothing else (CWBA-695: shared). */
  static String describe( RepositoryFileAcl acl ) {
    return AdminOnly.describe( acl );
  }

  private static String text( IUnifiedRepository repo, RepositoryFile f ) throws Exception {
    try ( InputStream in = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
      return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
    }
  }

  /** Makes a file outside {@link #FOLDER} one that only administrators, and the system, may read or change. */
  public static void keepForAdministrators( IUnifiedRepository repo, RepositoryFile f ) {
    lockDown( repo, f, adminRole() );
  }

  private static void lockDown( IUnifiedRepository repo, RepositoryFile f, String role ) {
    RepositoryFileAcl acl = repo.getAcl( f.getId() );
    if ( !isAdminOnly( acl, role ) ) {
      repo.updateAcl( adminOnly( acl, role ) );
    }
  }

  /**
   * Files locked down for the role "Administrator" on a server whose administrator role has another name: the role was
   * renamed afterwards, or the lookup before CWBA-422 found no name. One that still has exactly those permissions gets
   * the server's own role, so its content stays usable; any other permissions are left as they are, for
   * {@link #trusted} to refuse.
   */
  private static void correctRole( IUnifiedRepository repo, RepositoryFile f, String role ) {
    RepositoryFileAcl acl = f == null ? null : repo.getAcl( f.getId() );
    if ( acl == null || acl.getAces().isEmpty() || !isAdminOnly( acl, DEFAULT_ADMIN_ROLE ) ) {
      return;
    }
    repo.updateAcl( adminOnly( acl, role ) );
    LOG.warn( f.getName() + " in " + DatasetPaths.ROOT + " was locked for the role " + DEFAULT_ADMIN_ROLE
      + "; it is now locked for this server's administrator role, " + role );
  }

  /**
   * The platform's administrator role: {@code singleTenantAdminAuthorityName} in repository.spring.properties
   * (CWBA-695: the check Studio Reporting shares, in studio-common's {@link AdminOnly}).
   */
  public static String adminRole() {
    return AdminOnly.adminRole();
  }

  /** The platform's administrator user, who owns what is written as the system. */
  static String adminUser() {
    return AdminOnly.adminUser();
  }

  /**
   * Whether an ACL's owner is an administrator: the platform's administrator user, the repository's own admin user,
   * the administrator role, or a user in that role (studio-common's {@link AdminOnly} decides). When it says no
   * because the owner's roles couldn't be looked up, a warning says so (the exception's type only), so an
   * administrator can see why a secure file isn't trusted.
   */
  static boolean adminOwner( RepositoryFileSid owner ) {
    if ( AdminOnly.adminOwner( owner ) ) {
      return true;
    }
    if ( owner != null && owner.getName() != null && owner.getType() == RepositoryFileSid.Type.USER ) {
      try {
        IUserRoleListService users = PentahoSystem.get( IUserRoleListService.class );
        if ( users != null ) {
          users.getRolesForUser( null, owner.getName() );
        }
      } catch ( RuntimeException | LinkageError e ) {
        warn.accept( "Couldn't look up the roles of " + owner.getName() + ", who owns a file in " + FOLDER + " ("
          + e.getClass().getName() + "): it is not trusted" );
      }
    }
    return false;
  }

  /** Where {@link #adminOwner}'s warning goes; tests replace it. */
  static java.util.function.Consumer<String> warn = LOG::warn;

  /**
   * {@code current} with every entry replaced by full control for the administrator role, nothing inherited, and
   * owned by the administrator user unless an administrator already owns it.
   */
  static RepositoryFileAcl adminOnly( RepositoryFileAcl current, String role ) {
    RepositoryFileAcl.Builder b = new RepositoryFileAcl.Builder( current ).entriesInheriting( false ).clearAces()
      .ace( new RepositoryFileSid( role, RepositoryFileSid.Type.ROLE ), RepositoryFilePermission.ALL );
    if ( !adminOwner( current.getOwner() ) ) {
      b.owner( new RepositoryFileSid( adminUser(), RepositoryFileSid.Type.USER ) );
    }
    return b.build();
  }

  /** The permissions of a file or folder that is new: owned by the administrator user, only the administrator role in, nothing inherited. */
  static RepositoryFileAcl newAdminOnly( String role ) {
    return new RepositoryFileAcl.Builder( new RepositoryFileSid( adminUser(), RepositoryFileSid.Type.USER ) ).entriesInheriting( false )
      .ace( new RepositoryFileSid( role, RepositoryFileSid.Type.ROLE ), RepositoryFilePermission.ALL ).build();
  }

  /**
   * Whether an ACL lets only administrators in: owned by an administrator, no inherited entries, and no entries but
   * the administrator role's; no entries at all counts (CWBA-206). Studio-common's {@link AdminOnly} decides.
   */
  public static boolean isAdminOnly( RepositoryFileAcl acl, String role ) {
    return AdminOnly.isAdminOnly( acl, role, SecureFiles::adminOwner );
  }

  static boolean isAdminOnly( RepositoryFileAcl acl, String role, Predicate<RepositoryFileSid> adminOwner ) {
    return AdminOnly.isAdminOnly( acl, role, adminOwner );
  }
}
