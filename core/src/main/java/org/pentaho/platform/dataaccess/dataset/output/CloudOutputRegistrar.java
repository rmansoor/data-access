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
package org.pentaho.platform.dataaccess.dataset.output;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoObjectRegistration;
import org.pentaho.platform.dataaccess.dataset.service.CloudConnectionsService;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import java.util.function.Supplier;

/**
 * Publishes {@link CloudOutputTarget} in PentahoSystem (CWBA-377), only when the platform has the interface: on a
 * server whose platform predates it, loading the class would fail and take the whole plugin's Spring context with it,
 * so it is looked up by name and the target made reflectively.
 */
public class CloudOutputRegistrar {
  private static final Log LOG = LogFactory.getLog( CloudOutputRegistrar.class );
  static final String SPI = "org.pentaho.platform.api.scheduler2.ICloudOutputTarget";
  private final Supplier<DatasetService> service;
  private IPentahoObjectRegistration registration;

  public CloudOutputRegistrar( Supplier<DatasetService> service ) {
    this.service = service;
  }

  /** Spring's init-method. */
  public void register() {
    try {
      Class.forName( SPI, false, getClass().getClassLoader() );
    } catch ( ClassNotFoundException | LinkageError e ) {
      LOG.info( "This platform has no " + SPI + ": scheduled output to cloud connections is off" );
      return;
    }
    try {
      Class<?> spi = Class.forName( SPI, true, getClass().getClassLoader() );
      Supplier<CloudConnectionsService> cloud = () -> service.get().cloud();
      registration = PentahoSystem.registerObject( proxy( spi, new CloudOutputTarget( cloud ) ) );
      LOG.info( "Scheduled output to cloud connections is on (CWBA-377)" );
    } catch ( ReflectiveOperationException | RuntimeException | LinkageError e ) {
      LOG.error( "Scheduled output to cloud connections couldn't be turned on", e );
    }
  }

  /**
   * {@code target} behind the platform's interface: check answers the interface's own Check constant; the other
   * methods pass through, their exceptions unwrapped.
   */
  static Object proxy( Class<?> spi, CloudOutputTarget target ) {
    Class<?> checkType = null;
    for ( Class<?> inner : spi.getClasses() ) {
      if ( inner.isEnum() && "Check".equals( inner.getSimpleName() ) ) {
        checkType = inner;
      }
    }
    Class<?> checks = checkType;
    return java.lang.reflect.Proxy.newProxyInstance( spi.getClassLoader(), new Class<?>[] { spi }, ( p, m, args ) -> {
      switch ( m.getName() ) {
        case "check":
          return enumConstant( checks, target.check( (String) args[ 0 ], (String) args[ 1 ], (String) args[ 2 ] ) );
        case "describe":
          return target.describe( (String) args[ 0 ] );
        case "open":
          return target.open( (String) args[ 0 ], (String) args[ 1 ], (String) args[ 2 ], (String) args[ 3 ], (Boolean) args[ 4 ] );
        case "toString":
          return "CloudOutputTarget (data-access)";
        case "hashCode":
          return System.identityHashCode( p );
        case "equals":
          return p == args[ 0 ];
        default:
          throw new UnsupportedOperationException( m.getName() );
      }
    } );
  }

  @SuppressWarnings( { "unchecked", "rawtypes" } )
  private static Object enumConstant( Class<?> type, String name ) {
    return Enum.valueOf( (Class) type, name );
  }

  /** Spring's destroy-method. */
  public void unregister() {
    if ( registration != null ) {
      registration.remove();
      registration = null;
    }
  }
}
