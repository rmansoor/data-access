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
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsConnectionSummary;
import org.pentaho.platform.api.vfs.VfsEntryInfo;
import org.pentaho.platform.api.vfs.VfsListing;
import org.pentaho.platform.api.vfs.VfsOutputCheck;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;
import org.pentaho.platform.dataaccess.dataset.output.CloudOutput;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudPaths;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionRecord;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionServiceImpl;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionStore;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What datasets and scheduled output still call (CWBA-367, CWBA-376, CWBA-377), now answered by the VFS connections
 * service (CWBA-392): an adapter that keeps their methods and messages and has no storage, sharing or secrets of its
 * own. Moving those callers onto {@code IVfsConnectionService} directly, and deleting this class, is CWBA-393.
 *
 * <p>A dataset's fetch acts as the dataset's <b>owner</b>, after the caller has been checked too: a dataset whose owner
 * lost access fails rather than reading as someone else. Administering connections is {@code VfsConnectionAdmin}.
 */
public class CloudConnectionsService {

  private static final Log LOG = LogFactory.getLog( CloudConnectionsService.class );
  /** The most entries one listing returns, as before (a folder with more lists its first ones). */
  private static final int MAX_ENTRIES = 10_000;

  private final Supplier<String> currentUser;
  private final VfsConnectionStore store;
  private final VfsConnectionServiceImpl vfs;
  private final Supplier<Boolean> canAdminister;

  public CloudConnectionsService( Supplier<String> currentUser, VfsConnectionStore store, VfsConnectionServiceImpl vfs,
                                  Supplier<Boolean> canAdminister ) {
    this.currentUser = currentUser;
    this.store = store;
    this.vfs = vfs;
    this.canAdminister = canAdminister;
  }

  // ------------------------------------------------------------------------------------------------
  // Datasets

  /** Whether the named connection is one of these (rather than one of PDI's). */
  public boolean isCloud( String name ) {
    return name != null && store.named( name ).isPresent();
  }

  /** The connections the caller may read, by name and type only. */
  public List<RemoteFiles.Connection> usable() {
    return vfs.usable( currentUser.get(), VfsAccess.READ ).stream().map( c -> new RemoteFiles.Connection( c.name(), c.type() ) )
      .collect( Collectors.toList() );
  }

