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

package org.pentaho.platform.dataaccess.dataset.model;

import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.metadata.model.SqlDataSource;
import org.pentaho.metadata.repository.IMetadataDomainRepository;
import org.pentaho.metadata.util.ThinModelConverter;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider;
import org.pentaho.platform.dataaccess.datasource.CatalogReplacement;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.plugin.action.mondrian.catalog.IMondrianCatalogService;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianCatalog;
import org.pentaho.platform.plugin.action.mondrian.catalog.MondrianSchema;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.NoSuchElementException;

/**
 * Publishes to the platform as the Data Source Wizard did: the domain into the metadata repository
 * and the schema as a Mondrian catalog over the dataset's connection, both as the system, after the
 * caller's own right to manage datasets has been checked.
 */
public class PlatformModelPublisher implements ModelPublisher {

  private final ConnectionProvider connections;
  /** The SQL dialect a JDBC URL's connector plugin names, if a connector's URL prefixes match the URL. */
  static volatile java.util.function.Function<String, java.util.Optional<String>> connectorTypes =
    org.pentaho.platform.dataaccess.connector.NativeConnectors.Platform::platformDialectOfUrl;

  public PlatformModelPublisher( ConnectionProvider connections ) {
    this.connections = connections;
  }

  /**
   * The connection by name (the platform resolves its own connections and JNDI names alike), with the
   * dialect its database reports, and every field quoted, as the wizard described its staging connection.
   */
  @Override
  public SqlDataSource dataSource( String connection ) {
    String product;
    String url;
    try ( Connection c = connections.open( connection ) ) {
      product = c.getMetaData().getDatabaseProductName();
      url = c.getMetaData().getURL();
    } catch ( NoSuchElementException e ) {
      throw new DatasetApiException( Code.VALIDATION_FAILED, "source.connection", "No connection named \"" + connection + "\"",
        null, e );
    } catch ( SQLException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.connection",
        "The connection \"" + connection + "\" could not be opened: " + e.getMessage(), null, e );
    }
    DatabaseMeta meta = new DatabaseMeta();
    meta.setAccessType( DatabaseMeta.TYPE_ACCESS_JNDI );
    meta.setDBName( connection );
    meta.setName( connection );
    try {
      meta.setDatabaseType( dialect( product ) );
    } catch ( RuntimeException e ) {
      // A database Kettle has no type for: generic SQL, every field quoted.
      meta.setDatabaseType( "GENERIC" );
    }
    // A connector plugin's database (Trino, DuckDB, ...) has no SQL dialect of its own in the reporting layer, whether
    // Kettle knew no type (GENERIC) or found the plugin's own Kettle type by its name (CONNECTOR_TRINO): both write
    // generic SQL (TOP, which Trino hasn't). The dialect the plugin names (jdbc.platformDialect) is the right one.
    String found = meta.getDatabaseInterface() == null ? "GENERIC" : meta.getDatabaseInterface().getPluginId();
    if ( "GENERIC".equals( found ) || found != null && found.startsWith( "CONNECTOR_" ) ) {
      String named = connectorTypes.apply( url ).orElse( null );
      if ( named != null ) {
        try {
          meta.setDatabaseType( named );
        } catch ( RuntimeException notKnown ) {
          // keep what was found
        }
      }
    }
    meta.setQuoteAllFields( true );
    return ThinModelConverter.convertFromLegacy( meta );
  }

  /** The Kettle database type for a JDBC product name, as the wizard mapped it. */
  static String dialect( String product ) {
    if ( product == null ) {
      return "GENERIC";
    } else if ( product.contains( "HSQL" ) ) {
      return "Hypersonic";
    } else if ( product.contains( "Microsoft SQL" ) ) {
      return "MSSQLNATIVE";
    } else if ( product.equals( "PDI" ) ) {
      return "KettleThin"; // PDI Data Services' thin driver (CWBA-197)
    }
    return product;
  }

  @Override
  public boolean domainExists( String domainId ) {
    IMetadataDomainRepository repo = metadata();
    return repo.getDomainIds().contains( domainId );
  }

  @Override
  public boolean catalogExists( String catalogName ) {
    return mondrian().getCatalog( catalogName, PentahoSessionHolder.getSession() ) != null;
  }

  @Override
  public void publish( String connection, DatasetModelGenerator.Generated g, boolean domain, boolean replaceCatalog ) {
    asSystem( () -> {
      if ( domain ) {
        metadata().storeDomain( g.getDomain(), true );
      }
      if ( !replaceCatalog ) {
        return null;
      }
      IPentahoSession session = PentahoSessionHolder.getSession();
      IMondrianCatalogService catalogs = mondrian();
      String name = g.getIds().getCatalogName();
      if ( catalogs.getCatalog( name, session ) != null ) {
        CatalogReplacement.prepare( name ); // drops annotations applied to the earlier version too
        if ( g.getMondrianSchema() == null ) {
          catalogs.removeCatalog( name, session );
        }
      }
      if ( g.getMondrianSchema() != null ) {
        // EnableXmla stated, as the analysis import does: a catalog without it makes XMLA discovery fail server-wide.
        MondrianCatalog catalog = new MondrianCatalog( name, "Provider=mondrian;DataSource=\"" + connection + "\";EnableXmla=false", "",
          new MondrianSchema( name, new ArrayList<>() ) );
        catalogs.addCatalog( new ByteArrayInputStream( g.getMondrianSchema().getBytes( StandardCharsets.UTF_8 ) ), catalog,
          true, session );
      }
      return null;
    } );
  }

  @Override
  public void unpublish( PublishedIds ids, boolean domain, boolean removeCatalog ) {
    asSystem( () -> {
      IMetadataDomainRepository repo = metadata();
      if ( domain && repo.getDomainIds().contains( ids.getDomainId() ) ) {
        repo.removeDomain( ids.getDomainId() );
      }
      IPentahoSession session = PentahoSessionHolder.getSession();
      if ( removeCatalog && mondrian().getCatalog( ids.getCatalogName(), session ) != null ) {
        CatalogReplacement.flushSchema( ids.getCatalogName() );
        mondrian().removeCatalog( ids.getCatalogName(), session );
      }
      return null;
    } );
  }

  private static IMetadataDomainRepository metadata() {
    IMetadataDomainRepository repo = PentahoSystem.get( IMetadataDomainRepository.class, PentahoSessionHolder.getSession() );
    if ( repo == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server has no metadata repository" );
    }
    return repo;
  }

  private static IMondrianCatalogService mondrian() {
    IMondrianCatalogService s = PentahoSystem.get( IMondrianCatalogService.class, "IMondrianCatalogService",
      PentahoSessionHolder.getSession() );
    if ( s == null ) {
      throw new DatasetApiException( Code.NOT_IMPLEMENTED, "This server has no Mondrian catalog service" );
    }
    return s;
  }

  private static void asSystem( java.util.concurrent.Callable<Void> work ) {
    try {
      SecurityHelper.getInstance().runAsSystem( work );
    } catch ( DatasetApiException e ) {
      throw e;
    } catch ( Exception e ) {
      throw new DatasetApiException( Code.INTERNAL, "", "The dataset could not be published: " + e.getMessage(), null, e );
    }
  }
}
