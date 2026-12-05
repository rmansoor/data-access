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
import org.pentaho.metadata.repository.IMetadataDomainRepository;
import org.pentaho.metadata.util.XmiParser;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.plugin.services.metadata.IPentahoMetadataDomainRepositoryExporter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Wizard sources on the platform: domains from the metadata repository (as the caller sees them), Mondrian
 * schemas from the repository's catalog folder, and the originals kept in the dataset's folder
 * ({@value #ORIGINAL_FILE}).
 */
public class PlatformWizardSources implements WizardSources {

  public static final String ORIGINAL_FILE = "wizard-original.zip";
  private static final String MONDRIAN_ROOT = "/etc/mondrian/";

  @Override
  public List<String> domainIds() {
    return new ArrayList<>( metadata().getDomainIds() );
  }

  @Override
  public Domain domain( String domainId ) {
    return metadata().getDomainIds().contains( domainId ) ? metadata().getDomain( domainId ) : null;
  }

  @Override
  public String xmi( String domainId, Domain domain ) {
    // The stored file as it is: re-generating it from the parsed domain can fail (XmiParser throws on
    // some wizard-made cubes) and would not be the original anyway.
    IMetadataDomainRepository metadata = metadata();
    if ( metadata instanceof IPentahoMetadataDomainRepositoryExporter ) {
      Map<String, InputStream> files = ( (IPentahoMetadataDomainRepositoryExporter) metadata ).getDomainFilesData( domainId );
      byte[] xmi = null;
      for ( Map.Entry<String, InputStream> f : files == null ? Map.<String, InputStream>of().entrySet() : files.entrySet() ) {
        try ( InputStream in = f.getValue() ) {
          if ( xmi == null && f.getKey().endsWith( ".xmi" ) && in != null ) {
            xmi = in.readAllBytes();
          }
        } catch ( IOException e ) {
          throw new DatasetApiException( Code.INTERNAL, "", "The source's metadata file could not be read", null, e );
        }
      }
      if ( xmi != null ) {
        return new String( xmi, StandardCharsets.UTF_8 );
      }
    }
    return new XmiParser().generateXmi( domain );
  }

  @Override
  public String mondrianSchema( String catalogName ) {
    if ( catalogName == null || catalogName.contains( "/" ) || catalogName.contains( ".." ) ) {
      return null;
    }
    return asSystem( () -> {
      IUnifiedRepository repo = repository();
      RepositoryFile f = repo.getFile( MONDRIAN_ROOT + catalogName + "/schema.xml" );
      if ( f == null ) {
        return null;
      }
      try ( InputStream in = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
        return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
      }
    } );
  }

  @Override
  public void keepOriginal( String datasetId, byte[] zip ) {
    asSystem( () -> {
      IUnifiedRepository repo = repository();
      RepositoryFile folder = repo.getFile( DatasetPaths.folder( datasetId ) );
      if ( folder == null ) {
        throw new DatasetApiException( Code.NOT_FOUND, "No dataset with id \"" + datasetId + "\"" );
      }
      SimpleRepositoryFileData data = new SimpleRepositoryFileData( new ByteArrayInputStream( zip ), null, "application/zip" );
      RepositoryFile existing = repo.getFile( DatasetPaths.folder( datasetId ) + "/" + ORIGINAL_FILE );
      if ( existing != null ) {
        repo.updateFile( existing, data, "Keep the wizard source's original files" );
      } else {
        repo.createFile( folder.getId(), new RepositoryFile.Builder( ORIGINAL_FILE ).build(), data,
          "Keep the wizard source's original files" );
      }
      return null;
    } );
  }

  @Override
  public Optional<byte[]> original( String datasetId ) {
    return asSystem( () -> {
      IUnifiedRepository repo = repository();
      RepositoryFile f = repo.getFile( DatasetPaths.folder( datasetId ) + "/" + ORIGINAL_FILE );
      if ( f == null ) {
        return Optional.<byte[]>empty();
      }
      try ( InputStream in = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
        return Optional.of( in.readAllBytes() );
      }
    } );
  }

  private static IMetadataDomainRepository metadata() {
    IMetadataDomainRepository repo = PentahoSystem.get( IMetadataDomainRepository.class, PentahoSessionHolder.getSession() );
    if ( repo == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server has no metadata repository" );
    }
    return repo;
  }

  private static IUnifiedRepository repository() {
    return PentahoSystem.get( IUnifiedRepository.class );
  }

  private static <T> T asSystem( Callable<T> work ) {
    try {
      return SecurityHelper.getInstance().runAsSystem( work );
    } catch ( DatasetApiException e ) {
      throw e;
    } catch ( Exception e ) {
      throw new DatasetApiException( Code.INTERNAL, "", "The repository could not complete the request", null, e );
    }
  }
}
