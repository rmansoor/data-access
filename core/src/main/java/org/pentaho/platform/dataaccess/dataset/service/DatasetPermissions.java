/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

/**
 * Who may read and who may change datasets. On the server this is {@link PlatformDatasetPermissions}:
 * the same rules as the rest of data access.
 */
public interface DatasetPermissions {

  /** May list and read datasets (data-access view permission). */
  boolean canView();

  /** May create, change and delete datasets (data-access manage permission). */
  boolean canManage();

  /** Administers security: sees and changes every dataset whatever its sharing. */
  default boolean canAdminister() {
    return false;
  }

  /** May certify datasets and withdraw certifications (the "Certify Datasets" permission). */
  default boolean canCertify() {
    return false;
  }

  /** Who is asking, as row rules read them (CWBA-75): their name, roles and session attributes. */
  default Viewer viewer() {
    return Viewer.nobody();
  }
}
