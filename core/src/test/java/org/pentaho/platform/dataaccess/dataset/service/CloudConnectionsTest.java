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

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.source.CsvSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.CsvStager;
import org.pentaho.platform.dataaccess.dataset.source.DatasetFiles;
import org.pentaho.platform.dataaccess.dataset.source.FileConnectionAccess;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.StagingConfig;
import org.pentaho.platform.dataaccess.dataset.source.StagingSettings;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnections;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudPaths;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-367: administrators make cloud connections in the console and share them; dataset authors use only those shared
 * with them, under their root; secrets are write-only.
 */
public class CloudConnectionsTest {

  private static final String SECRET = "wJalrXUtnFEMI-K7MDENG-bPxRfiCYEXAMPLEKEY";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private Path cloudRoot;
  private final CloudConnections.InMemory stored = new CloudConnections.InMemory();
  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final AtomicReference<Map<String, String>> secretsSeen = new AtomicReference<>();
  private final ObjectMapper mapper = new ObjectMapper();
  private final DatasetJson json = new DatasetJson();

  /** Buckets as local folders: {@code cloud/<bucket>/<path>}. */
  private final class LocalCloud implements CloudFiles {
    private Path dir( Opened c, String folder ) {
      secretsSeen.set( c.secrets );
      return cloudRoot.resolve( c.connection.getBucket() ).resolve( CloudPaths.underRoot( c.connection, folder ) );
    }

    @Override
    public List<RemoteFiles.Found> list( Opened c, String folder, String pattern ) throws IOException {
      java.util.regex.Pattern p = RemoteFiles.glob( pattern );
      try ( Stream<Path> s = Files.list( dir( c, folder ) ) ) {
        List<RemoteFiles.Found> out = new ArrayList<>();
        for ( Path f : s.filter( Files::isRegularFile ).collect( Collectors.toList() ) ) {
          if ( p.matcher( f.getFileName().toString() ).matches() ) {
            out.add( new RemoteFiles.Found( f.getFileName().toString(), Files.getLastModifiedTime( f ).toInstant(), Files.size( f ) ) );
          }
        }
        out.sort( RemoteFiles.NEWEST );
        return out;
      }
    }

    @Override
    public List<String> folders( Opened c, String folder ) throws IOException {
      try ( Stream<Path> s = Files.list( dir( c, folder ) ) ) {
        return s.filter( Files::isDirectory ).map( f -> f.getFileName().toString() ).sorted().collect( Collectors.toList() );
      }
    }

    @Override
    public InputStream open( Opened c, String folder, String name ) throws IOException {
      return Files.newInputStream( dir( c, folder ).resolve( name ) );
    }

    @Override
    public Written write( Opened c, String folder, String name, Path file, String contentType, boolean overwrite ) throws IOException {
      Path to = dir( c, folder ).resolve( name );
      if ( !overwrite && Files.exists( to ) ) {
        throw new AlreadyExists( name );
      }
      Files.createDirectories( to.getParent() );
      Files.copy( file, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING );
      return new Written( name, Files.size( to ) );
    }

    @Override
    public void test( Opened c ) throws IOException {
      if ( !SECRET.equals( c.secrets.get( "secretKey" ) ) ) {
        throw new IOException( "The request signature we calculated does not match (key " + c.secrets.get( "secretKey" ) + ")" );
      }
      if ( !Files.isDirectory( dir( c, "" ) ) ) {
        throw new IOException( "No folder at the connection's root" );
      }
    }
  }

  /** PDI's own connections: one, "etl", that datasets haven't been allowed. */
  private static final class Pdi implements RemoteFiles {
    @Override
    public List<Connection> connections() {
      return List.of( new Connection( "etl", "s3" ) );
    }

    @Override
    public List<Found> list( String connection, String folder, String pattern ) throws IOException {
      throw new IOException( "not used" );
    }

