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
package org.pentaho.platform.dataaccess.dataset.service;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.vfs.IVfsConnectionService;
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsConnectionSummary;
import org.pentaho.platform.api.vfs.VfsEntryInfo;
import org.pentaho.platform.api.vfs.VfsListing;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RemoteSource;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudPaths;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Datasets' files in Helix VFS connections (CWBA-393): listed, browsed and read through {@link IVfsConnectionService},
 * the same service other plugins use, published by the helix-cloud-storage plugin (CWBA-573). This class holds no store,
 * sharing or secret of its own. Without the service there are no VFS connections to choose, and a dataset that reads
 * from one fails with a clear reason; nothing else changes.
 *
 * <p><b>Who acts.</b> Browsing acts as the caller. A dataset's fetch checks that the caller may read the connection,
 * then reads as the dataset's <b>owner</b>, who must still be allowed to: a dataset whose owner lost access fails rather
 * than reading as someone else. The service reads roles on every call and writes the audit line.
 *
 * <p><b>Which connection.</b> A saved source names its connection by id ({@link RemoteSource#getConnectionId()}); the
 * name is what people see. A connection renamed since is still found, and another connection that took the name is not
 * used in its place. Sources saved before CWBA-393 have no id and are found by name.
 *
 * <p><b>What a user learns.</b> Nothing about connections they may not use: one that doesn't exist and one that isn't
 * shared with them get the same answer (CWBA-422). The real reason is logged for administrators.
 */
public class VfsDatasetFiles {

  private static final Log LOG = LogFactory.getLog( VfsDatasetFiles.class );
  /** The most files one listing returns, as datasets always had (a folder with more lists its first ones). */
  static final int MAX_ENTRIES = 10_000;

  private final Supplier<String> currentUser;
  private final Supplier<IVfsConnectionService> service;
  /** Whether the source's connection exists at all, whoever may use it: for the message only, never to decide access. */
  private final java.util.function.Predicate<RemoteSource> exists;
  private final Refusals refusals;

  /** Where a refusal decided here is audited; the service audits its own. */
  @FunctionalInterface
  public interface Refusals {
    void refused( String user, String id, String name, String op, String path, VfsConnectionException.Kind kind );
  }

  public VfsDatasetFiles( Supplier<String> currentUser, Supplier<IVfsConnectionService> service,
                          java.util.function.Predicate<RemoteSource> exists, Refusals refusals ) {
    this.currentUser = currentUser;
    this.service = service;
    this.exists = exists;
    this.refusals = refusals;
  }

  /** The service; null when there is none (the helix-cloud-storage plugin isn't installed or not started). */
  private IVfsConnectionService installed() {
    try {
      return service.get();
    } catch ( RuntimeException | LinkageError e ) {
      LOG.warn( "The VFS connections service couldn't be reached: " + e.getMessage() );
      return null;
    }
  }

  /** The service, for a use that got past {@link #connection}: which found it a moment ago. */
  private IVfsConnectionService svc() {
    IVfsConnectionService s = installed();
    if ( s == null ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote.connection", NO_SERVICE, null, null );
    }
    return s;
  }

  static final String NO_SERVICE = "VFS connections aren't available on this server: the cloud storage plugin (helix-cloud-storage) "
    + "isn't installed or isn't running";

  /** The VFS connections the caller may read, by name and type only; none without the service. */
  public List<RemoteFiles.Connection> usable() {
    IVfsConnectionService s = installed();
    if ( s == null ) {
      return List.of();
    }
    return s.usable( currentUser.get(), VfsAccess.READ ).stream().map( c -> new RemoteFiles.Connection( c.name(), c.type() ) )
      .collect( Collectors.toList() );
  }

  /** The name now of the connection with this id, when the caller may read it; empty otherwise, and without the service. */
  public Optional<String> currentName( String id ) {
    if ( id == null || id.isBlank() ) {
      return Optional.empty();
    }
    String caller = currentUser.get();
    IVfsConnectionService s = installed();
    if ( s == null ) {
      return Optional.empty();
    }
    return s.accessOf( caller, id ).contains( VfsAccess.READ )
      ? s.usable( caller, VfsAccess.READ ).stream().filter( c -> c.id().equals( id ) ).map( VfsConnectionSummary::name ).findFirst()
      : Optional.empty();
  }

  /** The connection of a source, by id when it has one, else by name, as the caller. */
  private VfsConnectionSummary connection( RemoteSource r, String op ) {
    String caller = currentUser.get();
    IVfsConnectionService s = installed();
    if ( s == null ) {
      // without the service no connection can be used: said as it is, naming no connection, and logged for administrators
      LOG.warn( "A dataset's VFS connection was asked for (" + op + ") but there is no VFS connections service: install or start "
        + "the helix-cloud-storage plugin" );
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote.connection", NO_SERVICE, null, null );
    }
    Optional<VfsConnectionSummary> found;
    if ( r.getConnectionId() != null && !r.getConnectionId().isBlank() ) {
      String id = r.getConnectionId();
      found = s.accessOf( caller, id ).contains( VfsAccess.READ )
        ? s.usable( caller, VfsAccess.READ ).stream().filter( c -> c.id().equals( id ) ).findFirst()
        : Optional.empty();
    } else {
      found = s.find( caller, r.getConnection() ).filter( c -> c.access().contains( VfsAccess.READ ) );
    }
    if ( found.isPresent() ) {
      return found.get();
    }
    // One answer whether it doesn't exist or isn't shared (CWBA-422). The audit line keeps the real reason for
    // administrators: FORBIDDEN when it exists, NOT_FOUND when it doesn't.
    refusals.refused( caller, r.getConnectionId(), r.getConnection(), op, r.getFolder(),
      exists.test( r ) ? VfsConnectionException.Kind.FORBIDDEN : VfsConnectionException.Kind.NOT_FOUND );
    throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.connection",
      org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( r.getConnection() ), null, null );
  }

  /** The owner may still read it: else the dataset stops, with a reason an administrator can act on. */
  private void requireOwner( VfsConnectionSummary c, RemoteSource r, String op, String owner, String datasetName ) {
    if ( owner == null || owner.isBlank() || owner.equals( currentUser.get() ) ) {
      return;
    }
    if ( !svc().accessOf( owner, c.id() ).contains( VfsAccess.READ ) ) {
      refusals.refused( owner, c.id(), c.name(), op, r.getFolder(), VfsConnectionException.Kind.FORBIDDEN );
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.connection", "The dataset "
        + ( datasetName == null ? "" : "\"" + datasetName + "\" " ) + "can't be fetched: its owner, " + owner
        + ", may no longer use the VFS connection \"" + c.name() + "\". An administrator can share it with them again, or give the "
        + "dataset to someone who may use it", null, null );
    }
  }

  private static String actor( String owner, String caller ) {
    return owner != null && !owner.isBlank() ? owner : caller;
  }

  private void requireSafeFolder( VfsConnectionSummary c, RemoteSource r, String op, String user ) {
    if ( CloudPaths.problem( r.getFolder() ) != null ) {
      refusals.refused( user, c.id(), c.name(), op, r.getFolder(), VfsConnectionException.Kind.INVALID_PATH );
    }
    requireSafeFolder( r.getFolder() );
  }

  static void requireSafeFolder( String folder ) {
    String p = CloudPaths.problem( folder );
    if ( p != null ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.folder", "The folder " + p, null, null );
    }
  }

  /**
   * One page of a folder. A bucket has no folders of its own, so one whose last file went is gone too: it lists as
   * empty. A missing bucket stays the failure it is.
   */
  private VfsListing page( String who, VfsConnectionSummary c, String folder, String token ) throws VfsConnectionException {
    try {
      return svc().list( who, c.id(), folder, null, 0, token );
    } catch ( VfsConnectionException e ) {
      if ( org.pentaho.platform.dataaccess.vfs.VfsMissing.isMissingFolder( e ) ) {
        return new VfsListing( List.of(), null );
      }
      throw e;
    }
  }

  /** The files under the folder matching the pattern, newest first, as the owner when there is one. */
  public List<RemoteFiles.Found> list( RemoteSource r, String owner, String datasetName ) {
    VfsConnectionSummary c = connection( r, "list" );
    requireOwner( c, r, "list", owner, datasetName );
    requireSafeFolder( c, r, "list", actor( owner, currentUser.get() ) );
    Pattern p = RemoteFiles.glob( r.getPattern() );
    String folder = r.getFolder() == null ? "" : CloudPaths.clean( r.getFolder() );
    String who = actor( owner, currentUser.get() );
    try {
      List<RemoteFiles.Found> out = new ArrayList<>();
      String token = null;
      do {
        VfsListing page = page( who, c, folder, token );
        for ( VfsEntryInfo e : page.entries() ) {
          if ( !e.folder() && p.matcher( e.name() ).matches() && out.size() < MAX_ENTRIES ) {
            out.add( new RemoteFiles.Found( e.name(), e.modified() == null ? Instant.EPOCH : e.modified(), e.size() ) );
          }
        }
        token = out.size() >= MAX_ENTRIES ? null : page.nextToken();
      } while ( token != null );
      out.sort( RemoteFiles.NEWEST );
      return out;
    } catch ( VfsConnectionException e ) {
      throw failed( "The folder couldn't be read", c, e );
    }
  }

  /** The subfolders of a folder, by name, as the caller (browsing). */
  public List<String> folders( RemoteSource r ) {
    VfsConnectionSummary c = connection( r, "list" );
    requireSafeFolder( c, r, "list", currentUser.get() );
    String folder = r.getFolder() == null ? "" : CloudPaths.clean( r.getFolder() );
    try {
      List<String> out = new ArrayList<>();
      String token = null;
      do {
        VfsListing page = page( currentUser.get(), c, folder, token );
        page.entries().stream().filter( VfsEntryInfo::folder ).forEach( e -> out.add( e.name() ) );
        token = out.size() >= MAX_ENTRIES ? null : page.nextToken();
      } while ( token != null );
      out.sort( String::compareTo );
      return out;
    } catch ( VfsConnectionException e ) {
      throw failed( "The folder couldn't be read", c, e );
    }
  }

  /** A file of the folder, as the owner when there is one. The caller closes it. */
  public InputStream open( RemoteSource r, String file, String owner, String datasetName ) throws IOException {
    VfsConnectionSummary c = connection( r, "read" );
    requireOwner( c, r, "read", owner, datasetName );
    requireSafeFolder( c, r, "read", actor( owner, currentUser.get() ) );
    String nameProblem = CloudPaths.nameProblem( file );
    if ( nameProblem != null ) {
      throw new IOException( "The file name " + nameProblem );
    }
    String folder = r.getFolder() == null ? "" : CloudPaths.clean( r.getFolder() );
    String path = folder.isEmpty() ? file : folder + "/" + file;
    try {
      return svc().read( actor( owner, currentUser.get() ), c.id(), path );
    } catch ( VfsConnectionException e ) {
      throw failed( "The file couldn't be read", c, e );
    }
  }

  /**
   * A failure as the dataset API answers it. The service's message never holds a secret but may name a bucket or a
   * host, which only people who may read the connection see; it goes to the log too.
   */
  private static DatasetApiException failed( String what, VfsConnectionSummary c, VfsConnectionException e ) {
    LOG.info( what + " in the VFS connection \"" + c.name() + "\" (" + e.getKind() + "): " + e.getMessage() );
    Code code = e.getKind() == VfsConnectionException.Kind.FORBIDDEN ? Code.FORBIDDEN : Code.SOURCE_FAILED;
    return new DatasetApiException( code, "source.file.remote", what + ": " + e.getMessage(), null, null );
  }
}
