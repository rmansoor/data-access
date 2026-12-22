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

import org.apache.commons.text.StringEscapeUtils;
import org.pentaho.database.IDatabaseDialect;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.IDatabaseType;
import org.pentaho.database.service.IDatabaseDialectService;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.model.IPhysicalModel;
import org.pentaho.metadata.model.SqlDataSource;
import org.pentaho.metadata.model.SqlPhysicalModel;
import org.pentaho.platform.engine.services.connection.datasource.dbcp.IConnectorDialect;

import java.util.Locale;
import java.util.function.Function;

/**
 * Models imported by hand (an analysis schema, a metadata domain, a Data Source Wizard export) may not read the
 * platform's own databases either: the same rule as datasets ({@link InternalDatabases}), on the connection a model
 * names, by name, by the database it reaches, and by a direct JDBC connection's address. A connection that can't be
 * checked (ODBC, a plugin type, an address that can't be built) is refused. Models the dataset engine publishes for
 * file datasets don't come through here.
 */
public final class ModelSourceGuard {
  private static volatile InternalDatabases platform;
  /**
   * Builds a native connection's JDBC URL: a connector plugin's from its own URL template (CWBA-625), any other from
   * Kettle's DatabaseMeta on the server; replaceable in tests.
   */
  static volatile Function<SqlDataSource, String> nativeUrl = ModelSourceGuard::sourceUrl;
  /** The platform's dialect for a connection type, by its short name; replaceable in tests. */
  static volatile Function<String, IDatabaseDialect> dialects = ModelSourceGuard::platformDialect;

  /** Connector plugins' connection types start with this (the platform's ConnectorDialect). */
  static final String CONNECTOR_TYPE = "CONNECTOR_";

  private ModelSourceGuard() {
  }

  /** The platform's own databases, as datasets see them. */
  public static InternalDatabases platform() {
    InternalDatabases p = platform;
    if ( p == null ) {
      synchronized ( ModelSourceGuard.class ) {
        if ( platform == null ) {
          StagingConfig staging = new StagingConfig( new org.pentaho.platform.dataaccess.dataset.service.RepositoryStagingSettingsStore(),
            org.pentaho.platform.dataaccess.datasource.wizard.service.agile.AgileHelper::getJndiName,
            org.pentaho.platform.dataaccess.datasource.wizard.service.agile.AgileHelper::getSchemaName );
          platform = new InternalDatabases( PlatformConnectionProvider::openServerConnection, new PlatformConnectionProvider(),
            staging::connection, System::currentTimeMillis );
        }
        p = platform;
      }
    }
    return p;
  }

  /** For tests: the databases to check against. */
  public static void use( InternalDatabases internal ) {
    platform = internal;
  }

  /** Connect-string keys that don't name a connection or a database. */
  private static final java.util.Set<String> HARMLESS = java.util.Set.of( "provider", "enablexmla", "overwrite", "locale", "role",
    "usecontentchecksum", "useschemapool", "poolneeded", "jdbcdrivers", "jdbcuser", "jdbcpassword", "datasourcechangelistener",
    "dynamicschemaprocessor", "retaininlineannotations", "xmladatasourceinfo", "domain-id", "catalogname", "origcatalogname",
    "jdbcconnectionuuid", "ignoreinvalidmembers", "ignoreinvalidmembersduringquery", "dataaccessnotlistedcatalog" );

  /**
   * Why an analysis schema's connection, as its import parameters give it, can't be used, or null. The settings are read
   * every way the platform reads them, with Mondrian's own connect-string parser, and each reading has to pass:
   * <ul>
   *   <li>as they were sent, which is how the importer parses them; settings that can't be parsed are refused;</li>
   *   <li>with {@code &quot;} as a quote throughout, when that can be parsed;</li>
   *   <li>as they are read back: the importer stores each value in double quotes, XML-escaped, and readers decode them a
   *       different number of times. So each value is checked as it is and decoded, and quotes and semicolons together,
   *       which could end a value early, are refused.</li>
   * </ul>
   * Every DataSource and Jdbc value is checked, the provider must be Mondrian, and any other key that could name a
   * connection is refused.
   */
  public static String mondrianReason( String parameters ) {
    if ( parameters == null || parameters.isBlank() ) {
      return null;
    }
    mondrian.olap.Util.PropertyList sent;
    try {
      sent = mondrian.olap.Util.parseConnectString( parameters );
    } catch ( RuntimeException e ) {
      return "The schema's connection settings can't be read: " + e.getMessage();
    }
    String why = settingsReason( sent );
    if ( why != null || !parameters.contains( QUOTE ) ) {
      return why;
    }
    mondrian.olap.Util.PropertyList replaced;
    try {
      replaced = mondrian.olap.Util.parseConnectString( parameters.replace( QUOTE, "\"" ) );
    } catch ( RuntimeException e ) {
      return null; // only a reading: the settings as they were sent decide
    }
    return settingsReason( replaced );
  }

  private static final String QUOTE = "&quot;";

