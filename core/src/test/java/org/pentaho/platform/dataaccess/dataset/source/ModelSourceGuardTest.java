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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.metadata.model.Domain;
import org.pentaho.metadata.model.SqlDataSource;
import org.pentaho.metadata.model.SqlPhysicalModel;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Hand-imported models (analysis schemas, metadata domains) can't read the platform's own databases either. */
public class ModelSourceGuardTest {
  private Connection hibernate;
  private Connection sample;
  private String hibernateUrl;

  @Before
  public void setUp() throws Exception {
    hibernateUrl = "jdbc:hsqldb:mem:hib" + UUID.randomUUID();
    hibernate = DriverManager.getConnection( hibernateUrl, "SA", "" );
    sample = DriverManager.getConnection( "jdbc:hsqldb:mem:sample" + UUID.randomUUID(), "SA", "" );
    ConnectionProvider raw = name -> {
      switch ( name ) {
        case "Hibernate":
        case "Lookup":
          return TestConnections.pooled( hibernate, name ).open( name );
        case "SampleData":
          return TestConnections.pooled( sample, name ).open( name );
        default:
          throw new java.util.NoSuchElementException( name );
      }
    };
    ModelSourceGuard.use( new InternalDatabases( raw, () -> "Hibernate", System::currentTimeMillis ) );
  }

  @After
  public void tearDown() throws Exception {
    ModelSourceGuard.use( null );
    ModelSourceGuard.nativeUrl = ds -> null;
    hibernate.close();
    sample.close();
  }

  private static Domain domain( SqlDataSource ds ) {
    SqlPhysicalModel m = new SqlPhysicalModel();
    m.setDatasource( ds );
    Domain d = new Domain();
    d.addPhysicalModel( m );
    return d;
  }

  private static SqlDataSource ds( SqlDataSource.DataSourceType type, String name ) {
    SqlDataSource ds = new SqlDataSource();
    ds.setType( type );
    ds.setDatabaseName( name );
    return ds;
  }

  @Test
  public void anAnalysisSchemaOnAnInternalDatabaseIsRefused() {
    assertNotNull( ModelSourceGuard.mondrianReason( "Datasource=Hibernate;EnableXmla=false;overwrite=true" ) );
    assertNotNull( ModelSourceGuard.mondrianReason( "DataSource=\"java:comp/env/jdbc/QUARTZ\"" ) );
    assertNotNull( "an alias of the same database", ModelSourceGuard.mondrianReason( "Datasource=Lookup" ) );
    assertNotNull( "a direct connection to it", ModelSourceGuard.mondrianReason( "Jdbc=" + hibernateUrl + ";JdbcDrivers=org.hsqldb.jdbcDriver" ) );
    assertNull( ModelSourceGuard.mondrianReason( "Datasource=SampleData;EnableXmla=true" ) );
    assertNull( ModelSourceGuard.mondrianReason( null ) );
  }

  @Test
  public void aMetadataDomainOnAnInternalDatabaseIsRefused() {
    assertNotNull( ModelSourceGuard.domainReason( domain( ds( SqlDataSource.DataSourceType.JNDI, "Hibernate" ) ) ) );
    assertNotNull( ModelSourceGuard.domainReason( domain( ds( SqlDataSource.DataSourceType.JNDI, "jackrabbit" ) ) ) );
    assertNotNull( ModelSourceGuard.domainReason( domain( ds( SqlDataSource.DataSourceType.JNDI, "Lookup" ) ) ) );
    ModelSourceGuard.nativeUrl = ds -> hibernateUrl;
    assertNotNull( "a direct connection to Hibernate's database",
      ModelSourceGuard.domainReason( domain( ds( SqlDataSource.DataSourceType.NATIVE, "hibernate" ) ) ) );
    ModelSourceGuard.nativeUrl = ds -> null;
    assertNotNull( "one that can't be checked", ModelSourceGuard.domainReason( domain( ds( SqlDataSource.DataSourceType.NATIVE, "x" ) ) ) );
    assertNotNull( ModelSourceGuard.domainReason( domain( ds( SqlDataSource.DataSourceType.ODBC, "dsn" ) ) ) );
    assertNull( ModelSourceGuard.domainReason( domain( ds( SqlDataSource.DataSourceType.JNDI, "SampleData" ) ) ) );
  }

