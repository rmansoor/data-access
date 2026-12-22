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
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

/**
 * Installs the sample datasets that ship with the server (CWBA-525): once, as an administrator the server finds through
 * the administrator role, never as a fixed user name.
 *
 * <p>One call to {@link #attempt()} is one pass. It sleeps and waits for nothing: {@link SampleDatasetsStarter} calls it
 * again while it answers {@code WAIT_*}.
 *
 * <p><b>Once.</b> The marker ({@link SampleMarker}) lists every sample dataset ever installed, with the version of the
 * set that installed it. A listed one is never installed again, also when an administrator deleted it. A later Helix
 * version with a bigger set installs only the datasets the marker doesn't list.
 *
 * <p><b>Never over someone's work.</b> A dataset with the same id that is already there is left alone (and listed).
 *
 * <p><b>Off unless asked for.</b> It runs only with {@code -Dhelix.samples.install=true} (or the environment variable
 * {@code HELIX_SAMPLES_INSTALL=true}), which the demo and trial downloads set. A production server installs nothing and
 * the marker isn't touched.
 */
public class SampleDatasets {

  private static final Log LOG = LogFactory.getLog( SampleDatasets.class );
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** The JVM property that switches the installer on with {@code true}; off by default (production servers). */
  public static final String PROPERTY = "helix.samples.install";
  /** The same, as an environment variable (for containers). The property wins when both are set. */
  public static final String ENVIRONMENT = "HELIX_SAMPLES_INSTALL";

  static final String RESOURCES = "/org/pentaho/platform/dataaccess/dataset/samples/";
  private static final String NOTE = "Installed with the server";

  /** Whether the installer is on: the property, else the environment variable, else no. Only "true" turns it on. */
  public static boolean enabled() {
    return enabled( System.getProperty( PROPERTY ), System.getenv( ENVIRONMENT ) );
  }

  static boolean enabled( String property, String environment ) {
    String v = property == null || property.isBlank() ? environment : property;
    return v != null && "true".equalsIgnoreCase( v.trim() );
  }

  /** What one pass found. */
  public enum Outcome {
    /** Everything the set lists is installed, listed or deliberately left. Nothing more to do this start. */
    DONE,
    /** Switched off. */
    DISABLED,
    WAIT_REPOSITORY,
    /** No user has the administrator role (yet). */
    WAIT_ADMINISTRATOR,
    /** A connection a sample needs isn't there yet: the default content creates them, in its own thread. */
    WAIT_CONNECTIONS
  }

  /** What the installer asks of the server. */
  public interface Environment {
    boolean repositoryReady();

    /** The users who have the administrator role, in any order. */
    List<String> administrators();

    /** Runs the work as this user, with a session of theirs. */
    <T> T runAs( String user, Callable<T> work ) throws Exception;

    /** The dataset service, for the session the work runs in. */
    DatasetService service();
  }

  /** The set of sample datasets of this build. */
  @JsonIgnoreProperties( ignoreUnknown = true )
  public static class SampleSet {
    public int version;
    public List<Entry> datasets = new ArrayList<>();
    private String base = RESOURCES;
    /** Reads definitions from somewhere else than the plugin (tests build their own sets). */
    private java.util.function.Function<Entry, DatasetDefinition> reader;

    /** A set made by hand: its version, its datasets, and how their definitions are read. */
    static SampleSet of( int version, List<Entry> datasets, java.util.function.Function<Entry, DatasetDefinition> reader ) {
      SampleSet set = new SampleSet();
      set.version = version;
      set.datasets = new ArrayList<>( datasets );
      set.reader = reader;
      return set;
    }

    /** Reads the set shipped in the plugin. */
    public static SampleSet shipped() {
      return load( SampleDatasets.class.getResource( RESOURCES + "samples.json" ), RESOURCES );
    }

    static SampleSet load( java.net.URL index, String base ) {
      if ( index == null ) {
        throw new IllegalStateException( "The plugin has no list of sample datasets" );
      }
      try ( InputStream in = index.openStream() ) {
        SampleSet set = MAPPER.readValue( in, SampleSet.class );
        set.base = base;
        return set;
      } catch ( IOException e ) {
        throw new IllegalStateException( "The list of sample datasets can't be read", e );
      }
    }

