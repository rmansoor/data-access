/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IUserRoleListService;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

/**
 * CWBA-1126: the samples packages' datasets, for the platform's samples importer
 * ({@code com.crosswalkdata.helix.samples.SampleDatasetInstaller}, registered by {@link PackageDatasetInstallerRegistrar}).
 * A dataset is made, checked and published by {@link DatasetService#importPackage}, as the first administrator, who
 * becomes its owner: the lowest name, ignoring case, of the users with the administrator role. Replaces the sample
 * datasets this plugin installed by itself (helix.samples.install, CWBA-525).
 */
public class PackageDatasetInstaller implements com.crosswalkdata.helix.samples.SampleDatasetInstaller {

  private static final Log LOG = LogFactory.getLog( PackageDatasetInstaller.class );
  static final String NOTE = "Installed with its samples package";

  /** The platform, for the tests: the dataset service, the administrators, running as a user, reading a stored file. */
  interface Platform {
    DatasetService service();

    List<String> administrators();

    <T> T runAs( String user, Callable<T> work ) throws Exception;

    /** The bytes of a repository file, read as the system; empty when there is none. */
    Optional<byte[]> read( String path ) throws IOException;
  }

  private final Platform platform;
  private final DatasetJson json = new DatasetJson();

  public PackageDatasetInstaller( Supplier<DatasetService> service ) {
    this( new RealPlatform( service ) );
  }

  PackageDatasetInstaller( Platform platform ) {
    this.platform = platform;
  }

  /** The first, by name ignoring case, of the given users; null when there is none. */
  static String first( List<String> administrators ) {
    Comparator<String> byName = Comparator.comparing( ( String u ) -> u.toLowerCase( java.util.Locale.ROOT ) )
      .thenComparing( Comparator.<String>naturalOrder() );
    return administrators.stream().filter( u -> u != null && !u.isBlank() ).min( byName ).orElse( null );
  }

  @Override
  public Optional<String> firstAdministrator() {
    return Optional.ofNullable( first( platform.administrators() ) );
  }

  @Override
  public Optional<String> state( String id ) throws IOException {
    if ( !DatasetPaths.isValidId( id ) ) {
      return Optional.empty();
    }
    return platform.read( DatasetPaths.definitionPath( id ) ).map( b -> "sha256:" + sha256( b ) );
  }

  @Override
  public Optional<String> install( String id, byte[] definition, String user, boolean replace ) throws IOException {
    DatasetDefinition d = json.read( new String( definition, StandardCharsets.UTF_8 ) );
    if ( d == null || !id.equals( d.getId() ) ) {
      throw new IOException( "the definition is for " + ( d == null ? "nothing" : d.getId() ) + ", not " + id );
    }
    DatasetService.Import result;
    try {
      result = platform.runAs( user, () -> {
        DatasetService service = platform.service();
        if ( !replace && exists( service, id ) ) {
          throw new IOException( "a dataset " + id + " is there already" );
        }
        return service.importPackage( DatasetPackage.write( d, List.of(), Map.of(), json ), true, true, NOTE );
      } );
    } catch ( IOException e ) {
      throw e;
    } catch ( Exception e ) {
      throw new IOException( "the dataset " + id + " couldn't be installed: " + e.getMessage(), e );
    }
    if ( result.isApplied() ) {
      LOG.info( "Installed the dataset " + id + " of a samples package as " + user + ( replace ? " (a new version)" : "" ) );
      return state( id );
    }
    if ( result.getProblems().stream().anyMatch( p -> p.getPath() != null && p.getPath().startsWith( "source.connection" ) ) ) {
      LOG.info( "The dataset " + id + " of a samples package waits for its connection" );
      return Optional.empty();
    }
    throw new IOException( "the dataset " + id + " was refused: " + describe( result.getProblems() ) );
  }

  @Override
  public List<String> delete( String id ) throws IOException {
    String admin = first( platform.administrators() );
    if ( admin == null ) {
      throw new IOException( "no administrator to remove the dataset " + id + " as" );
    }
    try {
      return platform.runAs( admin, () -> {
        DatasetService service = platform.service();
        if ( !exists( service, id ) ) {
          return List.of();
        }
        try {
          // not confirmed: refused while reports use what it published, and the refusal names them
          service.delete( id, service.get( id ).getVersion(), false );
          LOG.info( "Removed the dataset " + id + " of a removed samples package" );
          return List.of();
        } catch ( DatasetApiException e ) {
          if ( e.getCode() != DatasetApiException.Code.IN_USE ) {
            throw e;
          }
          List<String> users = new ArrayList<>();
          e.getProblems().forEach( p -> users.add( p.getPath() == null || p.getPath().isEmpty() ? p.getMessage() : p.getPath() ) );
          return users.isEmpty() ? List.of( e.getMessage() ) : users;
        }
      } );
    } catch ( IOException e ) {
      throw e;
    } catch ( Exception e ) {
      throw new IOException( "the dataset " + id + " couldn't be removed: " + e.getMessage(), e );
    }
  }

  private static boolean exists( DatasetService service, String id ) {
    try {
      service.get( id );
      return true;
    } catch ( DatasetApiException e ) {
      if ( e.getCode() == DatasetApiException.Code.NOT_FOUND ) {
        return false;
      }
      throw e;
    }
  }

  private static String describe( List<DatasetProblem> problems ) {
    List<String> out = new ArrayList<>();
    for ( DatasetProblem p : problems ) {
      out.add( ( p.getPath() == null || p.getPath().isEmpty() ? "" : p.getPath() + ": " ) + p.getMessage() );
    }
    return out.isEmpty() ? "no reason given" : String.join( "; ", out );
  }

  static String sha256( byte[] b ) {
    try {
      return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( b ) );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }

  /** The platform as it is. */
  static final class RealPlatform implements Platform {
    private final Supplier<DatasetService> service;

    RealPlatform( Supplier<DatasetService> service ) {
      this.service = service;
    }

    @Override
    public DatasetService service() {
      return service.get();
    }

    @Override
    public List<String> administrators() {
      try {
        IUserRoleListService users = PentahoSystem.get( IUserRoleListService.class );
        if ( users == null ) {
          return List.of();
        }
        // the role list finds the tenant through the session: read in the system's, only to know who to run as
        List<String> found = SecurityHelper.getInstance().runAsSystem( () -> users.getUsersInRole( null, SecureFiles.adminRole() ) );
        return found == null ? List.of() : found;
      } catch ( Exception e ) {
        LOG.warn( "Samples packages' datasets: the users with the administrator role couldn't be listed: " + e.getMessage() );
        return List.of();
      }
    }

    @Override
    public <T> T runAs( String user, Callable<T> work ) throws Exception {
      return SecurityHelper.getInstance().runAsUser( user, work );
    }

    @Override
    public Optional<byte[]> read( String path ) throws IOException {
      IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
      if ( repo == null ) {
        return Optional.empty();
      }
      try {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          RepositoryFile f = repo.getFile( path );
          if ( f == null || f.isFolder() ) {
            return Optional.<byte[]>empty();
          }
          try ( InputStream in = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
            return Optional.of( in.readAllBytes() );
          }
        } );
      } catch ( Exception e ) {
        throw new IOException( "can't read " + path + ": " + e.getMessage(), e );
      }
    }
  }
}
