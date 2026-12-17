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

import java.io.IOException;

/**
 * What a scheduled run's output write answers (CWBA-377). These were part of the former {@code CloudFiles}, which went
 * with the vendor SDK stores in CWBA-393; scheduled output keeps exactly the same behaviour and messages.
 */
public final class CloudOutput {

  private CloudOutput() {
  }

  /** A file written: its key under the connection's root and its size. */
  public static final class Written {
    public final String key;
    public final long size;

    public Written( String key, long size ) {
      this.key = key;
      this.size = size;
    }
  }

  /** A write refused because a file of that name is there and overwriting wasn't asked for. */
  public static final class AlreadyExists extends IOException {
    private static final long serialVersionUID = 1L;

    public AlreadyExists( String key ) {
      super( "A file named " + key.substring( key.lastIndexOf( '/' ) + 1 ) + " is already there; it isn't replaced unless overwriting is on" );
    }
  }
}
