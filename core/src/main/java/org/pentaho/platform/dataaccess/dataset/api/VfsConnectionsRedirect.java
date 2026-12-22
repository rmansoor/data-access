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

package org.pentaho.platform.dataaccess.dataset.api;

import jakarta.ws.rs.Path;

/**
 * The administrators' VFS connections moved to the helix-cloud-storage plugin (CWBA-573), with the same requests and
 * answers: {@code /data-access/api/v2/settings/vfs-connections[/...]} (the list, {@code types}, {@code principals},
 * {@code test}, {@code {id}}, {@code {id}/usage}) answers 308 to {@code /helix-cloud-storage/api/v1/connections[/...]}.
 */
@Path( VfsConnectionsRedirect.OLD )
public class VfsConnectionsRedirect extends MovedRedirect {
  static final String OLD = "/data-access/api/v2/settings/vfs-connections";
  static final String NEW = "/helix-cloud-storage/api/v1/connections";

  public VfsConnectionsRedirect() {
    super( OLD, NEW );
  }
}