    @Override
    public InputStream open( String connection, String folder, String name ) throws IOException {
      throw new IOException( "not used" );
    }
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:cloud" + UUID.randomUUID(), "SA", "" );
    cloudRoot = folder.newFolder( "cloud" ).toPath();
    Files.createDirectories( cloudRoot.resolve( "data/exports/sales" ) );
    Files.createDirectories( cloudRoot.resolve( "data/private" ) );
    drop( "data/exports/sales/sales-2026-12-01.csv", "region,amount\nEast,10\n", "2026-12-01T06:00:00Z" );
    drop( "data/exports/sales/sales-2026-12-02.csv", "region,amount\nEast,10\nWest,20\n", "2026-12-02T06:00:00Z" );
    drop( "data/private/payroll.csv", "region,amount\nSecret,1\n", "2026-12-02T06:00:00Z" );
    roles.put( "admin", List.of( "Administrator" ) );
    roles.put( "suzy", List.of( "Business Analyst", "Authenticated" ) );
    roles.put( "tiffany", List.of( "Power User", "Authenticated" ) );

    DatasetFiles files = new DatasetFiles( () -> folder.getRoot().toPath().resolve( "uploads" ), 10 * 1024 * 1024 );
    CsvSourceAdapter csv = new CsvSourceAdapter( files::locate, SourceLimits.standard() );
    org.pentaho.platform.dataaccess.dataset.source.ConnectionProvider connections = TestConnections.pooled( db, "Staging" );
    StagingConfig config = new StagingConfig( new StagingSettings.InMemoryStore(), () -> "Staging", () -> null );
    AtomicLong clock = new AtomicLong( 1_800_000_000_000L );
    CsvStager stager = new CsvStager( csv, connections, config::connection, config::schema, 1_000_000, clock::incrementAndGet );
    Path key = folder.getRoot().toPath().resolve( "secrets.key" );
    SourceAdapters sources = new SourceAdapters( List.of( csv ), stager, files ).withStaging( config, connections )
      .withPublisher( new InMemoryModelPublisher() ).withRemote( new Pdi() ).withFileAccess( new FileConnectionAccess.InMemory() )
      .withCloud( stored, new CloudSecrets( () -> key ), new LocalCloud(), u -> roles.getOrDefault( u, List.of() ) )
      .withPrincipals( () -> List.of( "Administrator", "Business Analyst", "Power User", "Report Author" ),
        () -> java.util.stream.IntStream.range( 0, 300 ).mapToObj( i -> "user" + i ).collect( Collectors.toList() ) );
    service = new DatasetService( new InMemoryDatasetStore(), new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true;
      }

      @Override
      public boolean canAdminister() {
        return roles.getOrDefault( user.get(), List.of() ).contains( "Administrator" );
      }

