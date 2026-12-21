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

import org.pentaho.platform.api.vfs.IVfsConnectionService;
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsOutputCheck;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.service.VfsDatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudPaths;
import org.pentaho.platform.dataaccess.vfs.ConnectionRefusal;
import org.pentaho.platform.dataaccess.vfs.VfsMissing;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Scheduled output to Helix VFS connections (CWBA-377), on the platform's {@link IVfsConnectionService} (CWBA-393): what
 * the schedule dialog lists and the checks and writes of a run. The service decides every access, as the schedule's
 * owner with their roles read on each call; this class keeps the rules of scheduled output itself:
 * <ul>
 *   <li>only an administrator may ask for another owner's targets (CWBA-373);</li>
 *   <li>a connection that doesn't exist answers as one that isn't shared, the real reason only in the audit line, which
 *   names the connection and the reason and never its settings (CWBA-422);</li>
 *   <li>a connection's name is told only to someone who may use it;</li>
 *   <li>an output's key stays under the connection's root, nothing is replaced unless overwriting is on, and the content
 *   type follows the extension.</li>
 * </ul>
 */
public class VfsOutput {

  /** What the schedule dialog shows of a connection besides its name: never a setting that matters, never a secret. */
  public static final class Place {
    final String name;
    final String bucket;
    final String prefix;

    public Place( String name, String bucket, String prefix ) {
      this.name = name;
      this.bucket = bucket;
      this.prefix = prefix;
    }
  }

  /** A connection a user may send scheduled output to: what the schedule dialog shows (never a secret). */
  public static final class OutputTarget {
    public final String id;
    public final String name;
    public final String type;
    public final String bucket;
    public final String prefix;

    OutputTarget( String id, String type, Place p ) {
      this.id = id;
      this.name = p.name;
      this.type = type;
      this.bucket = p.bucket;
      this.prefix = p.prefix;
    }
  }

  private final Supplier<String> currentUser;
  private final Supplier<IVfsConnectionService> service;
  private final Function<String, Optional<Place>> places;
  private final Supplier<Boolean> canAdminister;
  private final VfsDatasetFiles.Refusals refusals;

  /**
   * @param places a connection's name, bucket and prefix by id, whoever asks: only called for an id the service has
   *               already allowed
   */
  public VfsOutput( Supplier<String> currentUser, Supplier<IVfsConnectionService> service, Function<String, Optional<Place>> places,
                    Supplier<Boolean> canAdminister, VfsDatasetFiles.Refusals refusals ) {
    this.currentUser = currentUser;
    this.service = service;
    this.places = places;
    this.canAdminister = canAdminister;
    this.refusals = refusals;
  }

  private IVfsConnectionService vfs() {
    return service.get();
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
    return vfs().usable( who, VfsAccess.SCHEDULED_OUTPUT ).stream()
      .map( s -> places.apply( s.id() ).map( p -> new OutputTarget( s.id(), s.type(), p ) ) ).filter( Optional::isPresent )
      .map( Optional::get ).collect( Collectors.toList() );
  }

  /** The subfolders of a folder of an output target, for the schedule dialog; the same rights as {@link #outputTargets}. */
  public List<String> outputFolders( String id, String folder, String owner ) {
    String who = ownerFor( owner );
    String f = folder == null ? "" : folder;
    VfsOutputCheck check = checkOutputAudited( id, f, who, "output-folders" );
    if ( check != VfsOutputCheck.OK ) {
      Code code = check == VfsOutputCheck.BAD_PATH ? Code.INVALID_REQUEST : Code.FORBIDDEN;
      throw new DatasetApiException( code, check == VfsOutputCheck.BAD_PATH ? "folder" : "id", outputMessage( check, id, who ), null, null );
    }
    try {
      return vfs().outputFolders( who, id, f );
    } catch ( VfsConnectionException e ) {
      if ( VfsMissing.isMissingFolder( e ) ) {
        // the first run creates it, so the schedule dialog can still offer it
        throw new DatasetApiException( Code.NOT_FOUND, "folder", "There is no folder \"" + f + "\" yet: the first run creates it", null,
          null );
      }
      throw new DatasetApiException( Code.SOURCE_FAILED, "folder", "The folder couldn't be read: " + e.getMessage(), null, null );
    }
  }

