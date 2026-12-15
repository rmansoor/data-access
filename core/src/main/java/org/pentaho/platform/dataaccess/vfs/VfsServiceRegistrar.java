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

import io.github.rmansoor.vfs.VfsProvider;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoObjectRegistration;
import org.pentaho.platform.api.vfs.IVfsConnectionService;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Publishes the VFS connections service (CWBA-392) in PentahoSystem as {@link IVfsConnectionService}, so that every
 * plugin gets the one object with {@code PentahoSystem.get( IVfsConnectionService.class )}. The storage providers
 * (the vfs-* jars in this plugin's lib) are loaded once, here, and only this service opens them: other plugins need none of
 * those jars. Wired by the plugin's Spring context ({@code init-method="register"}).
 */
public class VfsServiceRegistrar {
  private static final Log LOG = LogFactory.getLog( VfsServiceRegistrar.class );
  private final Supplier<DatasetService> service;
  private IPentahoObjectRegistration registration;

  public VfsServiceRegistrar( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /** Spring's init-method. */
  public void register() {
    try {
      DatasetService datasets = service.get();
      VfsConnectionServiceImpl impl = datasets.vfsService();
      registration = PentahoSystem.registerObject( impl, IVfsConnectionService.class );
      boolean found = PentahoSystem.get( IVfsConnectionService.class ) == impl;
      if ( found ) {
        LOG.info( "The VFS connections service is on (CWBA-392) and PentahoSystem hands it to other plugins; providers: "
          + describe( datasets.vfsProviders() ) );
      } else {
        LOG.error( "The VFS connections service was registered, but PentahoSystem does not hand it out: other plugins can't use it" );
      }
    } catch ( RuntimeException | LinkageError e ) {
      LOG.error( "The VFS connections service couldn't be registered", e );
    }
  }

  /** Spring's destroy-method. */
  public void unregister() {
    if ( registration != null ) {
      registration.remove();
      registration = null;
    }
  }

  static String describe( java.util.List<VfsProvider> providers ) {
    return providers.stream().map( VfsProvider::type ).sorted().collect( Collectors.joining( ", " ) );
  }
}
