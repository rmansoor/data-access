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

package org.pentaho.platform.dataaccess.secure;

import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * The secure settings files in the repository's administrator-only folder ({@link SecureFiles}), read and written as
 * the system. A file whose permissions were opened up is not read ({@link SecureFiles#read} refuses it).
 */
public final class RepositorySecureFiles implements SecureSettingsGrants.Files {
  private final Supplier<IUnifiedRepository> repository;

  public RepositorySecureFiles( Supplier<IUnifiedRepository> repository ) {
    this.repository = repository;
  }

  @Override
  public String read( String name ) throws IOException {
    return asSystem( () -> SecureFiles.read( repository.get(), name, null ) );
  }

  @Override
  public void write( String name, byte[] content ) throws IOException {
    asSystem( () -> {
      SecureFiles.write( repository.get(), name, content, "Change " + name, null );
      return null;
    } );
  }

  @Override
  public boolean delete( String name ) throws IOException {
    return asSystem( () -> SecureFiles.delete( repository.get(), name, "Delete " + name ) );
  }

  private static <T> T asSystem( Callable<T> work ) throws IOException {
    try {
      return SecurityHelper.getInstance().runAsSystem( work );
    } catch ( IOException | RuntimeException e ) {
      throw e;
    } catch ( Exception e ) {
      throw new IOException( "A secure settings file could not be read or written", e );
    }
  }
}
