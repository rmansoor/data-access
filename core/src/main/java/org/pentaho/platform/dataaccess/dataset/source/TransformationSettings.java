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
package org.pentaho.platform.dataaccess.dataset.source;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.util.function.Supplier;

/**
 * Where the transformations datasets run may come from, and whether they may contain steps that run code (review of
 * #31). Whoever can write {@link #getFolder()} decides what the server runs, so it must be writable by administrators
 * only; each run checks that it is.
 */
@JsonIgnoreProperties( ignoreUnknown = true )
public class TransformationSettings {

  public static final String DEFAULT_FOLDER = "/public/datasets/transformations";

  private String folder = DEFAULT_FOLDER;
  private boolean allowCodeSteps;

  public String getFolder() {
    return folder;
  }

  public void setFolder( String folder ) {
    this.folder = folder;
  }

  /** Whether steps that run code ({@link TransformationPolicy#CODE_STEPS}) are allowed; off unless an administrator allows them. */
  public boolean isAllowCodeSteps() {
    return allowCodeSteps;
  }

  public void setAllowCodeSteps( boolean allowCodeSteps ) {
    this.allowCodeSteps = allowCodeSteps;
  }

  /** Whether a path is inside the folder (not the folder itself). */
  public boolean holds( String path ) {
    String f = folder == null ? "" : folder.trim().replaceAll( "/+$", "" );
    return !f.isEmpty() && path != null && path.startsWith( f + "/" ) && !RemoteFiles.climbs( path );
  }

  public interface Store {
    TransformationSettings get();

    void set( TransformationSettings settings );
  }

  public static final class InMemory implements Store {
    private TransformationSettings settings = new TransformationSettings();

    public InMemory() {
    }

    public InMemory( String folder, boolean allowCodeSteps ) {
      settings.setFolder( folder );
      settings.setAllowCodeSteps( allowCodeSteps );
    }

    @Override
    public synchronized TransformationSettings get() {
      return MAPPER.convertValue( settings, TransformationSettings.class );
    }

    @Override
    public synchronized void set( TransformationSettings s ) {
      settings = MAPPER.convertValue( s, TransformationSettings.class );
    }
  }

  /** In {@code /etc/datasets/secure/transformations.json}: administrator-only, checked before use. */
  public static final class InRepository implements Store {
    static final String NAME = "transformations.json";
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public TransformationSettings get() {
      try {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          String json;
          try {
            json = SecureFiles.read( repository.get(), NAME, null );
          } catch ( IllegalStateException untrusted ) {
            // Loosened: the defaults (code steps refused) until an administrator saves again.
            return new TransformationSettings();
          }
          return json == null ? new TransformationSettings() : MAPPER.readValue( json, TransformationSettings.class );
        } );
      } catch ( Exception e ) {
        throw new IllegalStateException( "The transformation settings couldn't be read", e );
      }
    }

    @Override
    public void set( TransformationSettings settings ) {
      try {
        SecurityHelper.getInstance().runAsSystem( () -> {
          SecureFiles.write( repository.get(), NAME, MAPPER.writeValueAsBytes( settings ), "Change where datasets' transformations "
            + "come from", null );
          return null;
        } );
      } catch ( Exception e ) {
        throw new IllegalStateException( "The transformation settings couldn't be saved", e );
      }
    }
  }

  private static final ObjectMapper MAPPER = new ObjectMapper();
}