  /** Whether {@code user} may write output under {@code folder} of connection {@code id}, their roles read now. */
  public VfsOutputCheck checkOutput( String id, String folder, String user ) {
    return answered( vfs().checkOutput( user, id, folder ) );
  }

  /**
   * What a check answers: a connection that doesn't exist is answered as one that isn't shared (CWBA-422), so an id
   * can't be probed. The real reason goes to the audit line ({@link #checkOutputAudited}).
   */
  private static VfsOutputCheck answered( VfsOutputCheck raw ) {
    return raw == VfsOutputCheck.NO_CONNECTION ? VfsOutputCheck.NOT_SHARED : raw;
  }

  /**
   * {@link #checkOutput}, for a use that ends when it is refused: the refusal writes its audit line here, with the real
   * reason (NOT_FOUND for a connection that doesn't exist). The line names the connection, never its settings.
   */
  public VfsOutputCheck checkOutputAudited( String id, String folder, String user, String op ) {
    VfsOutputCheck raw = vfs().checkOutput( user, id, folder );
    if ( raw != VfsOutputCheck.OK ) {
      refusals.refused( user, id, null, op, folder, raw == VfsOutputCheck.BAD_PATH ? VfsConnectionException.Kind.INVALID_PATH
        : raw == VfsOutputCheck.NO_CONNECTION ? VfsConnectionException.Kind.NOT_FOUND : VfsConnectionException.Kind.FORBIDDEN );
    }
    return answered( raw );
  }

  /** A check's reason in words, for the run's history and the schedule dialog. */
  public String outputMessage( VfsOutputCheck check, String id, String user ) {
    String name = describeOutput( id );
    String which = name == null ? "The VFS connection" : "The VFS connection \"" + name + "\"";
    switch ( check ) {
      case NO_CONNECTION:
      case NOT_SHARED:
        return ConnectionRefusal.forOutput( user );
      case OUTPUT_NOT_ALLOWED:
        return which + " doesn't allow scheduled output for " + user + "; an administrator allows it (Administration › VFS connections)";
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
    if ( id == null || who == null || who.isBlank() || vfs().accessOf( who, id ).isEmpty() ) {
      return null;
    }
    return places.apply( id ).map( p -> p.name ).orElse( null );
  }

  /** Whether an output object is already there (for a no-overwrite run, before it renders). */
  public boolean outputExists( String id, String objectKey, String user ) throws IOException {
    String key = requireKey( objectKey );
    try {
      return vfs().outputExists( user, id, key );
    } catch ( VfsConnectionException e ) {
      throw new IOException( refusalMessage( e, id, key, user ) );
    }
  }

  /**
   * Writes a run's output as {@code <root>/<objectKey>} as {@code user}, the schedule's owner, whom the service checks
   * again now; refuses to replace an object unless {@code overwrite} ({@link CloudOutput.AlreadyExists}). Each write is
   * audited by the service.
   */
  public CloudOutput.Written writeOutput( String id, String objectKey, String user, String schedule, Path file, boolean overwrite )
    throws IOException {
    String key = requireKey( objectKey );
    long size = Files.size( file );
    try ( InputStream in = Files.newInputStream( file ) ) {
      vfs().writeOutput( user, id, key, in, size, contentType( key.substring( key.lastIndexOf( '/' ) + 1 ) ), overwrite, schedule );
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
      VfsOutputCheck check = checkOutput( id, key.contains( "/" ) ? key.substring( 0, key.lastIndexOf( '/' ) ) : "", user );
      if ( check != VfsOutputCheck.OK ) {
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
  public static String contentType( String name ) {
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