  /** Review of 12fe2e17: read the settings as Mondrian does, quotes and all. */
  /** CWBA-625: a connector plugin's connection is checked on the URL its connector builds. */
  @Test
  public void aConnectorConnectionIsCheckedOnItsConnectorsUrl() throws Exception {
    org.pentaho.platform.engine.services.connection.datasource.dbcp.IConnectorDialect h2 =
      org.mockito.Mockito.mock( org.pentaho.platform.engine.services.connection.datasource.dbcp.IConnectorDialect.class );
    org.mockito.Mockito.when( h2.getURLWithExtraOptions( org.mockito.ArgumentMatchers.any() ) ).thenAnswer( a -> {
      org.pentaho.database.model.IDatabaseConnection c = a.getArgument( 0 );
      return "internal".equals( c.getDatabaseName() ) ? hibernateUrl : "jdbc:h2:tcp://db.example.com/" + c.getDatabaseName();
    } );
    ModelSourceGuard.dialects = type -> "CONNECTOR_H2".equals( type ) ? h2 : null;
    ModelSourceGuard.nativeUrl = ModelSourceGuard::sourceUrl;
    try {
      SqlDataSource own = ds( SqlDataSource.DataSourceType.NATIVE, "internal" );
      own.setDialectType( "CONNECTOR_H2" );
      assertNotNull( "a connector connection to the platform's own database",
        ModelSourceGuard.domainReason( domain( own ) ) );

      SqlDataSource sales = ds( SqlDataSource.DataSourceType.NATIVE, "sales" );
      sales.setDialectType( "CONNECTOR_H2" );
      assertEquals( "jdbc:h2:tcp://db.example.com/sales", ModelSourceGuard.sourceUrl( sales ) );

      // a connector that isn't installed: its connection can't be checked, so it is refused
      SqlDataSource gone = ds( SqlDataSource.DataSourceType.NATIVE, "sales" );
      gone.setDialectType( "CONNECTOR_GONE" );
      assertNull( ModelSourceGuard.sourceUrl( gone ) );
      assertNotNull( ModelSourceGuard.domainReason( domain( gone ) ) );

      // the connector can't build the URL: refused too
      org.mockito.Mockito.doThrow( new org.pentaho.database.DatabaseDialectException( "no host" ) )
        .when( h2 ).getURLWithExtraOptions( org.mockito.ArgumentMatchers.any() );
      assertNotNull( ModelSourceGuard.domainReason( domain( sales ) ) );
    } finally {
      ModelSourceGuard.dialects = type -> null;
    }
  }

  @Test
  public void quotedAndRepeatedSettingsAreReadAsMondrianReadsThem() {
    for ( String p : new String[] {
      "DataSource='Hibernate'",
      "DataSource=\"Hibernate\"",
      "DataSource=&quot;Hibernate&quot;",
      "datasource='hibernate';EnableXmla=true",
      "DATASOURCE=Lookup",
      "DataSource=SampleData;DataSource='Hibernate'",
      "DataSource='Hiber''nate'",
      "Jdbc='" + hibernateUrlForTest() + "'",
      "Jdbc=\"" + hibernateUrlForTest() + ";shutdown=true\"",
      "Provider=xmla;DataSource=SampleData",
      "DataSourceName=Hibernate",
      "DataSource='Nowhere'" } ) {
      assertNotNull( p, ModelSourceGuard.mondrianReason( p ) );
    }
    // a ";" inside quotes stays in the value: one connection, SampleData's, is all it names
    assertNull( ModelSourceGuard.mondrianReason( "DataSource=SampleData;Locale='en;US';EnableXmla=false;overwrite=true;retainInlineAnnotations=true" ) );
    assertNull( ModelSourceGuard.mondrianReason( "DataSource=\"SampleData\";Provider=mondrian" ) );
  }

  private String hibernateUrlForTest() {
    return hibernateUrl;
  }

  @Test
  public void addressesThatCantBeReadCompletelyAreRefused() {
    for ( String url : new String[] { "jdbc:mysql://localhost,localhost/hibernate", "jdbc:mysql://address=(host=localhost)(port=3306)/hibernate",
      "jdbc:postgresql://db1:5432,db2:5432/hibernate", "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(HOST=localhost)(PORT=1521)))", "jdbc:odd" } ) {
      assertNotNull( url, ModelSourceGuard.mondrianReason( "Jdbc='" + url + "'" ) );
    }
    assertNull( ModelSourceGuard.mondrianReason( "Jdbc='jdbc:postgresql://warehouse.example.com:5432/sales'" ) );
  }

  // ------------------------------------------------------------------------------------------------
  // The settings as the platform reads them

  /** The platform's own importer, answering what it would store for these parameters. */
  private static final class Importer extends org.pentaho.platform.plugin.services.importer.MondrianImportHandler {
    Importer() {
      super( java.util.List.of(), org.mockito.Mockito.mock( org.pentaho.platform.plugin.action.mondrian.catalog.IMondrianCatalogService.class ) );
    }

    String stored( String parameters ) throws Exception {
      return createCatalogObject( "c", false, new org.pentaho.platform.plugin.services.importer.RepositoryFileImportBundle.Builder().name( "c" )
        .input( new java.io.ByteArrayInputStream( new byte[ 0 ] ) ).charSet( "UTF-8" ).hidden( false ).withParam( "parameters", parameters )
        .withParam( "domain-id", "c" ).build() ).getDataSourceInfo();
    }
  }

  /** Every connection the stored settings name, read as they are and decoded up to three times. */
  private static java.util.Set<String> connections( String stored ) {
    java.util.Set<String> out = new java.util.TreeSet<>();
    String s = stored;
    for ( int i = 0; i < 4; i++ ) {
      try {
        mondrian.olap.Util.PropertyList l = mondrian.olap.Util.parseConnectString( s );
        for ( String key : new String[] { "DataSource", "Jdbc" } ) {
          if ( l.get( key ) != null && !l.get( key ).isEmpty() ) {
            out.add( l.get( key ).trim() );
          }
        }
      } catch ( RuntimeException unreadable ) {
        // this reading opens nothing
      }
      s = org.apache.commons.text.StringEscapeUtils.unescapeXml( s );
    }
    return out;
  }

