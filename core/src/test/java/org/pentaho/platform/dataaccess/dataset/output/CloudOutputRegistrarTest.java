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

import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** CWBA-377: the target behind an interface shaped like the platform's ICloudOutputTarget, through the proxy. */
public class CloudOutputRegistrarTest {
  /** The platform interface's shape (the real one lives in pentaho-platform's api module). */
  public interface Spi {
    enum Check { OK, NO_CONNECTION, OUTPUT_NOT_ALLOWED, NOT_SHARED, BAD_PATH }

    Check check( String connectionId, String folder, String user );

    String describe( String connectionId );

    OutputStream open( String connectionId, String objectKey, String user, String scheduleName, boolean overwrite ) throws IOException;
  }

  @Test
  public void theProxyAnswersThePlatformsTypes() throws Exception {
    OutputStream stream = OutputStream.nullOutputStream();
    CloudOutputTarget target = new CloudOutputTarget( () -> null ) {
      @Override
      public String check( String id, String folder, String user ) {
        return "../x".equals( folder ) ? "BAD_PATH" : "OK";
      }

      @Override
      public String describe( String id ) {
        return "Reports bucket";
      }

      @Override
      public OutputStream open( String id, String key, String user, String schedule, boolean overwrite ) throws IOException {
        if ( !overwrite ) {
          throw new java.nio.file.FileAlreadyExistsException( key );
        }
        return stream;
      }
    };
    Spi spi = (Spi) CloudOutputRegistrar.proxy( Spi.class, target );
    assertSame( Spi.Check.OK, spi.check( "c1", "reports", "pat" ) );
    assertSame( Spi.Check.BAD_PATH, spi.check( "c1", "../x", "pat" ) );
    assertEquals( "Reports bucket", spi.describe( "c1" ) );
    assertSame( stream, spi.open( "c1", "r.pdf", "pat", "Daily", true ) );
    // a checked exception the interface declares comes through as itself
    try {
      spi.open( "c1", "r.pdf", "pat", "Daily", false );
    } catch ( java.nio.file.FileAlreadyExistsException e ) {
      assertEquals( "r.pdf", e.getFile() );
    }
    assertTrue( spi.toString().contains( "data-access" ) );
  }
}