    /** The definition of a sample, as shipped. */
    public DatasetDefinition definition( Entry e ) {
      if ( reader != null ) {
        return reader.apply( e );
      }
      try ( InputStream in = SampleDatasets.class.getResourceAsStream( base + e.file ) ) {
        if ( in == null ) {
          throw new IllegalStateException( "The sample dataset " + e.id + " has no file " + e.file );
        }
        return new DatasetJson().read( new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
      } catch ( IOException ex ) {
        throw new IllegalStateException( "The sample dataset " + e.id + " can't be read", ex );
      }
    }
  }

  /** One sample dataset in the set. */
  @JsonIgnoreProperties( ignoreUnknown = true )
  public static class Entry {
    public String id;
    /** The version of the set that added it. */
    public int since;
    public String file;
  }

  private final Environment env;
  private final SampleMarker.Store marker;
  private final SampleSet set;
  private final BooleanSupplier enabled;

  public SampleDatasets( Environment env, SampleMarker.Store marker, SampleSet set, BooleanSupplier enabled ) {
    this.env = env;
    this.marker = marker;
    this.set = set;
    this.enabled = enabled;
  }

  /** The user the installer runs as: the first, by name, of those who have the administrator role. */
  static String firstAdministrator( List<String> administrators ) {
    Comparator<String> byName = Comparator.comparing( ( String u ) -> u.toLowerCase( java.util.Locale.ROOT ) ).thenComparing( Comparator.<String>naturalOrder() );
    return administrators.stream().filter( u -> u != null && !u.isBlank() ).min( byName ).orElse( null );
  }

  /** One pass. */
  public Outcome attempt() {
    if ( !enabled.getAsBoolean() ) {
      return Outcome.DISABLED;
    }
    if ( !env.repositoryReady() ) {
      return Outcome.WAIT_REPOSITORY;
    }
    String admin = firstAdministrator( env.administrators() );
    if ( admin == null ) {
      return Outcome.WAIT_ADMINISTRATOR;
    }
    try {
      return env.runAs( admin, () -> install( admin ) );
    } catch ( RuntimeException e ) {
      throw e;
    } catch ( Exception e ) {
      throw new IllegalStateException( "The sample datasets could not be installed", e );
    }
  }

  private Outcome install( String admin ) throws IOException {
    SampleMarker done = marker.read();
    List<Entry> pending = new ArrayList<>();
    for ( Entry e : set.datasets ) {
      if ( !done.installed.containsKey( e.id ) ) {
        pending.add( e );
      }
    }
    boolean waitForConnections = false;
    boolean skipped = false;
    DatasetService service = env.service();
    for ( Entry e : pending ) {
      DatasetDefinition definition = set.definition( e );
      if ( exists( service, e.id ) ) {
        // Somebody made a dataset with this id first: theirs stays as it is, and it is listed so it stays so.
        LOG.info( "Sample dataset " + e.id + " is not installed: a dataset with that id is already there, and is left as it is" );
        list( done, e );
        continue;
      }
      DatasetService.Import result = service.importPackage( DatasetPackage.write( definition, List.of(), java.util.Map.of(),
        new DatasetJson() ), true, true, NOTE );
      if ( result.isApplied() ) {
        LOG.info( "Installed the sample dataset " + e.id + " (set version " + set.version + ") as " + admin );
        list( done, e );
      } else if ( missingConnection( result.getProblems() ) ) {
        waitForConnections = true;
      } else {
        skipped = true;
        LOG.warn( "The sample dataset " + e.id + " was not installed: " + describe( result.getProblems() ) );
      }
    }
    if ( waitForConnections ) {
      return Outcome.WAIT_CONNECTIONS;
    }
    if ( !skipped && done.setVersion < set.version ) {
      done.setVersion = set.version;
      write( done );
    }
    return Outcome.DONE;
  }

  /** Lists a sample as installed, at once, so a stop in the middle loses nothing. */
  private void list( SampleMarker done, Entry e ) {
    done.installed.put( e.id, set.version );
    write( done );
  }

  private void write( SampleMarker done ) {
    done.updated = Instant.now().toString();
    marker.write( done );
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

  private static boolean missingConnection( List<DatasetProblem> problems ) {
    return problems.stream().anyMatch( p -> p.getPath() != null && p.getPath().startsWith( "source.connection" ) );
  }

  private static String describe( List<DatasetProblem> problems ) {
    List<String> out = new ArrayList<>();
    for ( DatasetProblem p : problems ) {
      out.add( p.getPath() + ": " + p.getMessage() );
    }
    return out.isEmpty() ? "no reason given" : String.join( "; ", out );
  }
}
