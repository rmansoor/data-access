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
package org.pentaho.platform.dataaccess.connector;

import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoObjectRegistration;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;
import org.pentaho.platform.engine.core.system.PentahoSystem;

/**
 * Publishes {@link ConnectorRowTarget} in PentahoSystem (CWBA-729), so that schedules can write a report's rows to a
 * connector table. Only on a platform that has the interface: this class names neither it nor the target in its
 * signatures, so on an older platform the plugin's Spring context still loads, and the feature stays off.
 */
public class ConnectorRowTargetRegistrar {
  private static final Log LOG = LogFactory.getLog( ConnectorRowTargetRegistrar.class );
  static final String SPI = "org.pentaho.platform.api.scheduler2.IConnectorRowTarget";
  private final Supplier<DatasetService> service;
  private IPentahoObjectRegistration registration;

  public ConnectorRowTargetRegistrar( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /** Spring's init-method. */
  public void register() {
    try {
      Class.forName( SPI, false, getClass().getClassLoader() );
    } catch ( ClassNotFoundException | LinkageError e ) {
      LOG.info( "This platform has no " + SPI + ": scheduled report rows to connector tables are off" );
      return;
    }
    try {
      registration = Publish.target( service );
      LOG.info( "Scheduled report rows to connector tables are on (CWBA-729)" );
    } catch ( RuntimeException | LinkageError e ) {
      LOG.error( "Scheduled report rows to connector tables couldn't be turned on", e );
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

    static IPentahoObjectRegistration target( Supplier<DatasetService> service ) {
      return PentahoSystem.registerObject( new ConnectorRowTarget( () -> service.get().nativeConnections() ),
        org.pentaho.platform.api.scheduler2.IConnectorRowTarget.class );
    }
  }
}