  private static String settingsReason( mondrian.olap.Util.PropertyList list ) {
    boolean quotes = false;
    boolean semicolons = false;
    for ( mondrian.util.Pair<String, String> p : list ) {
      // "a=b;;c=d" gives the key ";c": some dialogs send a separator too many
      String key = p.left == null ? "" : p.left.replaceAll( "^[;\\s]+", "" ).trim().toLowerCase( Locale.ROOT );
      java.util.Set<String> readings = readings( p.right == null ? "" : p.right );
      for ( String value : readings ) {
        String why = settingReason( key, p.left, value.trim() );
        if ( why != null ) {
          return why;
        }
      }
      String decoded = last( readings );
      quotes |= decoded.indexOf( '"' ) >= 0;
      semicolons |= decoded.indexOf( ';' ) >= 0;
    }
    return quotes && semicolons ? "The schema's connection settings have both quotes and semicolons in their values, so they can't be checked" : null;
  }

  /** A value as the platform's readers may see it: without characters XML can't hold, then decoded until it stays the same. */
  private static java.util.Set<String> readings( String value ) {
    java.util.Set<String> out = new java.util.LinkedHashSet<>();
    String v = StringEscapeUtils.unescapeXml( StringEscapeUtils.escapeXml11( value.replace( QUOTE, "\"" ) ) );
    while ( out.add( v ) ) {
      v = StringEscapeUtils.unescapeXml( v );
    }
    return out;
  }

  private static String last( java.util.Set<String> readings ) {
    String l = "";
    for ( String r : readings ) {
      l = r;
    }
    return l;
  }

  private static String settingReason( String key, String name, String value ) {
    switch ( key ) {
      case "datasource":
        return value.isEmpty() ? null : platform().modelReason( value );
      case "jdbc":
        return value.isEmpty() ? null : platform().urlReason( value );
      case "provider":
        return value.isEmpty() || value.equalsIgnoreCase( "mondrian" ) ? null : "The schema's provider \"" + value + "\" can't be checked";
      default:
        return HARMLESS.contains( key ) ? null : "The schema's connection setting \"" + name + "\" isn't understood, so it can't be checked";
    }
  }

  /** Why a metadata domain's connections can't be used, or null. */
  public static String domainReason( Domain domain ) {
    if ( domain == null || domain.getPhysicalModels() == null ) {
      return null;
    }
    for ( IPhysicalModel m : domain.getPhysicalModels() ) {
      if ( !( m instanceof SqlPhysicalModel ) ) {
        continue;
      }
      SqlDataSource ds = ( (SqlPhysicalModel) m ).getDatasource();
      if ( ds == null || ds.getType() == null ) {
        continue;
      }
      String why;
      switch ( ds.getType() ) {
        case JNDI:
          why = platform().modelReason( ds.getDatabaseName() );
          break;
        case NATIVE: {
          String url;
          try {
            url = nativeUrl.apply( ds );
          } catch ( RuntimeException e ) {
            url = null;
          }
          why = url == null ? "The model's direct connection can't be checked" : platform().urlReason( url );
          break;
        }
        default:
          why = "The model's " + ds.getType() + " connection can't be checked; use a JNDI or direct JDBC connection";
      }
      if ( why != null ) {
        return why;
      }
    }
    return null;
  }

  /** The URL the platform opens for the connection: the connector's own for a connector type, else Kettle's. */
  static String sourceUrl( SqlDataSource ds ) {
    String type = ds.getDialectType();
    return type != null && type.startsWith( CONNECTOR_TYPE ) ? connectorUrl( ds ) : kettleUrl( ds );
  }

  /**
   * A connector connection's URL, built by the installed connector from its template, as the platform's pools open it
   * (CWBA-625). Null when the connector isn't installed or the URL can't be built: such a connection can't be checked
   * and is refused.
   */
  static String connectorUrl( SqlDataSource ds ) {
    IDatabaseDialect dialect = dialects.apply( ds.getDialectType() );
    if ( !( dialect instanceof IConnectorDialect ) ) {
      return null;
    }
    DatabaseConnection c = new DatabaseConnection();
    c.setDatabaseType( dialect.getDatabaseType() );
    c.setAccessType( DatabaseAccessType.NATIVE );
    c.setHostname( ds.getHostname() );
    c.setDatabasePort( ds.getPort() );
    c.setDatabaseName( ds.getDatabaseName() );
    c.setUsername( ds.getUsername() );
    if ( ds.getAttributes() != null ) {
      c.getAttributes().putAll( ds.getAttributes() );
    }
    try {
      return dialect.getURLWithExtraOptions( c );
    } catch ( Exception e ) {
      return null;
    }
  }

  private static IDatabaseDialect platformDialect( String shortName ) {
    IDatabaseDialectService service = org.pentaho.platform.engine.core.system.PentahoSystem.get( IDatabaseDialectService.class );
    if ( service == null || shortName == null ) {
      return null;
    }
    for ( IDatabaseType t : service.getDatabaseTypes() ) {
      if ( shortName.equals( t.getShortName() ) ) {
        return service.getDialect( t );
      }
    }
    return null;
  }

  /** The URL the platform opens for the model: the same conversion, so its extra options and attributes count too. */
  private static String kettleUrl( SqlDataSource ds ) {
    try {
      return org.pentaho.metadata.util.ThinModelConverter.convertToLegacy( "model", ds ).getURL();
    } catch ( Exception e ) {
      throw new IllegalStateException( e );
    }
  }
}
