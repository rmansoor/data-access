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
 */
public final class VfsMissing extends VfsConnectionException {
  private static final long serialVersionUID = 1L;

  public VfsMissing( String message ) {
    super( Kind.NOT_FOUND, message );
  }
}