      @Override
      public Viewer viewer() {
        return new Viewer( user.get(), roles.getOrDefault( user.get(), List.of() ), a -> null );
      }
    }, user::get, new InMemoryDatasetSharing( user::get, List::of ), sources );
  }

  @After
  public void tearDown() throws Exception {
    db.close();
  }

  private void drop( String path, String text, String modified ) throws IOException {
    Path f = cloudRoot.resolve( path );
    Files.writeString( f, text );
    Files.setLastModifiedTime( f, FileTime.from( Instant.parse( modified ) ) );
  }

  private CloudConnectionsService.Request s3( String name, List<String> shareWith ) {
    CloudConnectionsService.Request r = new CloudConnectionsService.Request();
    r.name = name;
    r.type = "s3";
    r.settings = new LinkedHashMap<>( Map.of( "auth", "keys", "accessKey", "AKIAEXAMPLE", "region", "us-east-1" ) );
    r.secrets = new LinkedHashMap<>( Map.of( "secretKey", SECRET ) );
    r.bucket = "data";
    r.prefix = "exports";
    r.roles = shareWith;
    return r;
  }

  private DatasetDefinition remote( String connection, String folder ) {
    return json.read( "{\"schemaVersion\":1,\"id\":\"sales\",\"name\":\"Sales\",\"source\":{\"type\":\"FILE\",\"file\":{\"format\":\"CSV\","
      + "\"headerRow\":true,\"remote\":{\"connection\":\"" + connection + "\",\"folder\":\"" + folder + "\",\"pattern\":\"sales-*.csv\"}}},"
      + "\"columns\":[{\"name\":\"region\",\"sourceName\":\"region\",\"type\":\"STRING\"},{\"name\":\"amount\",\"sourceName\":\"amount\","
      + "\"type\":\"DECIMAL\"}]}" );
  }

  private static DatasetApiException refused( Runnable r ) {
    try {
      r.run();
    } catch ( DatasetApiException e ) {
      return e;
    }
    fail( "expected a refusal" );
    return null;
  }

  @Test
  public void anAdministratorMakesTestsAndSharesAConnectionWhoseSecretIsNeverShown() throws Exception {
    // AC1: create, test, share, without PDI.
    assertNull( service.cloud().test( null, s3( "Sales bucket", List.of() ) ) );
    CloudConnectionsService.AdminView v = service.cloud().create( s3( "Sales bucket", List.of( "Business Analyst" ) ) );
    assertEquals( Map.of( "secretKey", true, "sessionToken", false ), v.secrets );
    assertEquals( "admin", v.createdBy );

    // AC4: the secret is in no answer, and stored only encrypted.
    String listed = mapper.writeValueAsString( service.cloud().list() );
    assertFalse( listed, listed.contains( SECRET ) );
    String atRest = mapper.writeValueAsString( stored.get() );
    assertFalse( atRest, atRest.contains( SECRET ) );
    assertTrue( atRest, atRest.contains( CloudSecrets.PREFIX ) );

    // Editing without the secret keeps it; a wrong one fails the test, and the error doesn't repeat it.
    CloudConnectionsService.Request edit = new CloudConnectionsService.Request();
    edit.settings = Map.of( "region", "us-east-2" );
    edit.secrets = null;
    service.cloud().update( v.id, edit );
    assertNull( service.cloud().test( v.id, null ) );
    assertEquals( SECRET, secretsSeen.get().get( "secretKey" ) );
    CloudConnectionsService.Request wrong = new CloudConnectionsService.Request();
    wrong.secrets = Map.of( "secretKey", "not-the-secret-123" );
    String error = service.cloud().test( v.id, wrong );
    assertNotNull( error );
    assertFalse( error, error.contains( "not-the-secret-123" ) );

    // Nobody else administers them.
    user.set( "suzy" );
    assertEquals( 403, refused( () -> service.cloud().list() ).getCode().getStatus() );
    assertEquals( 403, refused( () -> service.cloud().create( s3( "Mine", List.of() ) ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> service.cloud().test( v.id, null ) ).getCode().getStatus() );
  }

  @Test
  public void onlyThoseItIsSharedWithUseItAndOnlyUnderItsRoot() throws Exception {
    user.set( "admin" );
    service.cloud().create( s3( "Sales bucket", List.of( "Business Analyst" ) ) );
    service.cloud().create( s3( "Finance", List.of() ) );

    // AC2: a Business Analyst sees the shared one (by name and type only), browses under the prefix, and builds a dataset.
    user.set( "suzy" );
    assertEquals( List.of( "Sales bucket" ), service.fileConnections().stream().map( c -> c.name ).collect( Collectors.toList() ) );
    assertEquals( List.of( "sales" ), service.remoteFolders( "Sales bucket", "" ) );
    assertEquals( "sales-2026-12-02.csv", service.remoteFiles( "Sales bucket", "sales", "*.csv" ).get( 0 ).name );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    DatasetService.Pulled p = service.pull( "sales", s.getVersion(), false );
    assertEquals( "sales-2026-12-02.csv", p.file.getName() );
    assertFalse( json.write( p.dataset.getDefinition() ).contains( SECRET ) );

    // AC5: nothing outside the root, however it is written.
    for ( String escape : List.of( "../private", "..", "/private", "%2e%2e/private", "sales/../../private", "${x}" ) ) {
      DatasetApiException e = refused( () -> service.remoteFiles( "Sales bucket", escape, null ) );
      assertEquals( escape, 403, e.getCode().getStatus() );
    }

    // AC3: an unshared connection isn't listed, and naming it directly is refused.
    assertEquals( 403, refused( () -> service.remoteFiles( "Finance", "", null ) ).getCode().getStatus() );
    user.set( "tiffany" );
    assertEquals( List.of(), service.fileConnections() );
    assertEquals( 403, refused( () -> service.remoteFiles( "Sales bucket", "sales", null ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> service.remoteFolders( "Sales bucket", "" ) ).getCode().getStatus() );
    // A PDI connection nobody allowed stays refused too.
    assertEquals( 403, refused( () -> service.remoteFiles( "etl", "", null ) ).getCode().getStatus() );
  }

  @Test
  public void revokingAccessStopsTheOwnersDatasetsFromFetchingAndDeleteAsksFirst() throws Exception {
    CloudConnectionsService.AdminView v = service.cloud().create( s3( "Sales bucket", List.of( "Business Analyst" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    s = service.pull( "sales", s.getVersion(), false ).dataset;

    // Fail closed: the role is removed, so suzy's dataset no longer fetches, even when an administrator runs it.
    user.set( "admin" );
    CloudConnectionsService.Request unshare = new CloudConnectionsService.Request();
    unshare.roles = List.of();
    service.cloud().update( v.id, unshare );
    String version = s.getVersion();
    DatasetApiException e = refused( () -> service.pull( "sales", version, false ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertTrue( e.getMessage(), e.getMessage().contains( "its owner, suzy, may no longer use" ) );
    user.set( "suzy" );
    assertTrue( refused( () -> service.pull( "sales", version, false ) ).getMessage().contains( "isn't shared with you" ) );

    // Shared with suzy by name: it works again.
    user.set( "admin" );
    CloudConnectionsService.Request share = new CloudConnectionsService.Request();
    share.users = List.of( "suzy" );
    service.cloud().update( v.id, share );
    user.set( "suzy" );
    s = service.pull( "sales", version, false ).dataset;

    // AC6: delete lists the datasets that read from it, and asks first; a rename is refused while they do.
    user.set( "admin" );
    assertEquals( List.of( "sales" ), service.cloud().usage( "Sales bucket" ).stream().map( u -> u.id ).collect( Collectors.toList() ) );
    DatasetApiException inUse = refused( () -> service.cloud().delete( v.id, false ) );
    assertEquals( 409, inUse.getCode().getStatus() );
    assertEquals( "datasets.sales", inUse.getProblems().get( 0 ).getPath() );
    CloudConnectionsService.Request rename = new CloudConnectionsService.Request();
    rename.name = "Renamed";
    assertEquals( 409, refused( () -> service.cloud().update( v.id, rename ) ).getCode().getStatus() );
    service.cloud().delete( v.id, true );
    String after = s.getVersion();
    assertTrue( refused( () -> service.pull( "sales", after, false ) ).getMessage().contains( "no cloud or file connection named \"Sales bucket\" any more" ) );
  }

  @Test
  public void sharedWithIsPickedFromTheServersListsOrTyped() {
    // CWBA-376: roles and users searched on the server, a page at a time
    CloudConnectionsService.Principals r = service.cloud().principals( "roles", "an", null );
    assertEquals( List.of( "Business Analyst" ), r.names );
    CloudConnectionsService.Principals u = service.cloud().principals( "users", "USER1", 5 );
    assertEquals( 5, u.names.size() );
    assertTrue( u.more );
    assertTrue( u.names.stream().allMatch( n -> n.startsWith( "user1" ) ) );
    assertEquals( "kind", refused( () -> service.cloud().principals( "groups", "", null ) ).getPath() );
    // a typed name the server doesn't list is kept, with a warning (an SSO user who hasn't signed in yet)
    CloudConnectionsService.Request req = s3( "Shared", List.of( "Business Analyst", "Okta Finance" ) );
    req.users = List.of( "user7", "alice@example.com" );
    CloudConnectionsService.AdminView v = service.cloud().create( req );
    assertEquals( List.of( "Business Analyst", "Okta Finance" ), v.roles );
    assertEquals( List.of( "user7", "alice@example.com" ), v.users );
    assertEquals( 2, v.warnings.size() );
    assertTrue( v.warnings.get( 0 ), v.warnings.get( 0 ).contains( "Okta Finance" ) );
    assertTrue( v.warnings.get( 1 ), v.warnings.get( 1 ).contains( "alice@example.com" ) );
    // known names only: no warnings
    req.roles = List.of( "Power User" );
    req.users = List.of( "user7" );
    assertNull( service.cloud().update( v.id, req ).warnings );
    // only administrators search
    user.set( "suzy" );
    roles.put( "suzy", List.of( "Power User" ) );
    assertThrows( DatasetApiException.class, () -> service.cloud().principals( "users", "", null ) );
  }

  @Test
  public void scheduledOutputGoesOnlyWhereAllowedSharedAndUnderTheRoot() throws Exception {
    // CWBA-377: off by default; an administrator allows it per connection
    roles.put( "pat", List.of( "Business Analyst" ) );
    roles.put( "suzy", List.of( "Power User" ) );
    CloudConnectionsService.AdminView v = service.cloud().create( s3( "Reports bucket", List.of( "Business Analyst" ) ) );
    assertFalse( v.allowOutput );
    CloudConnectionsService cloud = service.cloud();
    assertEquals( CloudConnectionsService.OutputCheck.OUTPUT_NOT_ALLOWED, cloud.checkOutput( v.id, "reports/daily", "pat" ) );
    CloudConnectionsService.Request allow = s3( "Reports bucket", List.of( "Business Analyst" ) );
    allow.secrets = null;
    allow.allowOutput = true;
    assertTrue( cloud.update( v.id, allow ).allowOutput );
    assertEquals( CloudConnectionsService.OutputCheck.OK, cloud.checkOutput( v.id, "reports/daily", "pat" ) );
    assertEquals( CloudConnectionsService.OutputCheck.OK, cloud.checkOutput( v.id, "", "pat" ) );
    assertEquals( CloudConnectionsService.OutputCheck.NOT_SHARED, cloud.checkOutput( v.id, "reports", "suzy" ) );
    assertEquals( CloudConnectionsService.OutputCheck.NO_CONNECTION, cloud.checkOutput( "nope", "reports", "pat" ) );
    for ( String bad : List.of( "../up", "/abs", "a\\b", "a/%2e%2e", "${x}" ) ) {
      assertEquals( bad, CloudConnectionsService.OutputCheck.BAD_PATH, cloud.checkOutput( v.id, bad, "pat" ) );
    }

    // what the schedule dialog lists: for the caller; another owner only for administrators
    user.set( "pat" );
    assertEquals( List.of( "Reports bucket" ), service.cloud().outputTargets( null ).stream().map( t -> t.name ).collect( Collectors.toList() ) );
    assertEquals( "forbidden", refused( () -> service.cloud().outputTargets( "suzy" ) ).getCode().name().toLowerCase() );
    user.set( "suzy" );
    assertTrue( service.cloud().outputTargets( null ).isEmpty() );
    assertEquals( "id", refused( () -> service.cloud().outputFolders( v.id, "", null ) ).getPath() );
    user.set( "admin" );
    assertEquals( 1, service.cloud().outputTargets( "pat" ).size() );

    // a run writes under the root, never replaces unless asked, and is checked again each time
    Path out = Files.createTempFile( "report", ".pdf" );
    Files.writeString( out, "%PDF-1.7 one" );
    CloudFiles.Written w = service.cloud().writeOutput( v.id, "reports/daily/sales.pdf", "pat", "Daily sales", out, false );
    assertEquals( "sales.pdf", w.key );
    Path landed = cloudRoot.resolve( "data/exports/reports/daily/sales.pdf" );
    assertEquals( "%PDF-1.7 one", Files.readString( landed ) );
    assertThrows( CloudFiles.AlreadyExists.class, () -> service.cloud().writeOutput( v.id, "reports/daily/sales.pdf", "pat", "Daily sales", out, false ) );
    Files.writeString( out, "%PDF-1.7 two" );
    service.cloud().writeOutput( v.id, "reports/daily/sales.pdf", "pat", "Daily sales", out, true );
    assertEquals( "%PDF-1.7 two", Files.readString( landed ) );
    assertThrows( IOException.class, () -> service.cloud().writeOutput( v.id, "../escape.pdf", "pat", "Daily sales", out, true ) );

    // through the platform's hook: the stream uploads on close; an existing object is refused up front
    org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget target =
      new org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget( () -> service.cloud() );
    assertEquals( "OK", target.check( v.id, "reports/daily", "pat" ) );
    assertEquals( "Reports bucket", target.describe( v.id ) );
    try ( java.io.OutputStream o = target.open( v.id, "reports/daily/stream.csv", "pat", "Daily sales", false ) ) {
      o.write( "a,b\n1,2\n".getBytes( java.nio.charset.StandardCharsets.UTF_8 ) );
    }
    assertEquals( "a,b\n1,2\n", Files.readString( cloudRoot.resolve( "data/exports/reports/daily/stream.csv" ) ) );
    assertThrows( java.nio.file.FileAlreadyExistsException.class, () -> target.open( v.id, "reports/daily/stream.csv", "pat", "Daily sales", false ) );

    // revoked: the next run fails with the reason and writes nothing
    roles.put( "pat", List.of() );
    IOException revoked = assertThrows( IOException.class, () -> target.open( v.id, "reports/daily/later.pdf", "pat", "Daily sales", true ).close() );
    assertTrue( revoked.getMessage(), revoked.getMessage().contains( "isn't shared with pat" ) );
    assertFalse( Files.exists( cloudRoot.resolve( "data/exports/reports/daily/later.pdf" ) ) );
    assertEquals( "application/pdf", CloudConnectionsService.contentType( "x.PDF" ) );
    assertEquals( "application/octet-stream", CloudConnectionsService.contentType( "x" ) );
    Files.deleteIfExists( out );
  }

  @Test
  public void requestsAreChecked() {
    // A PDI connection's name can't be reused, nor another cloud connection's.
    assertEquals( "name", refused( () -> service.cloud().create( s3( "ETL", List.of() ) ) ).getPath() );
    service.cloud().create( s3( "Sales bucket", List.of() ) );
    assertEquals( "name", refused( () -> service.cloud().create( s3( "sales BUCKET", List.of() ) ) ).getPath() );
    CloudConnectionsService.Request r = s3( "Other", List.of() );
    r.prefix = "../x";
    assertEquals( "prefix", refused( () -> service.cloud().create( r ) ).getPath() );
    CloudConnectionsService.Request noSecret = s3( "Other", List.of() );
    noSecret.secrets = Map.of();
    assertEquals( "secrets.secretKey", refused( () -> service.cloud().create( noSecret ) ).getPath() );
    CloudConnectionsService.Request iam = s3( "Role", List.of() );
    iam.settings = Map.of( "auth", "iam" );
    CloudConnectionsService.AdminView v = service.cloud().create( iam );
    assertEquals( Map.of(), stored.byId( v.id ).get().getSecrets() );
    CloudConnectionsService.Request gcs = s3( "Google", List.of() );
    gcs.type = "gcs";
    // CWBA-376: every provider is offered (its own SDK); a Google connection needs its service account key
    gcs.settings = Map.of();
    gcs.secrets = Map.of();
    assertEquals( "secrets.serviceAccountKey", refused( () -> service.cloud().create( gcs ) ).getPath() );
    assertEquals( List.of( "s3", "azure", "gcs" ), service.cloud().types().stream().map( t -> t.key ).toList() );
    CloudConnectionsService.Request endpoint = s3( "Minio", List.of() );
    endpoint.settings = Map.of( "auth", "keys", "accessKey", "a", "endpoint", "file:///etc" );
    assertEquals( "settings.endpoint", refused( () -> service.cloud().create( endpoint ) ).getPath() );
  }
}
