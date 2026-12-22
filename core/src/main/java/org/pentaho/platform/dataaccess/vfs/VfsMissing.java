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

import org.pentaho.platform.api.vfs.VfsConnectionException;

/**
 * A {@link Kind#NOT_FOUND} that isn't a missing file or folder: the connection's bucket or container, which nothing
 * written through the connection creates. Other plugins see an ordinary {@code NOT_FOUND}; data-access tells them apart
 * by this type, never by the message (from the storage library's {@code NotFound.missing()}).
 *
 * <p>Since CWBA-573 the service is the helix-cloud-storage plugin, which throws its own class of this name
 * ({@code org.pentaho.platform.plugin.cloudstorage.VfsMissing}) from its own class loader: data-access can't name that
 * type, so {@link #isMissingFolder} goes by the class's simple name, {@value #NAME}.
 */
public final class VfsMissing extends VfsConnectionException {
  private static final long serialVersionUID = 1L;
  /** The simple name of this class and of the cloud storage plugin's. */
  static final String NAME = "VfsMissing";

  public VfsMissing( String message ) {
    super( Kind.NOT_FOUND, message );
  }

  /**
   * Whether a failure is only a file or folder that isn't there (yet): {@code NOT_FOUND}, but not one of these. A missing
   * bucket or container stays a failure, since nothing written through the connection creates it; a connection deleted
   * since the check isn't "not found" at all, it is refused (CWBA-422). The message is never read.
   */
  public static boolean isMissingFolder( VfsConnectionException e ) {
    return e.getKind() == Kind.NOT_FOUND && !( e instanceof VfsMissing ) && !NAME.equals( e.getClass().getSimpleName() );
  }
}