  /**
   * The named connection for reading as {@code owner} (a dataset's owner; null for the caller), when the caller may read
   * it and, for a dataset, when its owner still may too.
   */
  private VfsConnectionSummary readable( String name, String owner, String datasetName ) {
    String caller = currentUser.get();
    // the same answer whether it doesn't exist or isn't shared (CWBA-422)
    VfsConnectionRecord c = store.named( name ).orElse( null );
    if ( c == null || !vfs.accessOf( caller, c.getId() ).contains( VfsAccess.READ ) ) {
      LOG.info( "VFS connection \"" + org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.forLog( name ) + "\" refused for "
        + caller + ": " + ( c == null ? "there is no such connection" : "it isn't shared with them" ) );
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.connection", org.pentaho.platform.dataaccess.vfs.ConnectionRefusal
        .named( name ), null, null );
    }
    if ( owner != null && !owner.isBlank() && !owner.equals( caller ) && !vfs.accessOf( owner, c.getId() ).contains( VfsAccess.READ ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.connection", "The dataset "
        + ( datasetName == null ? "" : "\"" + datasetName + "\" " ) + "can't be fetched: its owner, " + owner
        + ", may no longer use the VFS connection \"" + name + "\". An administrator can share it with them again, or give the "
        + "dataset to someone who may use it", null, null );
    }
    return new VfsConnectionSummary( c.getId(), c.getName(), c.getType(), java.util.Set.of( VfsAccess.READ ) );
  }

  private String actor( String owner ) {
    return owner != null && !owner.isBlank() ? owner : currentUser.get();
  }

  /** Lists files under the root, after the access and path checks. */
  public List<RemoteFiles.Found> list( String name, String folder, String pattern, String owner, String datasetName ) {
    VfsConnectionSummary c = readable( name, owner, datasetName );
    requireSafeFolder( folder );
    Pattern p = RemoteFiles.glob( pattern );
    try {
      List<RemoteFiles.Found> out = new ArrayList<>();
      String token = null;
      do {
        VfsListing page = vfs.list( actor( owner ), c.id(), folder == null ? "" : folder, null, 0, token );
        for ( VfsEntryInfo e : page.entries() ) {
          if ( !e.folder() && p.matcher( e.name() ).matches() && out.size() < MAX_ENTRIES ) {
            out.add( new RemoteFiles.Found( e.name(), e.modified() == null ? java.time.Instant.EPOCH : e.modified(), e.size() ) );
          }
        }
        token = out.size() >= MAX_ENTRIES ? null : page.nextToken();
      } while ( token != null );
      out.sort( RemoteFiles.NEWEST );
      return out;
    } catch ( VfsConnectionException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", "The folder couldn't be read: " + e.getMessage(), null, null );
    }
  }

  public List<String> folders( String name, String folder ) {
    VfsConnectionSummary c = readable( name, null, null );
    requireSafeFolder( folder );
    try {
      List<String> out = new ArrayList<>();
      String token = null;
      do {
        VfsListing page = vfs.list( currentUser.get(), c.id(), folder == null ? "" : folder, null, 0, token );
        page.entries().stream().filter( VfsEntryInfo::folder ).forEach( e -> out.add( e.name() ) );
        token = out.size() >= MAX_ENTRIES ? null : page.nextToken();
      } while ( token != null );
      out.sort( String::compareTo );
      return out;
    } catch ( VfsConnectionException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", "The folder couldn't be read: " + e.getMessage(), null, null );
    }
  }

  public InputStream open( String name, String folder, String file, String owner, String datasetName ) throws IOException {
    VfsConnectionSummary c = readable( name, owner, datasetName );
    requireSafeFolder( folder );
    String nameProblem = CloudPaths.nameProblem( file );
    if ( nameProblem != null ) {
      throw new IOException( "The file name " + nameProblem );
    }
    String f = folder == null || folder.isEmpty() ? file : CloudPaths.clean( folder ) + "/" + file;
    try {
      return vfs.read( actor( owner ), c.id(), f );
    } catch ( VfsConnectionException e ) {
      throw new IOException( e.getMessage() );
    }
  }

  /** The datasets that read from the named connection are found by the administrators' API; kept for callers of the old class. */
  static void requireSafeFolder( String folder ) {
    String p = CloudPaths.problem( folder );
    if ( p != null ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.folder", "The folder " + p, null, null );
    }
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-377: scheduled output

  /** Why output can't go to a folder of a connection for a user (the platform's ICloudOutputTarget.Check names). */
  public enum OutputCheck { OK, NO_CONNECTION, OUTPUT_NOT_ALLOWED, NOT_SHARED, BAD_PATH }

  /** A connection a user may send scheduled output to: what the schedule dialog shows (never a secret). */
  public static final class OutputTarget {
    public final String id;
    public final String name;
    public final String type;
    public final String bucket;
    public final String prefix;

    OutputTarget( VfsConnectionRecord c ) {
      id = c.getId();
      name = c.getName();
      type = c.getType();
      bucket = c.getContainer();
      prefix = c.getPrefix();
    }
  }

  /** The caller, or another user when an administrator schedules as them (CWBA-373). */
  private String ownerFor( String owner ) {
    String caller = currentUser.get();
    if ( owner == null || owner.isBlank() || owner.equals( caller ) ) {
      return caller;
    }
    if ( !canAdminister.get() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may choose output for another user" );
    }
    return owner;
  }

  /** The connections {@code owner} (the caller unless an administrator asks for someone else) may send output to. */
  public List<OutputTarget> outputTargets( String owner ) {
    String who = ownerFor( owner );
    return vfs.usable( who, VfsAccess.SCHEDULED_OUTPUT ).stream().map( s -> store.byId( s.id() ) ).filter( Optional::isPresent )
      .map( o -> new OutputTarget( o.get() ) ).collect( Collectors.toList() );
  }

  /** The subfolders of a folder of an output target, for the schedule dialog; the same rights as {@link #outputTargets}. */
  public List<String> outputFolders( String id, String folder, String owner ) {
    String who = ownerFor( owner );
    String f = folder == null ? "" : folder;
    OutputCheck check = checkOutputAudited( id, f, who, "output-folders" );
    if ( check != OutputCheck.OK ) {
      Code code = check == OutputCheck.BAD_PATH ? Code.INVALID_REQUEST : Code.FORBIDDEN;
      throw new DatasetApiException( code, check == OutputCheck.BAD_PATH ? "folder" : "id", outputMessage( check, id, who ), null, null );
    }
    try {
      return vfs.outputFolders( who, id, f );
    } catch ( VfsConnectionException e ) {
      if ( isMissingFolder( e ) ) {
        // the first run creates it, so the schedule dialog can still offer it
        throw new DatasetApiException( Code.NOT_FOUND, "folder", "There is no folder \"" + f + "\" yet: the first run creates it", null,
          null );
      }
      throw new DatasetApiException( Code.SOURCE_FAILED, "folder", "The folder couldn't be read: " + e.getMessage(), null, null );
    }
  }

  /**
   * Whether listing failed only because the folder isn't there yet. The storage library reports a missing bucket or
   * container as not found too, with its own words; a run can't create those, so they stay a failure (422), as does
   * a connection deleted since the check. Only the library's words for a missing folder count: "There is no folder …"
   * (S3, Azure, GCS when the folder has nothing in it) and "There is nothing at …" (the store's own 404).
   */
  static boolean isMissingFolder( VfsConnectionException e ) {
    if ( e.getKind() != VfsConnectionException.Kind.NOT_FOUND || e.getMessage() == null ) {
      return false;
    }
    return e.getMessage().startsWith( "There is no folder " ) || e.getMessage().startsWith( "There is nothing at " );
  }

  /** Whether {@code user} may write output under {@code folder} of connection {@code id}, their roles read now. */
  public OutputCheck checkOutput( String id, String folder, String user ) {
    return answered( rawCheck( id, folder, user ) );
  }

  private OutputCheck rawCheck( String id, String folder, String user ) {
    return OutputCheck.valueOf( vfs.checkOutput( user, id, folder ).name() );
  }

  /**
   * What a check answers: a connection that doesn't exist is answered as one that isn't shared (CWBA-422), so an id
   * can't be probed. The real reason goes to the audit line ({@link #checkOutputAudited}).
   */
  private static OutputCheck answered( OutputCheck raw ) {
    return raw == OutputCheck.NO_CONNECTION ? OutputCheck.NOT_SHARED : raw;
  }

  /** {@link #checkOutput}, for a use that ends when it is refused: the refusal writes its audit line here. */
  public OutputCheck checkOutputAudited( String id, String folder, String user, String op ) {
    OutputCheck raw = rawCheck( id, folder, user );
    if ( raw != OutputCheck.OK ) {
      // the audit keeps the real reason: NOT_FOUND for a connection that doesn't exist
      vfs.refused( user, id, null, op, folder, raw == OutputCheck.BAD_PATH ? VfsConnectionException.Kind.INVALID_PATH
        : raw == OutputCheck.NO_CONNECTION ? VfsConnectionException.Kind.NOT_FOUND : VfsConnectionException.Kind.FORBIDDEN );
    }
    return answered( raw );
  }

  /** A check's reason in words, for the run's history and the schedule dialog. */
  public String outputMessage( OutputCheck check, String id, String user ) {
    String name = describeOutput( id );
    String which = name == null ? "The VFS connection" : "The VFS connection \"" + name + "\"";
    switch ( check ) {
      case NO_CONNECTION:
        return org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.forOutput( user );
      case OUTPUT_NOT_ALLOWED:
        return which + " doesn't allow scheduled output for " + user + "; an administrator allows it (Administration › VFS connections)";
      case NOT_SHARED:
        return org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.forOutput( user );
      case BAD_PATH:
        return "The output folder isn't under the connection's root folder";
      default:
        return "OK";
    }
  }

  /**
   * A connection's name, or null; never a secret. Only for someone who may use it (the caller; in a run, the schedule's
   * owner): to anyone else an id names nothing, whether or not it exists (CWBA-422), since the platform puts this name
   * in its messages.
   */
  public String describeOutput( String id ) {
    String who = currentUser.get();
    if ( id == null || who == null || who.isBlank() || vfs.accessOf( who, id ).isEmpty() ) {
      return null;
    }
    return store.byId( id ).map( VfsConnectionRecord::getName ).orElse( null );
  }

  /** Whether an output object is already there (for a no-overwrite run, before it renders). */
  public boolean outputExists( String id, String objectKey, String user ) throws IOException {
    String key = requireKey( objectKey );
    try {
      return vfs.outputExists( user, id, key );
    } catch ( VfsConnectionException e ) {
      throw new IOException( refusalMessage( e, id, key, user ) );
    }
  }

  /**
   * Writes a run's output (CWBA-377) as {@code <root>/<objectKey>} as {@code user}, the schedule's owner, who is checked
   * again now; refuses to replace an object unless {@code overwrite} ({@link CloudOutput.AlreadyExists}). Each write is
   * audited by the service.
   */
  public CloudOutput.Written writeOutput( String id, String objectKey, String user, String schedule, Path file, boolean overwrite )
    throws IOException {
    String key = requireKey( objectKey );
    long size = Files.size( file );
    try ( InputStream in = Files.newInputStream( file ) ) {
      vfs.writeOutput( user, id, key, in, size, contentType( key.substring( key.lastIndexOf( '/' ) + 1 ) ), overwrite, schedule );
      return new CloudOutput.Written( key, size );
    } catch ( VfsConnectionException e ) {
      if ( e.getKind() == VfsConnectionException.Kind.ALREADY_EXISTS ) {
        throw new CloudOutput.AlreadyExists( key );
      }
      String name = describeOutput( id );
      throw new IOException( e.getKind() == VfsConnectionException.Kind.FORBIDDEN || e.getKind() == VfsConnectionException.Kind.NOT_FOUND
        ? refusalMessage( e, id, key, user )
        : "The output couldn't be written to the VFS connection" + ( name == null ? "" : " \"" + name + "\"" ) + ": " + e.getMessage() );
    }
  }

  /** Why a run was refused, naming the user (the schedule's owner), as the run's history shows it. */
  private String refusalMessage( VfsConnectionException e, String id, String key, String user ) {
    if ( e.getKind() == VfsConnectionException.Kind.FORBIDDEN || e.getKind() == VfsConnectionException.Kind.NOT_FOUND ) {
      OutputCheck check = checkOutput( id, key.contains( "/" ) ? key.substring( 0, key.lastIndexOf( '/' ) ) : "", user );
      if ( check != OutputCheck.OK ) {
        return outputMessage( check, id, user );
      }
    }
    return e.getMessage();
  }

  /** An object key relative to the root; refused when it could leave the root. */
  private static String requireKey( String objectKey ) throws IOException {
    String key = objectKey == null ? "" : objectKey;
    int slash = key.lastIndexOf( '/' );
    String folder = slash < 0 ? "" : key.substring( 0, slash );
    String name = key.substring( slash + 1 );
    if ( key.startsWith( "/" ) || CloudPaths.problem( folder ) != null || CloudPaths.nameProblem( name ) != null ) {
      throw new IOException( "The output's name or folder isn't under the connection's root folder" );
    }
    return key;
  }

  /** A content type from the extension (what reports produce); octet-stream otherwise. */
  static String contentType( String name ) {
    String ext = name.contains( "." ) ? name.substring( name.lastIndexOf( '.' ) + 1 ).toLowerCase( Locale.ROOT ) : "";
    switch ( ext ) {
      case "pdf":
        return "application/pdf";
      case "csv":
        return "text/csv";
      case "html":
      case "htm":
        return "text/html";
      case "txt":
        return "text/plain";
      case "xml":
        return "application/xml";
      case "json":
        return "application/json";
      case "xlsx":
        return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
      case "xls":
        return "application/vnd.ms-excel";
      case "rtf":
        return "application/rtf";
      case "zip":
        return "application/zip";
      case "png":
        return "image/png";
      default:
        return "application/octet-stream";
    }
  }
}
