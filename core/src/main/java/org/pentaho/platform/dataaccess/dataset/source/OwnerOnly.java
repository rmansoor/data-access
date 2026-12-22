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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/** Makes uploaded files and their folders readable and writable by the server's own account only (CWBA-754). */
final class OwnerOnly {
  private OwnerOnly() {
  }

  static void file( Path p ) throws IOException {
    set( p, "rw-------" );
  }

  static void folder( Path p ) throws IOException {
    set( p, "rwx------" );
  }

  private static void set( Path p, String perms ) throws IOException {
    try {
      Files.setPosixFilePermissions( p, PosixFilePermissions.fromString( perms ) );
    } catch ( UnsupportedOperationException notPosix ) {
      java.io.File f = p.toFile();
      f.setReadable( false, false );
      f.setReadable( true, true );
      f.setWritable( false, false );
      f.setWritable( true, true );
      if ( perms.charAt( 2 ) == 'x' ) {
        f.setExecutable( false, false );
        f.setExecutable( true, true );
      }
    }
  }
}