  @Test
  public void settingsAreReadAsTheyWereSentToo() {
    assertNotNull( ModelSourceGuard.mondrianReason( "Locale=&quot;DataSource=Hibernate;Role=&quot;" ) );
    assertNotNull( ModelSourceGuard.mondrianReason( "Locale=&quot;Jdbc=" + hibernateUrl + ";Role=&quot;" ) );
    assertNotNull( "settings that can't be parsed", ModelSourceGuard.mondrianReason( "DataSource='SampleData" ) );
    assertNotNull( ModelSourceGuard.mondrianReason( "DataSource=\"SampleData\"x;Role=a" ) );
  }

  @Test
  public void settingsAreCheckedAsTheyAreReadBack() {
    for ( String p : new String[] { "DataSource=SampleData;Locale='a&quot;;DataSource=Hibernate;Role=&quot;b'",
      "DataSource=SampleData;Locale='a\";DataSource=Hibernate;Role=\"b'", "DataSource=SampleData;Locale='a&#34;;DataSource=Hibernate;Role=&#34;b'",
      "DataSource=SampleData;Locale='a&amp;quot;;DataSource=Hibernate;Role=&amp;quot;b'", "DataSource=SampleData;Locale='a\"';Role=';DataSource=Hibernate;'",
      "DataSource='Hiber\uFFFEnate'", "DataSource='Hibern&#97;te'", "Jdbc='" + hibernateUrl.replace( "mem:hib", "mem:hi\uFFFEb" ) + "'" } ) {
      assertNotNull( p, ModelSourceGuard.mondrianReason( p ) );
    }
  }

  @Test
  public void whatTheConsoleAndThePublishingToolsSendStillWorks() {
    for ( String p : new String[] { "Datasource=\"SampleData\";overwrite=false", ";overwrite=false;DataSource=SampleData", "DataSource=SampleData;EnableXmla=true;overwrite=true",
      "Datasource=SampleData;retainInlineAnnotations=true", "Provider=Mondrian;DataSource=SampleData",
      // the settings as the edit dialog gets them and sends them back
      "DataSource=\"SampleData\";EnableXmla=\"false\";Provider=\"mondrian\";overwrite=\"true\";",
      "DataSource=SampleData;Role=\"Sales; North\";overwrite=true", "DataSource=SampleData;Role=\"the &quot;North&quot; role\";overwrite=true",
      "DataSource=SampleData;DynamicSchemaProcessor=mondrian.i18n.LocalizingDynamicSchemaProcessor;UseContentChecksum=true" } ) {
      assertNull( p, ModelSourceGuard.mondrianReason( p ) );
    }
  }

  /** Settings made of every piece that matters, against the platform's importer: what passes names only what may be read. */
  @Test
  public void whateverPassesNamesNoOtherConnectionHoweverItIsRead() throws Exception {
    String[] pieces = { "DataSource", "Locale", "Role", "JdbcUser", "=", "=", "=", ";", ";", ";", "\"", "'", "&quot;", "&quot;", "&#34;", "&amp;", "&apos;",
      " ", "SampleData", "SampleData", "Hibernate", "a", "\uFFFE" };
    java.util.Random random = new java.util.Random( 41 );
    Importer importer = new Importer();
    int passed = 0;
    for ( int i = 0; i < 60_000; i++ ) {
      StringBuilder b = new StringBuilder( random.nextBoolean() ? "DataSource=SampleData;Locale=" : "" );
      for ( int n = 3 + random.nextInt( 14 ); n > 0; n-- ) {
        b.append( pieces[ random.nextInt( pieces.length ) ] );
      }
      String p = b.toString();
      if ( ModelSourceGuard.mondrianReason( p ) != null ) {
        continue;
      }
      passed++;
      java.util.Set<String> named = connections( importer.stored( p ) );
      named.remove( "SampleData" );
      assertEquals( p, java.util.Set.of(), named );
    }
    assertTrue( "enough settings passed to mean something: " + passed, passed > 500 );
  }

  @Test
  public void aDirectConnectionIsTheOneThePlatformBuilds() {
    ModelSourceGuard.nativeUrl = serverUrl;
    SqlDataSource ds = ds( SqlDataSource.DataSourceType.NATIVE, "hibernate" );
    ds.setDialectType( "GENERIC" );
    ds.getAttributes().put( "CUSTOM_URL", hibernateUrl );
    assertNotNull( ModelSourceGuard.domainReason( domain( ds ) ) );
    ds.getAttributes().put( "CUSTOM_URL", "jdbc:postgresql://warehouse.example.com/sales" );
    assertNull( "its address is in an attribute", ModelSourceGuard.domainReason( domain( ds ) ) );
  }

  private static final java.util.function.Function<SqlDataSource, String> serverUrl = ModelSourceGuard.nativeUrl;
}
