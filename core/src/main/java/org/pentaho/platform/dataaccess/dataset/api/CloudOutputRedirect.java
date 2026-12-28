/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.api;

import jakarta.ws.rs.Path;

/**
 * The schedule dialog's output targets moved to the helix-cloud-storage plugin (CWBA-573):
 * {@code /data-access/api/v2/cloud-output/targets[/...]} ({@code targets} and {@code targets/{id}/folders}) answers 308
 * to {@code /helix-cloud-storage/api/v1/output/targets[/...]}.
 */
@Path( CloudOutputRedirect.OLD )
public class CloudOutputRedirect extends MovedRedirect {
  static final String OLD = "/data-access/api/v2/cloud-output";
  static final String NEW = "/helix-cloud-storage/api/v1/output";

  public CloudOutputRedirect() {
    super( OLD, NEW );
  }
}
