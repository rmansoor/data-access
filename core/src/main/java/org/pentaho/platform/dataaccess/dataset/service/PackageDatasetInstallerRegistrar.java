/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoObjectRegistration;
import org.pentaho.platform.engine.core.system.PentahoSystem;

/**
 * Publishes {@link PackageDatasetInstaller} in PentahoSystem (CWBA-1126), so the platform's samples importer installs the
 * samples packages' datasets through this plugin. Only on a platform that has the interface: this class names neither it
 * nor the installer in its signatures, so on an older platform the plugin's Spring context still loads, and the packages'
 * datasets wait.
 */
public class PackageDatasetInstallerRegistrar {
  private static final Log LOG = LogFactory.getLog( PackageDatasetInstallerRegistrar.class );
  static final String SPI = "com.crosswalkdata.helix.samples.SampleDatasetInstaller";
  private final Supplier<DatasetService> service;
  private IPentahoObjectRegistration registration;

  public PackageDatasetInstallerRegistrar( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /** Spring's init-method. */
  public void register() {
    try {
      Class.forName( SPI, false, getClass().getClassLoader() );
    } catch ( ClassNotFoundException | LinkageError e ) {
      LOG.info( "This platform has no " + SPI + ": the samples packages' datasets aren't installed by this plugin" );
      return;
    }
    try {
      registration = Publish.installer( service );
      LOG.info( "The samples packages' datasets are installed through this plugin (CWBA-1126)" );
    } catch ( RuntimeException | LinkageError e ) {
      LOG.error( "The samples packages' dataset installer couldn't be registered", e );
    }
  }

  /** Spring's destroy-method. */
  public void unregister() {
    if ( registration != null ) {
      registration.remove();
      registration = null;
    }
  }

  /** Loaded only once the platform is known to have the interface. */
  static final class Publish {
    private Publish() {
    }

    static IPentahoObjectRegistration installer( Supplier<DatasetService> service ) {
      return PentahoSystem.registerObject( new PackageDatasetInstaller( service ),
        com.crosswalkdata.helix.samples.SampleDatasetInstaller.class );
    }
  }
}
