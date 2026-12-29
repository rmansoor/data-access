/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

/** Whether the platform has started and its repository answers ({@code /etc} is there), for work done in a thread at start. */
final class RepositoryReady {
  private RepositoryReady() {
  }

  static boolean now() {
    try {
      if ( !PentahoSystem.getInitializedOK() ) {
        return false;
      }
      IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
      return repo != null && SecurityHelper.getInstance().runAsSystem( () -> repo.getFile( "/etc" ) != null );
    } catch ( Exception | LinkageError e ) {
      return false;
    }
  }
}
