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
 * Which datasets read from a VFS connection, and the names VFS connections can't take (CWBA-573): published to the
 * helix-cloud-storage plugin as {@link IVfsConnectionUsage}, which checks them before a delete, a rename or a new name
 * (CWBA-393, CWBA-489).
 */
public final class VfsConnectionUsageImpl implements IVfsConnectionUsage {
  private final Supplier<List<StoredDataset>> datasets;
  private final Supplier<List<String>> pdiConnectionNames;

  public VfsConnectionUsageImpl( Supplier<List<StoredDataset>> datasets ) {
    this( datasets, List::of );
  }

  /** @param pdiConnectionNames the server's PDI file connections, by name (empty when they can't be listed) */
  public VfsConnectionUsageImpl( Supplier<List<StoredDataset>> datasets, Supplier<List<String>> pdiConnectionNames ) {
    this.datasets = datasets;
    this.pdiConnectionNames = pdiConnectionNames;
  }

  /**
   * The names of the server's PDI (Kettle) file connections, as they are, case kept: datasets name a connection by name
   * alone, so a VFS connection with one of these names would stand for two connections. The plugin compares them
   * ignoring case ("Sales" takes "sales" too).
   *
   * <p>Only new names are refused that way. A VFS connection that already has the name of a PDI connection is kept as
   * it is: nothing in data-access deletes or renames it (the plugin keeps it and warns), and datasets keep finding it by
   * its id ({@code DatasetService} decides a source's kind by the VFS connections first).
   *
   * <p>No {@code @Override}: the method is new in the platform's interface (a default answering none), so this builds on
   * a platform without it too.
   */
  public List<String> reservedNames() {
    List<String> names = pdiConnectionNames.get();
    return names == null ? List.of() : names.stream().filter( java.util.Objects::nonNull ).toList();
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
