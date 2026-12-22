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

package org.pentaho.platform.dataaccess.dataset.source;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * At start, copies the key for stored secrets from {@code system/data-access/secrets.key}, inside the plugin's own folder,
 * to {@code system/helix-data/secrets.key} (CWBA-755), when there is none there yet. Never deletes or replaces a key; see
 * {@link CloudSecrets}. Done at start as well as on first use, so a key nobody used between two upgrades isn't lost.
 */
public class SecretKeyMove {
  private static final Log LOG = LogFactory.getLog( SecretKeyMove.class );

  private final Supplier<Path> from;
  private final Supplier<Path> to;

  /** For Spring: the platform's places. */
  public SecretKeyMove() {
    this( SourceAdapters::oldSecretKeyFile, SourceAdapters::secretKeyFile );
  }

  public SecretKeyMove( Supplier<Path> from, Supplier<Path> to ) {
    this.from = from;
    this.to = to;
  }

  /** Spring's init-method; never stops the plugin from starting. */
  public void start() {
    try {
      CloudSecrets.copyOldKey( from.get(), to.get() );
    } catch ( RuntimeException | LinkageError e ) {
      LOG.warn( "The key for stored secrets couldn't be copied to its new place at start; it is tried again on first use", e );
    }
  }
}
