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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-377: a scheduled output uploads on close(), or is dropped by abort() when the run failed. */
public class SpooledOutputTest {

  private static CloudOutputTarget.SpooledOutput output( Path spool, AtomicInteger uploads, byte[][] uploaded ) throws IOException {
    return new CloudOutputTarget.SpooledOutput( Files.newOutputStream( spool ), spool, () -> {
      uploads.incrementAndGet();
      uploaded[ 0 ] = Files.readAllBytes( spool );
    } );
  }

  @Test
  public void closeUploadsOnceAndDropsTheTemporaryFile() throws Exception {
    Path spool = Files.createTempFile( "cloud-output-", ".csv" );
    AtomicInteger uploads = new AtomicInteger();
    byte[][] uploaded = new byte[ 1 ][];
    CloudOutputTarget.SpooledOutput out = output( spool, uploads, uploaded );
    out.write( "a,b\n".getBytes( StandardCharsets.UTF_8 ) );
    out.close();
    out.close();
    out.abort();
    assertEquals( 1, uploads.get() );
    assertArrayEquals( "a,b\n".getBytes( StandardCharsets.UTF_8 ), uploaded[ 0 ] );
    assertFalse( Files.exists( spool ) );
  }

  @Test
  public void abortUploadsNothingAndALaterCloseDoesNothing() throws Exception {
    Path spool = Files.createTempFile( "cloud-output-", ".pdf" );
    AtomicInteger uploads = new AtomicInteger();
    CloudOutputTarget.SpooledOutput out = output( spool, uploads, new byte[ 1 ][] );
    out.write( "half a report".getBytes( StandardCharsets.UTF_8 ) );
    out.abort();
    assertFalse( "the temporary file is gone", Files.exists( spool ) );
    out.close();
    assertEquals( "nothing uploaded", 0, uploads.get() );
  }

  @Test
  public void aFailedUploadFailsCloseAndStillDropsTheFile() throws Exception {
    Path spool = Files.createTempFile( "cloud-output-", ".csv" );
    CloudOutputTarget.SpooledOutput out = new CloudOutputTarget.SpooledOutput( Files.newOutputStream( spool ), spool, () -> {
      throw new IOException( "the store refused it" );
    } );
    try {
      out.close();
      fail();
    } catch ( IOException e ) {
      assertEquals( "the store refused it", e.getMessage() );
    }
    assertFalse( Files.exists( spool ) );
  }

  @Test
  public void thePlatformFindsAbortByReflection() throws Exception {
    // as the platform calls it: getClass().getMethod( "abort" ), on the stream open() answers
    Path spool = Files.createTempFile( "cloud-output-", ".csv" );
    AtomicInteger uploads = new AtomicInteger();
    Object out = output( spool, uploads, new byte[ 1 ][] );
    out.getClass().getMethod( "abort" ).invoke( out );
    assertFalse( Files.exists( spool ) );
    assertEquals( 0, uploads.get() );
    assertTrue( java.lang.reflect.Modifier.isPublic( out.getClass().getModifiers() ) );
  }
}
