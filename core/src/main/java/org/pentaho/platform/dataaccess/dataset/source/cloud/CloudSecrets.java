/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source.cloud;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Encrypts cloud connections' secrets (CWBA-367) with AES-256-GCM under a key kept in a file on the server, outside the
 * repository: a repository export or backup carries only ciphertext, unlike PDI's reversible password encoding. Each
 * value is bound to where it belongs (the connection's id and the field), so a stored value can't be moved to another
 * connection or field and still decrypt.
 *
 * <p>The key is made on first use, readable only by the server's account where the file system allows. Losing it means
 * re-entering the secrets: the stored values can't be read without it.
 *
 * <p><b>Where the key is (CWBA-755).</b> In {@code system/helix-data/secrets.key}, outside the data-access plugin's folder,
 * which an upgrade may replace. Servers from before kept it in {@code system/data-access/secrets.key}: that key is read when
 * there is none in the new place, and copied there (owner-only, never replacing a file, never deleting the old one), at
 * start by {@code SecretKeyMove} and again on first use. A new key is made only when neither place has one, so stored
 * secrets are never orphaned. When both places hold keys that differ, nothing is sealed or opened: the log names both
 * files, and an administrator keeps the one whose saved connections open (try each in the new place, then remove the
 * other).
 */
public final class CloudSecrets {

  /** Marks a value this class encrypted; the version allows another scheme later. */
  public static final String PREFIX = "aesgcm1:";
  /** Overrides where the key is kept (a file path). */
  public static final String KEY_FILE_PROPERTY = "pentaho.datasets.secretKeyFile";
  private static final int KEY_BYTES = 32;
  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Log LOG = LogFactory.getLog( CloudSecrets.class );

  private final Supplier<Path> keyFile;
  private final Supplier<Path> oldKeyFile;
  private volatile SecretKey key;

  public CloudSecrets( Supplier<Path> keyFile ) {
    this( keyFile, () -> null );
  }

  /**
   * @param keyFile where the key is kept, and made when there is none
   * @param oldKeyFile where it was kept before (CWBA-755), or a supplier of null: read and copied, never written or deleted
   */
  public CloudSecrets( Supplier<Path> keyFile, Supplier<Path> oldKeyFile ) {
    this.keyFile = keyFile;
    this.oldKeyFile = oldKeyFile;
  }

  /** Thrown when a value can't be decrypted: no key, another server's key, or a value that was changed. */
  public static final class Unreadable extends IllegalStateException {
    Unreadable( String message, Throwable cause ) {
      super( message, cause );
    }
  }

  /**
   * The cause of an {@link Unreadable} when the key is in two places and they differ: entering the secrets again doesn't
   * help, an administrator must settle the key. Plugins recognise it by its simple name; it holds no path and no key.
   */
  public static final class SecretKeyLocked extends IllegalStateException {
    SecretKeyLocked() {
      super( "The server's key for stored secrets must be settled by an administrator" );
    }
  }

  /** Whether a stored value is one this class encrypted. */
  public static boolean isSealed( String stored ) {
    return stored != null && stored.startsWith( PREFIX );
  }

  /** {@code plain} encrypted for {@code context} (such as {@code <connection id>/secretKey}); null and empty as they are. */
  public String seal( String plain, String context ) {
    if ( plain == null || plain.isEmpty() ) {
      return plain;
    }
    try {
      byte[] iv = new byte[ IV_BYTES ];
      RANDOM.nextBytes( iv );
      Cipher c = Cipher.getInstance( "AES/GCM/NoPadding" );
      c.init( Cipher.ENCRYPT_MODE, key( true ), new GCMParameterSpec( TAG_BITS, iv ) );
      c.updateAAD( context.getBytes( StandardCharsets.UTF_8 ) );
      byte[] sealed = c.doFinal( plain.getBytes( StandardCharsets.UTF_8 ) );
      byte[] out = Arrays.copyOf( iv, IV_BYTES + sealed.length );
      System.arraycopy( sealed, 0, out, IV_BYTES, sealed.length );
      return PREFIX + Base64.getEncoder().encodeToString( out );
    } catch ( GeneralSecurityException e ) {
      throw new IllegalStateException( "A secret couldn't be encrypted", e );
    }
  }

  /**
   * A stored value in clear. Values this class didn't encrypt are refused: a secret must never be read from a file
   * someone edited by hand.
   *
   * @throws Unreadable when it can't be decrypted
   */
  public String unseal( String stored, String context ) {
    if ( stored == null || stored.isEmpty() ) {
      return stored;
    }
    if ( !isSealed( stored ) ) {
      throw new Unreadable( "A stored secret isn't encrypted; save it again", null );
    }
    try {
      byte[] all = Base64.getDecoder().decode( stored.substring( PREFIX.length() ) );
      if ( all.length <= IV_BYTES ) {
        throw new Unreadable( "A stored secret is damaged; save it again", null );
      }
      Cipher c = Cipher.getInstance( "AES/GCM/NoPadding" );
      c.init( Cipher.DECRYPT_MODE, key( false ), new GCMParameterSpec( TAG_BITS, all, 0, IV_BYTES ) );
      c.updateAAD( context.getBytes( StandardCharsets.UTF_8 ) );
      return new String( c.doFinal( all, IV_BYTES, all.length - IV_BYTES ), StandardCharsets.UTF_8 );
    } catch ( GeneralSecurityException | IllegalArgumentException e ) {
      throw new Unreadable( "A stored secret can't be decrypted with this server's key; enter it again", e );
    }
  }

  private SecretKey key( boolean create ) {
    SecretKey k = key;
    if ( k != null ) {
      return k;
    }
    synchronized ( this ) {
      if ( key != null ) {
        return key;
      }
      Path file = keyFile.get();
      Path old = other( file, oldKeyFile.get() );
      try {
        byte[] raw = settle( file, old );
        if ( raw == null ) {
          if ( !create ) {
            throw new Unreadable( "This server has no key for stored secrets (" + file.getFileName() + "); enter them again", null );
          }
          create( file );
          raw = settle( file, old );
          if ( raw == null ) {
            throw new Unreadable( "The key for stored secrets couldn't be made", null );
          }
        }
        key = new SecretKeySpec( raw, "AES" );
        return key;
      } catch ( IOException | IllegalArgumentException e ) {
        throw new Unreadable( "The key for stored secrets couldn't be read", e );
      }
    }
  }

  /** {@code old}, unless it is null or the same file as {@code file}. */
  private static Path other( Path file, Path old ) {
    if ( old == null || old.toAbsolutePath().normalize().equals( file.toAbsolutePath().normalize() ) ) {
      return null;
    }
    return old;
  }

  /**
   * The key to use, copying the old one to the new place when only the old place has one; null when neither has one.
   *
   * @throws Unreadable when both places hold keys that differ, or a key isn't a 256-bit key
   */
  private static byte[] settle( Path file, Path old ) throws IOException {
    boolean here = Files.exists( file, LinkOption.NOFOLLOW_LINKS );
    boolean there = old != null && Files.isRegularFile( old, LinkOption.NOFOLLOW_LINKS );
    if ( here && there ) {
      byte[] mine = read( file );
      if ( !Arrays.equals( mine, read( old ) ) ) {
        // Paths only: never the keys, nor anything derived from them.
        LOG.error( "Stored secrets are locked: the key for them is in two places and the two keys differ: " + file + " and "
          + old + ". The right key is the one with which the saved connections open. Keep that one as " + file
          + ", remove " + old + ", and the secrets open again." );
        throw new Unreadable( "The server has two different keys for stored secrets; an administrator must keep one (see the server log)",
          new SecretKeyLocked() );
      }
      return mine;
    }
    if ( here ) {
      return read( file );
    }
    if ( there ) {
      byte[] raw = read( old );
      if ( copy( old, file ) ) {
        return settle( file, old ); // what is in the new place now, mine or one made at the same moment
      }
      return raw;
    }
    return null;
  }

  /**
   * Copies the key from where servers before CWBA-755 kept it, when there is none in the new place; never replaces a file
   * and never deletes the old one. Used at start, so a key that isn't used between two upgrades isn't lost.
   *
   * @return whether the key was copied
   */
  public static boolean copyOldKey( Path old, Path file ) {
    old = other( file, old );
    if ( old == null || !Files.isRegularFile( old, LinkOption.NOFOLLOW_LINKS ) || Files.exists( file, LinkOption.NOFOLLOW_LINKS ) ) {
      if ( old != null && Files.isRegularFile( old, LinkOption.NOFOLLOW_LINKS ) && Files.isRegularFile( file, LinkOption.NOFOLLOW_LINKS ) ) {
        try {
          settle( file, old ); // logs when they differ
        } catch ( IOException | RuntimeException e ) {
          LOG.debug( "The keys for stored secrets couldn't be compared", e );
        }
      }
      return false;
    }
    try {
      read( old );
      return copy( old, file );
    } catch ( IOException | RuntimeException e ) {
      LOG.warn( "The key for stored secrets in " + old + " couldn't be copied to " + file + "; it is still read from there", e );
      return false;
    }
  }

  /** Copies the key, owner-only, through a temporary file; false when it couldn't (logged) or another copy got there first. */
  private static boolean copy( Path old, Path file ) {
    Path tmp = null;
    try {
      Path folder = file.toAbsolutePath().getParent();
      createFolder( folder );
      tmp = Files.createTempFile( folder, ".key", ".tmp" );
      ownerOnly( tmp );
      Files.write( tmp, Files.readAllBytes( old ), StandardOpenOption.TRUNCATE_EXISTING );
      Files.move( tmp, file );
      tmp = null;
      LOG.info( "The key for stored secrets was copied from " + old + " to " + file + "; the old file is kept" );
      return true;
    } catch ( FileAlreadyExistsException made ) {
      return true; // settle() then compares what is there
    } catch ( IOException e ) {
      LOG.warn( "The key for stored secrets couldn't be copied from " + old + " to " + file + "; it is read from " + old
        + " until it can be", e );
      return false;
    } finally {
      if ( tmp != null ) {
        try {
          Files.deleteIfExists( tmp );
        } catch ( IOException e ) {
          LOG.debug( "A partial key copy was left: " + tmp, e );
        }
      }
    }
  }

  private static byte[] read( Path file ) throws IOException {
    byte[] raw = Base64.getDecoder().decode( Files.readString( file, StandardCharsets.US_ASCII ).trim() );
    if ( raw.length != KEY_BYTES ) {
      throw new Unreadable( "The key for stored secrets (" + file.getFileName() + ") isn't a 256-bit key", null );
    }
    return raw;
  }

  private static void create( Path file ) throws IOException {
    createFolder( file.toAbsolutePath().getParent() );
    byte[] raw = new byte[ KEY_BYTES ];
    RANDOM.nextBytes( raw );
    Path tmp = Files.createTempFile( file.toAbsolutePath().getParent(), ".key", ".tmp" );
    try {
      ownerOnly( tmp );
      Files.writeString( tmp, Base64.getEncoder().encodeToString( raw ) + "\n", StandardCharsets.US_ASCII, StandardOpenOption.TRUNCATE_EXISTING );
      try {
        // Another request may have made it first: theirs wins, so every value uses one key.
        Files.move( tmp, file );
      } catch ( FileAlreadyExistsException made ) {
        // fine
      }
    } finally {
      Files.deleteIfExists( tmp );
    }
  }

  /** Makes the key's folder when there is none, readable only by the server's account (700 where POSIX). */
  private static void createFolder( Path folder ) throws IOException {
    if ( Files.isDirectory( folder ) ) {
      return;
    }
    Files.createDirectories( folder );
    setPosix( folder, "rwx------" );
  }

  /**
   * At start: makes an existing key file readable and writable by the server's account only (600), and, when
   * {@code folderToo}, its folder too (700). Only on file systems with POSIX permissions; elsewhere nothing changes. Never
   * reads, moves, replaces or deletes the key, never follows a link, and never fails: a problem is logged.
   */
  public static void tighten( Path file, boolean folderToo ) {
    if ( file == null ) {
      return;
    }
    try {
      if ( Files.isRegularFile( file, LinkOption.NOFOLLOW_LINKS ) ) {
        setPosix( file, "rw-------" );
      }
      Path folder = file.toAbsolutePath().getParent();
      if ( folderToo && folder != null && Files.isDirectory( folder, LinkOption.NOFOLLOW_LINKS ) ) {
        setPosix( folder, "rwx------" );
      }
    } catch ( IOException | RuntimeException e ) {
      LOG.warn( "The permissions of the key for stored secrets couldn't be made owner-only: " + file, e );
    }
  }

  /** Sets these permissions unless they are already so; does nothing where the file system has no POSIX permissions. */
  private static void setPosix( Path p, String perms ) throws IOException {
    try {
      Set<PosixFilePermission> want = PosixFilePermissions.fromString( perms );
      if ( !want.equals( Files.getPosixFilePermissions( p, LinkOption.NOFOLLOW_LINKS ) ) ) {
        Files.setPosixFilePermissions( p, want );
      }
    } catch ( UnsupportedOperationException notPosix ) {
      // Windows and other file systems without POSIX permissions: left as they are
    }
  }

  private static void ownerOnly( Path p ) {
    try {
      Set<PosixFilePermission> rw = PosixFilePermissions.fromString( "rw-------" );
      Files.setPosixFilePermissions( p, rw );
    } catch ( UnsupportedOperationException | IOException notPosix ) {
      p.toFile().setReadable( false, false );
      p.toFile().setReadable( true, true );
      p.toFile().setWritable( false, false );
      p.toFile().setWritable( true, true );
    }
  }
}
