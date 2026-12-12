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

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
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

  private final Supplier<Path> keyFile;
  private volatile SecretKey key;

  public CloudSecrets( Supplier<Path> keyFile ) {
    this.keyFile = keyFile;
  }

  /** Thrown when a value can't be decrypted: no key, another server's key, or a value that was changed. */
  public static final class Unreadable extends IllegalStateException {
    Unreadable( String message, Throwable cause ) {
      super( message, cause );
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
      try {
        if ( !Files.exists( file ) ) {
          if ( !create ) {
            throw new Unreadable( "This server has no key for stored secrets (" + file.getFileName() + "); enter them again", null );
          }
          create( file );
        }
        byte[] raw = Base64.getDecoder().decode( Files.readString( file, StandardCharsets.US_ASCII ).trim() );
        if ( raw.length != KEY_BYTES ) {
          throw new Unreadable( "The key for stored secrets (" + file.getFileName() + ") isn't a 256-bit key", null );
        }
        key = new SecretKeySpec( raw, "AES" );
        return key;
      } catch ( IOException | IllegalArgumentException e ) {
        throw new Unreadable( "The key for stored secrets couldn't be read", e );
      }
    }
  }

  private static void create( Path file ) throws IOException {
    Files.createDirectories( file.toAbsolutePath().getParent() );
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
