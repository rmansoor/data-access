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
 * The first address of the connections' API (CWBA-367, before CWBA-392 renamed cloud connections to VFS connections):
 * {@code /data-access/api/v2/settings/cloud-connections[/...]}. Since CWBA-573 it redirects (308) straight to the
 * helix-cloud-storage plugin, {@code /helix-cloud-storage/api/v1/connections[/...]}, in one step. The request body of
 * the old API still reads there: {@code bucket} for {@code container}, and {@code roles}, {@code users} and
 * {@code allowOutput} for {@code shares} (the answers are in the new shape).
 */
@Path( CloudConnectionsRedirect.OLD )
public class CloudConnectionsRedirect extends MovedRedirect {
  static final String OLD = "/data-access/api/v2/settings/cloud-connections";

  public CloudConnectionsRedirect() {
    super( OLD, VfsConnectionsRedirect.NEW );
  }
}
