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
import com.fasterxml.jackson.core.type.TypeReference;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/** Each transformation dataset's run logs (CWBA-78), the last {@value #KEEP}, linked from its refresh history. */
public interface RunLogs {

  int KEEP = 20;

  @JsonIgnoreProperties( ignoreUnknown = true )
  final class RunLog {
    public String id;
    public String at;
    public String transformation;
    public boolean ok;
    public long rows;
    public String log;
  }

  void add( String datasetId, RunLog log );

  Optional<RunLog> get( String datasetId, String logId );

  void deleteAll( String datasetId );

  final class InMemory implements RunLogs {
    private final Map<String, List<RunLog>> logs = new HashMap<>();

    @Override
    public synchronized void add( String datasetId, RunLog log ) {
      List<RunLog> list = logs.computeIfAbsent( datasetId, k -> new ArrayList<>() );
      list.add( log );
      while ( list.size() > KEEP ) {
        list.remove( 0 );
      }
    }

    @Override
    public synchronized Optional<RunLog> get( String datasetId, String logId ) {
      return logs.getOrDefault( datasetId, List.of() ).stream().filter( l -> l.id.equals( logId ) ).findFirst();
    }

    @Override
    public synchronized void deleteAll( String datasetId ) {
      logs.remove( datasetId );
    }
  }

  /** In the repository at {@code /etc/datasets/runlogs/<id>.json}, as the system. */
  final class InRepository implements RunLogs {
    static final String FOLDER = DatasetPaths.ROOT + "/runlogs";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<RunLog>> LIST = new TypeReference<>() {
    };
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    private static String path( String id ) {
      return FOLDER + "/" + id + ".json";
    }

    private List<RunLog> read( String id ) throws Exception {
      IUnifiedRepository repo = repository.get();
      RepositoryFile f = repo.getFile( path( id ) );
      if ( f == null ) {
        return new ArrayList<>();
      }
      try ( InputStream in = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class ).getInputStream() ) {
        return MAPPER.readValue( in, LIST );
      }
    }

    @Override
    public synchronized void add( String datasetId, RunLog log ) {
      system( () -> {
        List<RunLog> list = read( datasetId );
        list.add( log );
        while ( list.size() > KEEP ) {
          list.remove( 0 );
        }
        IUnifiedRepository repo = repository.get();
        SimpleRepositoryFileData data = new SimpleRepositoryFileData( new ByteArrayInputStream( MAPPER.writeValueAsBytes( list ) ),
          StandardCharsets.UTF_8.name(), "application/json" );
        RepositoryFile f = repo.getFile( path( datasetId ) );
        if ( f != null ) {
          repo.updateFile( f, data, "Transformation run" );
          return null;
        }
        RepositoryFile folder = repo.getFile( FOLDER );
        if ( folder == null ) {
          RepositoryFile root = repo.getFile( DatasetPaths.ROOT );
          if ( root == null ) {
            root = repo.createFolder( repo.getFile( "/etc" ).getId(), new RepositoryFile.Builder( "datasets" ).folder( true ).build(), "Datasets" );
          }
          folder = repo.createFolder( root.getId(), new RepositoryFile.Builder( "runlogs" ).folder( true ).build(), "Transformation run logs" );
        }
        repo.createFile( folder.getId(), new RepositoryFile.Builder( datasetId + ".json" ).build(), data, "Transformation run" );
        return null;
      } );
    }

    @Override
    public synchronized Optional<RunLog> get( String datasetId, String logId ) {
      return system( () -> read( datasetId ).stream().filter( l -> l.id.equals( logId ) ).findFirst() );
    }

    @Override
    public synchronized void deleteAll( String datasetId ) {
      system( () -> {
        RepositoryFile f = repository.get().getFile( path( datasetId ) );
        if ( f != null ) {
          repository.get().deleteFile( f.getId(), true, "Dataset deleted" );
        }
        return null;
      } );
    }

    private static <T> T system( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( "The run logs could not be read or written", e );
      }
    }
  }
}
