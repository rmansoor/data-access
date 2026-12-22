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

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * What the sample dataset installer has done (CWBA-525): the version of the sample set it last completed, and for each
 * sample dataset the version of the set that installed it. A sample dataset that is listed here is never installed
 * again, even when an administrator deleted it: a later Helix version adds new samples without bringing back old ones.
 */
@JsonIgnoreProperties( ignoreUnknown = true )
public class SampleMarker {
  /** The highest version of the sample set that was applied completely. */
  public int setVersion;
  /** Sample dataset id -> the version of the set that installed it. Ids stay for good. */
  public Map<String, Integer> installed = new TreeMap<>();
  public String updated;

  /** Where the marker is kept. */
  public interface Store {
    SampleMarker read();

    void write( SampleMarker marker );
  }

  /** In the repository at {@code /etc/datasets/samples-installed.json}, written as the system. */
  public static final class InRepository implements Store {
    static final String PATH = DatasetPaths.ROOT + "/samples-installed.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public SampleMarker read() {
      return asSystem( () -> {
        IUnifiedRepository repo = repository.get();
        RepositoryFile file = repo.getFile( PATH );
        if ( file == null ) {
          return new SampleMarker();
        }
        try ( InputStream in = repo.getDataForRead( file.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
          return MAPPER.readValue( in, SampleMarker.class );
        }
      } );
    }

    @Override
    public void write( SampleMarker marker ) {
      asSystem( () -> {
        IUnifiedRepository repo = repository.get();
        SimpleRepositoryFileData data = new SimpleRepositoryFileData( new ByteArrayInputStream( MAPPER.writeValueAsBytes( marker ) ),
          StandardCharsets.UTF_8.name(), "application/json" );
        RepositoryFile file = repo.getFile( PATH );
        if ( file != null ) {
          repo.updateFile( file, data, "Sample datasets installed" );
          return null;
        }
        RepositoryFile root = repo.getFile( DatasetPaths.ROOT );
        if ( root == null ) {
          root = repo.createFolder( repo.getFile( "/etc" ).getId(), new RepositoryFile.Builder( "datasets" ).folder( true ).build(),
            "Create the datasets folder" );
        }
        repo.createFile( root.getId(), new RepositoryFile.Builder( "samples-installed.json" ).build(), data, "Sample datasets installed" );
        return null;
      } );
    }

    private static <T> T asSystem( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( "The sample datasets' marker could not be read or written", e );
      }
    }
  }

  /** In memory, for tests. */
  public static final class InMemory implements Store {
    private SampleMarker kept = new SampleMarker();

    @Override
    public synchronized SampleMarker read() {
      SampleMarker copy = new SampleMarker();
      copy.setVersion = kept.setVersion;
      copy.installed = new TreeMap<>( kept.installed );
      copy.updated = kept.updated;
      return copy;
    }

    @Override
    public synchronized void write( SampleMarker marker ) {
      kept = new SampleMarker();
      kept.setVersion = marker.setVersion;
      kept.installed = new TreeMap<>( marker.installed );
      kept.updated = marker.updated;
    }
  }
}
