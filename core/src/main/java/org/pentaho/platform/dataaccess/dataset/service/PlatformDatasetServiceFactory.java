/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;

import java.util.function.Supplier;

/**
 * Builds a {@link DatasetService} for the current request: repository storage, the platform's
 * data-access permissions, and the signed-in user from the session. Wired into the REST resource
 * by the plugin's Spring context.
 */
public class PlatformDatasetServiceFactory implements Supplier<DatasetService> {

  private final DatasetStore store;
  private final DatasetPermissions permissions;
  private final DatasetSharing sharing;
  private final SourceAdapters sources;

  public PlatformDatasetServiceFactory() {
    this( new RepositoryDatasetStore(), new PlatformDatasetPermissions(), new RepositoryDatasetSharing(), SourceAdapters.platform() );
  }

  public PlatformDatasetServiceFactory( DatasetStore store, DatasetPermissions permissions, DatasetSharing sharing,
                                        SourceAdapters sources ) {
    this.store = store;
    this.permissions = permissions;
    this.sharing = sharing;
    this.sources = sources;
  }

  @Override
  public DatasetService get() {
    return new DatasetService( store, permissions, PlatformDatasetServiceFactory::currentUser, sharing, sources );
  }

  private static String currentUser() {
    IPentahoSession session = PentahoSessionHolder.getSession();
    return session == null ? null : session.getName();
  }
}
