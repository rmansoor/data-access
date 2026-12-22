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

import org.pentaho.platform.api.vfs.IVfsConnectionUsage;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.service.StoredDataset;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Which datasets read from a VFS connection (CWBA-573): published to other plugins as {@link IVfsConnectionUsage}, and
 * what {@link VfsConnectionAdmin} checks before a delete or a rename (CWBA-393, CWBA-489).
 */
public final class VfsConnectionUsageImpl implements IVfsConnectionUsage {
  private final Supplier<List<StoredDataset>> datasets;

  public VfsConnectionUsageImpl( Supplier<List<StoredDataset>> datasets ) {
    this.datasets = datasets;
  }

  /**
   * The datasets that keep the connection's id, and those saved before ids were kept (no id, not a PDI connection)
   * that name it, ignoring case, as they are resolved. A dataset that keeps another connection's id doesn't read from
   * this one, whatever name it shows.
   */
  @Override
  public List<VfsConnectionUse> uses( String connectionId, String connectionName ) {
    List<VfsConnectionUse> out = new ArrayList<>();
    for ( StoredDataset s : datasets.get() ) {
      DatasetDefinition d = s.getDefinition();
      DatasetDefinition.RemoteSource r = d == null || d.getSource() == null || d.getSource().getFile() == null ? null
        : d.getSource().getFile().getRemote();
      if ( r == null || r.getConnection() == null || r.getConnection().isBlank()
        || DatasetDefinition.RemoteSource.KIND_PDI.equals( r.getConnectionKind() ) ) {
        continue;
      }
      boolean hasId = r.getConnectionId() != null && !r.getConnectionId().isBlank();
      if ( hasId ? r.getConnectionId().equals( connectionId )
        : connectionName != null && r.getConnection().trim().equalsIgnoreCase( connectionName ) ) {
        out.add( new VfsConnectionUse( d.getId(), d.getName(), d.getOwner(), hasId ) );
      }
    }
    return out;
  }
}
