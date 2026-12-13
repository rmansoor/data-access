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

import org.pentaho.platform.dataaccess.dataset.service.CloudConnectionsService;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudFiles;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * The platform's hook for scheduled output to a cloud connection (CWBA-377), on the datasets' cloud connections. Every
 * call checks as the given user, reading their roles then, so a revoked share fails the next run. The output is
 * spooled to a temporary file and uploaded when the stream closes, with a conditional create unless overwriting; a
 * failed close is a failed run, and nothing is written anywhere else. The temporary file goes either way.
 * <p>
 * It has the platform's {@code ICloudOutputTarget} methods but doesn't name the interface, so data-access builds
 * against any platform; {@link CloudOutputRegistrar} publishes it behind that interface where the platform has it.
 */
public class CloudOutputTarget {
  private final Supplier<CloudConnectionsService> cloud;

  public CloudOutputTarget( Supplier<CloudConnectionsService> cloud ) {
    this.cloud = cloud;
  }

  /** The name of the platform's {@code Check} constant: OK, NO_CONNECTION, OUTPUT_NOT_ALLOWED, NOT_SHARED, BAD_PATH. */
  public String check( String connectionId, String folder, String user ) {
    return cloud.get().checkOutput( connectionId, folder, user ).name();
  }

  public String describe( String connectionId ) {
    return cloud.get().describeOutput( connectionId );
  }

  public OutputStream open( String connectionId, String objectKey, String user, String scheduleName, boolean overwrite ) throws IOException {
    CloudConnectionsService service = cloud.get();
    if ( !overwrite && service.outputExists( connectionId, objectKey, user ) ) {
      throw new FileAlreadyExistsException( objectKey, null, "A file named " + objectKey.substring( objectKey.lastIndexOf( '/' ) + 1 )
        + " is already there; it isn't replaced unless overwriting is on" );
    }
    String name = objectKey.substring( objectKey.lastIndexOf( '/' ) + 1 );
    Path spool = Files.createTempFile( "cloud-output-", name.contains( "." ) ? name.substring( name.lastIndexOf( '.' ) ) : ".out" );
    return new FilterOutputStream( Files.newOutputStream( spool ) ) {
      private boolean closed;

      @Override
      public void write( byte[] b, int off, int len ) throws IOException {
        out.write( b, off, len );
      }

      @Override
      public void close() throws IOException {
        if ( closed ) {
          return;
        }
        closed = true;
        try {
          super.close();
          service.writeOutput( connectionId, objectKey, user, scheduleName, spool, overwrite );
        } catch ( CloudFiles.AlreadyExists e ) {
          throw new FileAlreadyExistsException( objectKey, null, e.getMessage() );
        } finally {
          Files.deleteIfExists( spool );
        }
      }
    };
  }
}
