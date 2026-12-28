/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.connector;

import java.io.InputStream;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorException.Reason;
import org.pentaho.helix.connector.spi.ConnectorFiles;
import org.pentaho.platform.api.vfs.IVfsConnectionService;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsEntryInfo;
import org.pentaho.platform.api.vfs.VfsListing;

/**
 * A connector connection's files (CWBA-652): the one VFS connection its {@code vfs-connection} setting names, as one
 * user (the caller, or a schedule's owner for a scheduled run), through {@link IVfsConnectionService}. Both are fixed
 * when the session opens; the connector can't name another connection or user. The service checks READ or WRITE on
 * every call. Every path goes through {@link ConnectorFiles#checkedPath} first. Messages name the path and the
 * connection, never the service's own message (which may name the bucket's address) or a credential.
 */
final class VfsConnectorFiles implements ConnectorFiles {

  static final int MAX_LIST = 10_000;

  private final IVfsConnectionService service;
  private final String user;
  private final String connectionId;
  private final String connectionName;

  VfsConnectorFiles( IVfsConnectionService service, String user, String connectionId, String connectionName ) {
    this.service = Objects.requireNonNull( service, "service" );
    this.user = Objects.requireNonNull( user, "user" );
    this.connectionId = Objects.requireNonNull( connectionId, "connectionId" );
    this.connectionName = connectionName == null ? connectionId : connectionName;
  }

  @Override
  public Listing list( String folder, String glob, int limit, String pageToken ) {
    String f = ConnectorFiles.checkedPath( folder == null ? "" : folder, true );
    if ( limit < 1 || limit > MAX_LIST ) {
      throw new ConnectorException( Reason.CONFIG, "A listing takes from 1 to " + MAX_LIST + " entries" );
    }
    if ( glob != null && ( glob.length() > 200 || glob.contains( "/" ) || glob.contains( "\\" )
      || glob.chars().anyMatch( Character::isISOControl ) ) ) {
      throw new ConnectorException( Reason.CONFIG, "A file name pattern is a name with * and ?, no / or \\" );
    }
    try {
      VfsListing l = service.list( user, connectionId, f, glob, limit, pageToken );
      return new Listing( l.entries().stream().map( VfsConnectorFiles::entry ).toList(), l.nextToken() );
    } catch ( VfsConnectionException e ) {
      throw failed( e, f.isEmpty() ? "its root folder" : "the folder " + f );
    }
  }

  @Override
  public Optional<Entry> stat( String path ) {
    String p = ConnectorFiles.checkedPath( path, true );
    try {
      VfsEntryInfo i = service.stat( user, connectionId, p );
      return i == null ? Optional.empty() : Optional.of( entry( i ) );
    } catch ( VfsConnectionException e ) {
      if ( e.getKind() == VfsConnectionException.Kind.NOT_FOUND ) {
        return Optional.empty();
      }
      throw failed( e, p );
    }
  }

  @Override
  public InputStream read( String path ) {
    String p = ConnectorFiles.checkedPath( path, false );
    try {
      return service.read( user, connectionId, p );
    } catch ( VfsConnectionException e ) {
      throw failed( e, p );
    }
  }

  @Override
  public Entry write( String path, InputStream content, long length, boolean overwrite ) {
    String p = ConnectorFiles.checkedPath( path, false );
    try {
      return entry( service.write( user, connectionId, p, content, length, "application/octet-stream", overwrite ) );
    } catch ( VfsConnectionException e ) {
      throw failed( e, p );
    }
  }

  @Override
  public void delete( String path ) {
    String p = ConnectorFiles.checkedPath( path, false );
    Optional<Entry> there = stat( p );
    if ( there.isEmpty() ) {
      throw new ConnectorException( Reason.NOT_FOUND, "There is no " + p + " in " + describe() );
    }
    if ( there.get().folder() ) {
      throw new ConnectorException( Reason.CONFIG, p + " is a folder; only files are deleted" );
    }
    try {
      service.delete( user, connectionId, p );
    } catch ( VfsConnectionException e ) {
      throw failed( e, p );
    }
  }

  @Override
  public String describe() {
    return "the VFS connection \"" + connectionName + "\"";
  }

  private static Entry entry( VfsEntryInfo i ) {
    return new Entry( i.path(), i.folder(), i.folder() ? -1 : i.size(), i.modified() );
  }

  /** The service's failure as the connector sees it: a reason, the path and the connection, nothing else. */
  private ConnectorException failed( VfsConnectionException e, String what ) {
    VfsConnectionException.Kind k = e.getKind() == null ? VfsConnectionException.Kind.UNAVAILABLE : e.getKind();
    String in = " in " + describe();
    return switch ( k ) {
      case NOT_FOUND -> new ConnectorException( Reason.NOT_FOUND, "There is no " + what + in );
      case FORBIDDEN -> new ConnectorException( Reason.AUTH, describe() + " isn't shared with you for this" );
      case STORAGE_DENIED -> new ConnectorException( Reason.AUTH, "The storage refused " + what + in );
      case ALREADY_EXISTS -> new ConnectorException( Reason.CONFIG, what + " is there already" + in );
      case INVALID_PATH -> new ConnectorException( Reason.CONFIG, what + " isn't a valid path" + in );
      case NOT_EMPTY -> new ConnectorException( Reason.CONFIG, what + " isn't empty" + in );
      case UNSUPPORTED -> new ConnectorException( Reason.UNSUPPORTED, describe() + " can't do that" );
      case SECRETS_UNREADABLE -> new ConnectorException( Reason.CONFIG, describe() + "'s credentials can't be read on "
        + "this server; an administrator must enter them again" );
      default -> new ConnectorException( Reason.UNREACHABLE, "The storage of " + describe() + " can't be reached" );
    };
  }

  /** For tests: what the files are bound to. */
  List<String> boundTo() {
    return List.of( user, connectionId );
  }
}
