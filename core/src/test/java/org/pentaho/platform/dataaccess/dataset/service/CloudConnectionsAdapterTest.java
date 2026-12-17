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

import io.github.rmansoor.vfs.VfsProvider;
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
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.dataaccess.vfs.MemoryProvider;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionAdmin;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionStore;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * What datasets and scheduled output still call (CWBA-367, CWBA-376, CWBA-377), now answered by the VFS connections
 * service (CWBA-392): the same behaviour through {@code DatasetService}, with the same messages, on the new store.
 */
public class CloudConnectionsAdapterTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private final MemoryProvider memory = new MemoryProvider();
  private final VfsConnectionStore.InMemory stored = new VfsConnectionStore.InMemory();
  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final DatasetJson json = new DatasetJson();

  /** PDI's own connections: one, "etl", that datasets haven't been allowed. */
  private static final class Pdi implements RemoteFiles {
    @Override
    public List<RemoteFiles.Connection> connections() {
      return List.of( new RemoteFiles.Connection( "etl", "s3" ) );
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

  private void drop( String key, String text, String modified ) {
    memory.objects.put( key, text.getBytes( StandardCharsets.UTF_8 ) );
    memory.modified.put( key, Instant.parse( modified ) );
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:cloud" + UUID.randomUUID(), "SA", "" );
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
      .withVfs( stored, new CloudSecrets( () -> key ), () -> List.<VfsProvider>of( memory ), u -> roles.getOrDefault( u, List.of() ) )
      .withPrincipals( () -> List.of( "Administrator", "Business Analyst", "Power User", "Report Author" ), () -> List.of( "suzy", "tiffany", "pat" ) );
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

  private static VfsConnectionAdmin.ShareView share( String kind, String name, String... access ) {
    VfsConnectionAdmin.ShareView s = new VfsConnectionAdmin.ShareView();
    s.kind = kind;
    s.name = name;
    s.access = Set.of( access );
    return s;
  }

  private VfsConnectionAdmin.Request mem( String name, VfsConnectionAdmin.ShareView... shares ) {
    VfsConnectionAdmin.Request r = new VfsConnectionAdmin.Request();
    r.name = name;
    r.type = "mem";
    r.settings = new LinkedHashMap<>( Map.of( "auth", "keys", "accessKey", "AKIAEXAMPLE", "region", "us-east-1" ) );
    r.secrets = new LinkedHashMap<>( Map.of( "secretKey", MemoryProvider.GOOD_SECRET ) );
    r.container = "data";
    r.prefix = "exports";
    r.shares = List.of( shares );
    return r;
  }

  private DatasetDefinition remote( String connection, String folder ) {
    return json.read( "{\"schemaVersion\":1,\"id\":\"sales\",\"name\":\"Sales\",\"source\":{\"type\":\"FILE\",\"file\":{\"format\":\"CSV\","
      + "\"headerRow\":true,\"remote\":{\"connection\":\"" + connection + "\",\"folder\":\"" + folder + "\",\"pattern\":\"sales-*.csv\"}}},"
      + "\"columns\":[{\"name\":\"region\",\"sourceName\":\"region\",\"type\":\"STRING\"},{\"name\":\"amount\",\"sourceName\":\"amount\","
      + "\"type\":\"DECIMAL\"}]}" );
  }

  @Test
  public void aFolderNotThereYetIsNotFoundButAMissingBucketStaysAFailure() throws Exception {
    roles.put( "pat", List.of( "Business Analyst" ) );
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Reports bucket", share( "role", "Business Analyst", "READ",
      "SCHEDULED_OUTPUT" ) ) );
    user.set( "pat" );

    // the stores' words for a folder that isn't there: the first run creates it, so the dialog can still offer it
    for ( String missing : List.of( "There is no folder reports/daily.", "There is nothing at reports/daily." ) ) {
      memory.listFailure = new io.github.rmansoor.vfs.VfsException.NotFound( missing );
      DatasetApiException e = refused( () -> service.cloud().outputFolders( v.id, "reports/daily", null ) );
      assertEquals( missing, DatasetApiException.Code.NOT_FOUND, e.getCode() );
      assertEquals( "folder", e.getPath() );
      assertTrue( e.getMessage(), e.getMessage().contains( "reports/daily" ) );
    }

    // a bucket or container that isn't there is not found too, but a run can't create it: still a failure
    for ( String missing : List.of( "The bucket does not exist.", "The container does not exist." ) ) {
      memory.listFailure = new io.github.rmansoor.vfs.VfsException.NotFound( missing );
      DatasetApiException e = refused( () -> service.cloud().outputFolders( v.id, "reports/daily", null ) );
      assertEquals( missing, DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
      assertEquals( "folder", e.getPath() );
    }

    // anything else the store reports stays a failure
    memory.listFailure = new io.github.rmansoor.vfs.VfsException.Unavailable( "The store is down." );
    assertEquals( DatasetApiException.Code.SOURCE_FAILED, refused( () -> service.cloud().outputFolders( v.id, "", null ) ).getCode() );

    memory.listFailure = null;
    assertEquals( List.of(), service.cloud().outputFolders( v.id, "reports/daily", null ) );
  }

  @Test
  public void theFoldersEndpointSaysWhenAFolderIsNotThereYet() throws Exception {
    com.fasterxml.jackson.databind.JsonNode get;
    try ( InputStream in = getClass().getResourceAsStream( "/org/pentaho/platform/dataaccess/dataset/api/openapi.json" ) ) {
      get = new com.fasterxml.jackson.databind.ObjectMapper().readTree( in ).path( "paths" )
        .path( "/data-access/api/v2/cloud-output/targets/{id}/folders" ).path( "get" );
    }
    String description = get.path( "description" ).asText();
    assertTrue( description, description.contains( "isn't there yet answers 404" ) );
    assertTrue( description, description.contains( "bucket or container that isn't there answers 422" ) );
    assertTrue( get.path( "responses" ).path( "404" ).path( "description" ).asText().contains( "the folder isn't there yet" ) );
    assertTrue( get.path( "responses" ).path( "422" ).path( "description" ).asText().contains( "bucket or container" ) );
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
  public void onlyThoseItIsSharedWithUseItAndOnlyUnderItsRoot() throws Exception {
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    service.vfsAdmin().create( mem( "Finance" ) );

    // a Business Analyst sees the shared one (by name and type only), browses under the prefix, and builds a dataset
    user.set( "suzy" );
    assertEquals( List.of( "Sales bucket" ), service.fileConnections().stream().map( c -> c.name ).collect( Collectors.toList() ) );
    assertEquals( List.of( "sales" ), service.remoteFolders( "Sales bucket", "" ) );
    assertEquals( "sales-2026-12-02.csv", service.remoteFiles( "Sales bucket", "sales", "*.csv" ).get( 0 ).name );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    DatasetService.Pulled p = service.pull( "sales", s.getVersion(), false );
    assertEquals( "sales-2026-12-02.csv", p.file.getName() );
    assertFalse( json.write( p.dataset.getDefinition() ).contains( MemoryProvider.GOOD_SECRET ) );

    // nothing outside the root, however it is written
    for ( String escape : List.of( "../private", "..", "/private", "%2e%2e/private", "sales/../../private", "${x}" ) ) {
      DatasetApiException e = refused( () -> service.remoteFiles( "Sales bucket", escape, null ) );
      assertEquals( escape, 403, e.getCode().getStatus() );
    }

    // an unshared connection isn't listed, and naming it directly is refused
    assertEquals( 403, refused( () -> service.remoteFiles( "Finance", "", null ) ).getCode().getStatus() );
    user.set( "tiffany" );
    assertEquals( List.of(), service.fileConnections() );
    assertEquals( 403, refused( () -> service.remoteFiles( "Sales bucket", "sales", null ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> service.remoteFolders( "Sales bucket", "" ) ).getCode().getStatus() );
    // a PDI connection nobody allowed stays refused too
    assertEquals( 403, refused( () -> service.remoteFiles( "etl", "", null ) ).getCode().getStatus() );
  }

  @Test
  public void revokingAccessStopsTheOwnersDatasetsFromFetching() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    s = service.pull( "sales", s.getVersion(), false ).dataset;

    // fail closed: the role's share is removed, so suzy's dataset no longer fetches, even when an administrator runs it
    user.set( "admin" );
    VfsConnectionAdmin.Request unshare = new VfsConnectionAdmin.Request();
    unshare.shares = List.of();
    service.vfsAdmin().update( v.id, unshare );
    String version = s.getVersion();
    DatasetApiException e = refused( () -> service.pull( "sales", version, false ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertTrue( e.getMessage(), e.getMessage().contains( "its owner, suzy, may no longer use" ) );
    user.set( "suzy" );
    assertTrue( refused( () -> service.pull( "sales", version, false ) ).getMessage().contains( "isn't shared with you" ) );

    // the same by taking the role from suzy: her next fetch fails with no change to the connection
    user.set( "admin" );
    VfsConnectionAdmin.Request share = new VfsConnectionAdmin.Request();
    share.shares = List.of( share( "role", "Business Analyst", "READ" ) );
    service.vfsAdmin().update( v.id, share );
    user.set( "suzy" );
    s = service.pull( "sales", version, false ).dataset;
    roles.put( "suzy", List.of( "Authenticated" ) );
    String again = s.getVersion();
    assertEquals( 403, refused( () -> service.pull( "sales", again, false ) ).getCode().getStatus() );

    // delete lists the datasets that read from it
    roles.put( "suzy", List.of( "Business Analyst" ) );
    user.set( "admin" );
    DatasetApiException inUse = refused( () -> service.vfsAdmin().delete( v.id, false ) );
    assertEquals( 409, inUse.getCode().getStatus() );
    service.vfsAdmin().delete( v.id, true );
    assertTrue( refused( () -> service.pull( "sales", again, false ) ).getMessage().contains( "no cloud or file connection named \"Sales bucket\" any more" ) );
  }

  @Test
  public void scheduledOutputGoesOnlyWhereSharedForOutputAndUnderTheRoot() throws Exception {
    roles.put( "pat", List.of( "Business Analyst" ) );
    roles.put( "suzy", List.of( "Power User" ) );
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Reports bucket", share( "role", "Business Analyst", "READ" ) ) );
    CloudConnectionsService cloud = service.cloud();
    assertEquals( "read only", CloudConnectionsService.OutputCheck.OUTPUT_NOT_ALLOWED, cloud.checkOutput( v.id, "reports/daily", "pat" ) );
    VfsConnectionAdmin.Request allow = new VfsConnectionAdmin.Request();
    allow.shares = List.of( share( "role", "Business Analyst", "READ", "SCHEDULED_OUTPUT" ) );
    service.vfsAdmin().update( v.id, allow );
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
    assertEquals( "reports/daily/sales.pdf", w.key );
    assertEquals( "%PDF-1.7 one", new String( memory.objects.get( "data/exports/reports/daily/sales.pdf" ), StandardCharsets.UTF_8 ) );
    assertThrows( CloudFiles.AlreadyExists.class, () -> service.cloud().writeOutput( v.id, "reports/daily/sales.pdf", "pat", "Daily sales", out, false ) );
    Files.writeString( out, "%PDF-1.7 two" );
    service.cloud().writeOutput( v.id, "reports/daily/sales.pdf", "pat", "Daily sales", out, true );
    assertEquals( "%PDF-1.7 two", new String( memory.objects.get( "data/exports/reports/daily/sales.pdf" ), StandardCharsets.UTF_8 ) );
    assertThrows( IOException.class, () -> service.cloud().writeOutput( v.id, "../escape.pdf", "pat", "Daily sales", out, true ) );
    assertFalse( memory.objects.containsKey( "data/escape.pdf" ) );

    // through the platform's hook: the stream uploads on close; an existing object is refused up front
    org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget target =
      new org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget( () -> service.cloud() );
    assertEquals( "OK", target.check( v.id, "reports/daily", "pat" ) );
    assertEquals( "Reports bucket", target.describe( v.id ) );
    try ( java.io.OutputStream o = target.open( v.id, "reports/daily/stream.csv", "pat", "Daily sales", false ) ) {
      o.write( "a,b\n1,2\n".getBytes( StandardCharsets.UTF_8 ) );
    }
    assertEquals( "a,b\n1,2\n", new String( memory.objects.get( "data/exports/reports/daily/stream.csv" ), StandardCharsets.UTF_8 ) );
    assertThrows( java.nio.file.FileAlreadyExistsException.class, () -> target.open( v.id, "reports/daily/stream.csv", "pat", "Daily sales", false ) );

    // revoked: the next run fails with the reason and writes nothing
    roles.put( "pat", List.of() );
    IOException revoked = assertThrows( IOException.class, () -> target.open( v.id, "reports/daily/later.pdf", "pat", "Daily sales", true ).close() );
    assertTrue( revoked.getMessage(), revoked.getMessage().contains( "isn't shared with pat" ) );
    assertFalse( memory.objects.containsKey( "data/exports/reports/daily/later.pdf" ) );
    assertEquals( "application/pdf", CloudConnectionsService.contentType( "x.PDF" ) );
    assertEquals( "application/octet-stream", CloudConnectionsService.contentType( "x" ) );
    Files.deleteIfExists( out );
  }
}
