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

package org.pentaho.platform.dataaccess.dataset.migration;

import org.pentaho.metadata.model.Domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The server's Data Source Wizard sources, as the upgrade reads them (CWBA-64), and where it keeps a copy
 * of each original. Reading never changes a source.
 */
public interface WizardSources {

  /** Every metadata domain id the caller can see (wizard sources among them). */
  List<String> domainIds();

  /** The domain, or null when there is none with this id. */
  Domain domain( String domainId );

  /** The domain's XMI, as stored. */
  String xmi( String domainId, Domain domain );

  /** The Mondrian schema of a catalog, or null when there is no such catalog. */
  String mondrianSchema( String catalogName );

  /** Keeps a copy of a source's original files (a zip) with the dataset it was upgraded to. */
  void keepOriginal( String datasetId, byte[] zip );

  /** The copy kept with a dataset, if any. */
  Optional<byte[]> original( String datasetId );

  /** In memory, for tests. */
  final class InMemory implements WizardSources {
    private final Map<String, Domain> domains = new LinkedHashMap<>();
    private final Map<String, String> xmis = new LinkedHashMap<>();
    private final Map<String, String> schemas = new LinkedHashMap<>();
    private final Map<String, byte[]> originals = new LinkedHashMap<>();
    private RuntimeException failKeep;

    public InMemory add( String domainId, Domain domain, String xmi ) {
      domains.put( domainId, domain );
      xmis.put( domainId, xmi );
      return this;
    }

    public InMemory addSchema( String catalogName, String schema ) {
      schemas.put( catalogName, schema );
      return this;
    }

    /** Makes the next keepOriginal fail, as a repository error would. */
    public void failNextKeep( RuntimeException e ) {
      failKeep = e;
    }

    @Override
    public List<String> domainIds() {
      return List.copyOf( domains.keySet() );
    }

    @Override
    public Domain domain( String domainId ) {
      return domains.get( domainId );
    }

    @Override
    public String xmi( String domainId, Domain domain ) {
      return xmis.get( domainId );
    }

    @Override
    public String mondrianSchema( String catalogName ) {
      return schemas.get( catalogName );
    }

    @Override
    public void keepOriginal( String datasetId, byte[] zip ) {
      if ( failKeep != null ) {
        RuntimeException e = failKeep;
        failKeep = null;
        throw e;
      }
      originals.put( datasetId, zip.clone() );
    }

    @Override
    public Optional<byte[]> original( String datasetId ) {
      return Optional.ofNullable( originals.get( datasetId ) );
    }
  }
}
