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
import org.pentaho.platform.dataaccess.dataset.output.CloudOutput;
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
 * Datasets and scheduled output on Helix VFS connections (CWBA-367, CWBA-376, CWBA-377), through the platform's VFS
 * connections service (CWBA-392, CWBA-393): the same behaviour through {@code DatasetService}, with the same messages.
 */
public class VfsConnectionsDatasetsAndOutputTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private final MemoryProvider memory = new MemoryProvider();
  private final VfsConnectionStore.InMemory stored = new VfsConnectionStore.InMemory();
  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final DatasetJson json = new DatasetJson();
  private final List<String> audit = new java.util.ArrayList<>();
  private final InMemoryDatasetStore datasets = new InMemoryDatasetStore();

  /** PDI's own connections: "etl", that datasets haven't been allowed, and any a test adds. */
  private final List<String> pdiNames = new java.util.ArrayList<>( List.of( "etl" ) );
  private final FileConnectionAccess.InMemory pdiAllowed = new FileConnectionAccess.InMemory();
  /** What was read from a PDI connection, by name: none of it should be, where a VFS one is meant. */
  private final List<String> pdiRead = new java.util.ArrayList<>();

  private final class Pdi implements RemoteFiles {
    @Override
    public List<RemoteFiles.Connection> connections() {
      return pdiNames.stream().map( n -> new RemoteFiles.Connection( n, "s3" ) ).collect( Collectors.toList() );
    }

    @Override
    public List<Found> list( String connection, String folder, String pattern ) {
      pdiRead.add( connection );
      return List.of( new Found( "sales-pdi.csv", Instant.parse( "2030-01-01T00:00:00Z" ), 20 ) );
    }

    @Override
    public InputStream open( String connection, String folder, String name ) {
      pdiRead.add( connection );
      return new java.io.ByteArrayInputStream( "region,amount\nPDI,1\n".getBytes( StandardCharsets.UTF_8 ) );
    }
  }

  /** A PDI connection with this name, allowed for datasets. */
  private void pdiConnection( String name ) {
    pdiNames.add( name );
    List<FileConnectionAccess.Allowed> a = new java.util.ArrayList<>( pdiAllowed.get() );
    a.add( new FileConnectionAccess.Allowed( name, "" ) );
    pdiAllowed.set( a );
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
      .withPublisher( new InMemoryModelPublisher() ).withRemote( new Pdi() ).withFileAccess( pdiAllowed )
      .withVfs( stored, new CloudSecrets( () -> key ), () -> List.<VfsProvider>of( memory ), u -> roles.getOrDefault( u, List.of() ) )
      .withVfsAudit( audit::add )
      .withPrincipals( () -> List.of( "Administrator", "Business Analyst", "Power User", "Report Author" ), () -> List.of( "suzy", "tiffany", "pat" ) );
    service = new DatasetService( datasets, new DatasetPermissions() {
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

    // a folder that isn't there, whatever the store's words: the first run creates it, so the dialog can still offer it
    for ( String missing : List.of( "There is no folder reports/daily.", "There is nothing at reports/daily.", "Gone." ) ) {
      memory.listFailure = new io.github.rmansoor.vfs.VfsException.NotFound( missing );
      DatasetApiException e = refused( () -> service.output().outputFolders( v.id, "reports/daily", null ) );
      assertEquals( missing, DatasetApiException.Code.NOT_FOUND, e.getCode() );
      assertEquals( "folder", e.getPath() );
      assertTrue( e.getMessage(), e.getMessage().contains( "reports/daily" ) );
    }

    // a bucket or container that isn't there is not found too, but a run can't create it: still a failure, even when
    // the store's words are those of a missing folder
    for ( String missing : List.of( "The bucket does not exist.", "The container does not exist.", "There is no folder reports/daily." ) ) {
      memory.listFailure = new io.github.rmansoor.vfs.VfsException.NotFound( missing,
        io.github.rmansoor.vfs.VfsException.NotFound.Missing.CONTAINER );
      DatasetApiException e = refused( () -> service.output().outputFolders( v.id, "reports/daily", null ) );
      assertEquals( missing, DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
      assertEquals( "folder", e.getPath() );
    }

    // a connection deleted since the check isn't a folder to create either
    assertFalse( org.pentaho.platform.dataaccess.vfs.VfsMissing.isMissingFolder( org.junit.Assert.assertThrows( org.pentaho.platform.api.vfs.VfsConnectionException.class,
      () -> service.vfsService().outputFolders( "pat", "deleted", "reports" ) ) ) );

    // anything else the store reports stays a failure
    memory.listFailure = new io.github.rmansoor.vfs.VfsException.Unavailable( "The store is down." );
    assertEquals( DatasetApiException.Code.SOURCE_FAILED, refused( () -> service.output().outputFolders( v.id, "", null ) ).getCode() );

    memory.listFailure = null;
    assertEquals( List.of(), service.output().outputFolders( v.id, "reports/daily", null ) );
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
  public void anEmptiedFolderListsAsEmptyAndAMissingBucketStaysAFailure() {
    service.vfsAdmin().create( mem( "Sales bucket", share( "user", "suzy", "READ" ) ) );
    user.set( "suzy" );
    String version = service.create( remote( "Sales bucket", "sales" ) ).getVersion();
    for ( String gone : List.of( "There is no folder sales.", "There is nothing at sales." ) ) {
      memory.listFailure = new io.github.rmansoor.vfs.VfsException.NotFound( gone );
      assertEquals( List.of(), service.remoteFiles( "Sales bucket", "sales", null ) );
      assertEquals( List.of(), service.remoteFolders( "Sales bucket", "sales" ) );
      assertTrue( refused( () -> service.pull( "sales", version, false ) ).getMessage().startsWith( "No file in sales" ) );
    }
    // the library marks a missing bucket or container (NotFound.missing() == CONTAINER), whatever its words
    for ( String words : List.of( "The bucket does not exist.", "There is no folder sales." ) ) {
      memory.listFailure = new io.github.rmansoor.vfs.VfsException.NotFound( words, io.github.rmansoor.vfs.VfsException.NotFound.Missing.CONTAINER );
      for ( Runnable r : List.<Runnable>of( () -> service.remoteFiles( "Sales bucket", "sales", null ),
        () -> service.remoteFolders( "Sales bucket", "sales" ), () -> service.pull( "sales", version, false ) ) ) {
        DatasetApiException e = refused( r );
        assertEquals( words, DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
        assertTrue( e.getMessage(), e.getMessage().startsWith( "The folder couldn't be read" ) );
      }
    }
  }

  /** The one line written since the last call: what was refused, to whom. */
  private void audited( String op, String by, String name, String path, String kind ) {
    assertEquals( String.valueOf( audit ), 1, audit.size() );
    String line = audit.get( 0 );
    assertTrue( line, line.startsWith( "vfs " + op + " by=\"" + by + "\" id=" ) );
    assertTrue( line, line.contains( " name=" + name + " path=\"" + path + "\" " ) );
    assertTrue( line, line.endsWith( "result=refused " + kind ) );
    audit.clear();
  }

  @Test
  public void everyRefusedReadAndScheduleIsAudited() {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "user", "suzy", "READ" ), share( "user", "pat", "READ" ) ) );
    user.set( "suzy" );
    String version = service.create( remote( "Sales bucket", "sales" ) ).getVersion();
    audit.clear();

    // a folder outside the root; a connection that isn't shared; one nobody has
    refused( () -> service.remoteFiles( "Sales bucket", "../private", null ) );
    audited( "list", "suzy", "\"Sales bucket\"", "../private", "INVALID_PATH" );
    refused( () -> service.remoteFolders( "Sales bucket", "../private" ) );
    audited( "list", "suzy", "\"Sales bucket\"", "../private", "INVALID_PATH" );
    user.set( "tiffany" );
    refused( () -> service.remoteFiles( "Sales bucket", "sales", null ) );
    audited( "list", "tiffany", "\"Sales bucket\"", "sales", "FORBIDDEN" );
    refused( () -> service.remoteFolders( "Sales bucket", "" ) );
    audited( "list", "tiffany", "\"Sales bucket\"", "", "FORBIDDEN" );
    refused( () -> service.remoteFiles( "Nowhere", "sales", null ) );
    assertEquals( "no such connection: nothing of a connection's was asked for", List.of(), audit );

    // a fetch: the caller may not read it, then its owner may not
    user.set( "admin" );
    VfsConnectionAdmin.Request without = new VfsConnectionAdmin.Request();
    without.shares = List.of( share( "user", "pat", "READ" ) );
    service.vfsAdmin().update( v.id, without );
    audit.clear();
    refused( () -> service.pull( "sales", version, false ) );
    audited( "list", "suzy", "\"Sales bucket\"", "sales", "FORBIDDEN" );
    user.set( "suzy" );
    refused( () -> service.pull( "sales", version, false ) );
    audited( "list", "suzy", "\"Sales bucket\"", "sales", "FORBIDDEN" );
    user.set( "admin" );

    // scheduled output, refused by the check before the run or in the schedule dialog
    org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget target =
      new org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget( () -> service.output() );
    assertEquals( "OUTPUT_NOT_ALLOWED", target.check( v.id, "reports", "pat" ) );
    audited( "output-check", "pat", "\"Sales bucket\"", "reports", "FORBIDDEN" );
    assertEquals( "BAD_PATH", target.check( v.id, "../x", "pat" ) );
    audited( "output-check", "pat", "\"Sales bucket\"", "../x", "INVALID_PATH" );
    assertEquals( "an id that names nothing is answered as one not shared (CWBA-422)", "NOT_SHARED", target.check( "gone", "reports", "pat" ) );
    audited( "output-check", "pat", "-", "reports", "NOT_FOUND" );
    refused( () -> service.output().outputFolders( v.id, "reports", "pat" ) );
    audited( "output-folders", "pat", "\"Sales bucket\"", "reports", "FORBIDDEN" );

    // the connection is deleted: the dataset's next fetch
    service.vfsAdmin().delete( v.id, true );
    audit.clear();
    refused( () -> service.pull( "sales", version, false ) );
    audited( "list", "admin", "\"Sales bucket\"", "sales", "NOT_FOUND" );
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
    assertEquals( org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), refused( () -> service.pull( "sales", version, false ) ).getMessage() );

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
    assertEquals( "deleted: the same answer as not shared", org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), refused( () -> service.pull( "sales", again, false ) ).getMessage() );
  }

  @Test
  public void scheduledOutputGoesOnlyWhereSharedForOutputAndUnderTheRoot() throws Exception {
    roles.put( "pat", List.of( "Business Analyst" ) );
    roles.put( "suzy", List.of( "Power User" ) );
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Reports bucket", share( "role", "Business Analyst", "READ" ) ) );
    org.pentaho.platform.dataaccess.dataset.output.VfsOutput cloud = service.output();
    assertEquals( "read only", org.pentaho.platform.api.vfs.VfsOutputCheck.OUTPUT_NOT_ALLOWED, cloud.checkOutput( v.id, "reports/daily", "pat" ) );
    VfsConnectionAdmin.Request allow = new VfsConnectionAdmin.Request();
    allow.shares = List.of( share( "role", "Business Analyst", "READ", "SCHEDULED_OUTPUT" ) );
    service.vfsAdmin().update( v.id, allow );
    assertEquals( org.pentaho.platform.api.vfs.VfsOutputCheck.OK, cloud.checkOutput( v.id, "reports/daily", "pat" ) );
    assertEquals( org.pentaho.platform.api.vfs.VfsOutputCheck.OK, cloud.checkOutput( v.id, "", "pat" ) );
    assertEquals( org.pentaho.platform.api.vfs.VfsOutputCheck.NOT_SHARED, cloud.checkOutput( v.id, "reports", "suzy" ) );
    assertEquals( "the same as not shared (CWBA-422)", org.pentaho.platform.api.vfs.VfsOutputCheck.NOT_SHARED, cloud.checkOutput( "nope", "reports", "pat" ) );
    for ( String bad : List.of( "../up", "/abs", "a\\b", "a/%2e%2e", "${x}" ) ) {
      assertEquals( bad, org.pentaho.platform.api.vfs.VfsOutputCheck.BAD_PATH, cloud.checkOutput( v.id, bad, "pat" ) );
    }

    // what the schedule dialog lists: for the caller; another owner only for administrators
    user.set( "pat" );
    assertEquals( List.of( "Reports bucket" ), service.output().outputTargets( null ).stream().map( t -> t.name ).collect( Collectors.toList() ) );
    assertEquals( "forbidden", refused( () -> service.output().outputTargets( "suzy" ) ).getCode().name().toLowerCase() );
    user.set( "suzy" );
    assertTrue( service.output().outputTargets( null ).isEmpty() );
    assertEquals( "id", refused( () -> service.output().outputFolders( v.id, "", null ) ).getPath() );
    user.set( "admin" );
    assertEquals( 1, service.output().outputTargets( "pat" ).size() );

    // a run writes under the root, never replaces unless asked, and is checked again each time
    Path out = Files.createTempFile( "report", ".pdf" );
    Files.writeString( out, "%PDF-1.7 one" );
    CloudOutput.Written w = service.output().writeOutput( v.id, "reports/daily/sales.pdf", "pat", "Daily sales", out, false );
    assertEquals( "reports/daily/sales.pdf", w.key );
    assertEquals( "%PDF-1.7 one", new String( memory.objects.get( "data/exports/reports/daily/sales.pdf" ), StandardCharsets.UTF_8 ) );
    assertThrows( CloudOutput.AlreadyExists.class, () -> service.output().writeOutput( v.id, "reports/daily/sales.pdf", "pat", "Daily sales", out, false ) );
    Files.writeString( out, "%PDF-1.7 two" );
    service.output().writeOutput( v.id, "reports/daily/sales.pdf", "pat", "Daily sales", out, true );
    assertEquals( "%PDF-1.7 two", new String( memory.objects.get( "data/exports/reports/daily/sales.pdf" ), StandardCharsets.UTF_8 ) );
    assertThrows( IOException.class, () -> service.output().writeOutput( v.id, "../escape.pdf", "pat", "Daily sales", out, true ) );
    assertFalse( memory.objects.containsKey( "data/escape.pdf" ) );

    // through the platform's hook: the stream uploads on close; an existing object is refused up front
    org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget target =
      new org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget( () -> service.output() );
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
    assertEquals( org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.forOutput( "pat" ), revoked.getMessage() );
    assertFalse( memory.objects.containsKey( "data/exports/reports/daily/later.pdf" ) );
    assertEquals( "application/pdf", org.pentaho.platform.dataaccess.dataset.output.VfsOutput.contentType( "x.PDF" ) );
    assertEquals( "application/octet-stream", org.pentaho.platform.dataaccess.dataset.output.VfsOutput.contentType( "x" ) );
    Files.deleteIfExists( out );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-516: a CSV from a VFS connection previews and loads as an upload does

  @Test
  public void aCsvWithQuotedLineBreaksFromAVfsConnectionPreviewsAndLoads() throws Exception {
    StringBuilder csv = new StringBuilder( "Index,Customer ID,Company Name,Address\r\n" );
    for ( int i = 1; i <= 1000; i++ ) {
      csv.append( i ).append( ",c" ).append( i ).append( ",\"Firm " ).append( i ).append( ", Ltd\",\"Street " ).append( i )
        .append( "\nTown\"\r\n" );
    }
    drop( "data/exports/demo/enterprise-customers-1000.csv", csv.toString(), "2026-12-18T23:47:00Z" );
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    DatasetDefinition d = json.read( "{\"schemaVersion\":1,\"id\":\"customers\",\"name\":\"Customers\",\"source\":{\"type\":\"FILE\","
      + "\"file\":{\"format\":\"CSV\",\"headerRow\":true,\"remote\":{\"connection\":\"Sales bucket\",\"folder\":\"demo\","
      + "\"pattern\":\"enterprise-customers-1000.*\"}}},\"columns\":[{\"name\":\"Index\",\"sourceName\":\"Index\","
      + "\"type\":\"INTEGER\"}]}" );
    StoredDataset s = service.create( d );
    DatasetService.Pulled p = service.pull( "customers", s.getVersion(), false );
    assertEquals( "enterprise-customers-1000.csv", p.file.getName() );

    org.pentaho.platform.dataaccess.dataset.source.Sample sample = service.sample( "customers", 100, null );
    assertEquals( 100, sample.getRows().size() );
    assertEquals( "Street 1\nTown", sample.getRows().get( 0 ).get( 3 ) );
    assertEquals( 1000L, service.stage( "customers", p.dataset.getVersion() ).getTable().getRows() );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-393: datasets read through IVfsConnectionService, with the connection's kind and id kept on save

  private DatasetDefinition.RemoteSource remoteOf( StoredDataset s ) {
    return s.getDefinition().getSource().getFile().getRemote();
  }

  @Test
  public void aSaveSaysWhichKindOfConnectionItIsAndKeepsAVfsConnectionsId() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    assertEquals( "vfs", remoteOf( s ).getConnectionKind() );
    assertEquals( v.id, remoteOf( s ).getConnectionId() );
    com.fasterxml.jackson.databind.JsonNode saved = new com.fasterxml.jackson.databind.ObjectMapper().readTree( json.write( s.getDefinition() ) );
    assertEquals( "it is in the stored JSON", "vfs", saved.at( "/source/file/remote/connectionKind" ).asText() );
    assertEquals( v.id, saved.at( "/source/file/remote/connectionId" ).asText() );

    // what a client sends for them is not trusted: the server decides again when the name changes, and keeps them otherwise
    DatasetDefinition forged = remote( "Sales bucket", "sales" );
    forged.getSource().getFile().getRemote().setConnectionKind( "pdi" );
    forged.getSource().getFile().getRemote().setConnectionId( "someone-elses" );
    StoredDataset again = service.update( "sales", forged, s.getVersion() );
    assertEquals( "vfs", remoteOf( again ).getConnectionKind() );
    assertEquals( v.id, remoteOf( again ).getConnectionId() );
  }

  @Test
  public void aRenamedVfsConnectionStillServesTheDatasetsSavedWithIt() throws Exception {
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );

    // an administrator renames it while no dataset blocks that (the rename check reads the dataset's saved name, so a
    // rename is refused while datasets name it): simulate the rename straight in the store
    List<org.pentaho.platform.dataaccess.vfs.VfsConnectionRecord> all = stored.get();
    all.get( 0 ).setName( "Sales archive" );
    stored.set( all );

    DatasetService.Pulled p = service.pull( "sales", s.getVersion(), false );
    assertEquals( "found by its id", "sales-2026-12-02.csv", p.file.getName() );
  }

  @Test
  public void anotherConnectionThatTakesTheNameIsNotUsedInItsPlace() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );

    // the connection is deleted, and a new one takes its name, with different data under it
    user.set( "admin" );
    service.vfsAdmin().delete( v.id, true );
    memory.objects.put( "data/exports/sales/sales-2027-01-01.csv", "region,amount\nSomeone,99\n".getBytes( StandardCharsets.UTF_8 ) );
    memory.modified.put( "data/exports/sales/sales-2027-01-01.csv", Instant.parse( "2027-01-01T06:00:00Z" ) );
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );

    user.set( "suzy" );
    String version = s.getVersion();
    DatasetApiException e = refused( () -> service.pull( "sales", version, false ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertEquals( org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), e.getMessage() );
  }

  @Test
  public void aPdiConnectionWithTheSameNameNeverStandsInForAVfsOne() throws Exception {
    // the PDI connection "etl" exists (and datasets aren't allowed to use it); a VFS connection is named the same
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    assertEquals( "vfs", remoteOf( s ).getConnectionKind() );

    // a dataset saved with a PDI connection stays a PDI one, and is still checked against the administrator's allowance
    DatasetDefinition fromPdi = remote( "etl", "in" );
    fromPdi.setId( "etl-data" );
    StoredDataset etl = service.create( fromPdi );
    assertEquals( "pdi", remoteOf( etl ).getConnectionKind() );
    assertEquals( null, remoteOf( etl ).getConnectionId() );
    assertEquals( 403, refused( () -> service.pull( "etl-data", etl.getVersion(), false ) ).getCode().getStatus() );
  }

  @Test
  public void aDatasetSavedBeforeTheseFieldsStillFetches() throws Exception {
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    // as it was stored before CWBA-393: no kind and no id
    DatasetDefinition old = s.getDefinition();
    old.getSource().getFile().getRemote().setConnectionKind( null );
    old.getSource().getFile().getRemote().setConnectionId( null );
    assertFalse( json.write( old ).contains( "connectionKind" ) );
    StoredDataset back = datasets.update( old, s.getVersion() );

    DatasetService.Pulled p = service.pull( "sales", back.getVersion(), false );
    assertEquals( "decided by the name, as before", "sales-2026-12-02.csv", p.file.getName() );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-393 review: the kind is decided by which connections exist, never by what the caller may read

  /** A dataset as stored before CWBA-393 (no kind, no id), owned by suzy, on the VFS connection "Sales bucket". */
  private StoredDataset oldDataset() {
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    DatasetDefinition old = s.getDefinition();
    old.getSource().getFile().getRemote().setConnectionKind( null );
    old.getSource().getFile().getRemote().setConnectionId( null );
    return datasets.update( old, s.getVersion() );
  }

  private void oldDatasetFetchedByAnOwnerWhoLostAccess( boolean pdiWithTheName ) throws Exception {
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    if ( pdiWithTheName ) {
      pdiConnection( "sales BUCKET" );
    }
    String version = oldDataset().getVersion();
    roles.put( "suzy", List.of( "Authenticated" ) );

    DatasetApiException mine = refused( () -> service.pull( "sales", version, false ) );
    assertEquals( 403, mine.getCode().getStatus() );
    assertEquals( org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), mine.getMessage() );
    user.set( "admin" );
    DatasetApiException theirs = refused( () -> service.pull( "sales", version, false ) );
    assertEquals( 403, theirs.getCode().getStatus() );
    assertTrue( theirs.getMessage(), theirs.getMessage().contains( "its owner, suzy, may no longer use" ) );
    assertEquals( "the PDI connection with the name is never read instead", List.of(), pdiRead );
    assertEquals( "a fetch saves no kind", null, remoteOf( datasets.load( "sales" ).get() ).getConnectionKind() );
  }

  @Test
  public void anOldDatasetFetchedByAnOwnerWhoLostAccessIsRefusedAsAVfsOne() throws Exception {
    oldDatasetFetchedByAnOwnerWhoLostAccess( false );
  }

  @Test
  public void anOldDatasetFetchedByAnOwnerWhoLostAccessNeverReadsAPdiConnectionWithTheName() throws Exception {
    oldDatasetFetchedByAnOwnerWhoLostAccess( true );
  }

  private void oldDatasetSavedBySomeoneWithoutAccess( boolean pdiWithTheName ) throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    if ( pdiWithTheName ) {
      pdiConnection( "Sales bucket" );
    }
    StoredDataset old = oldDataset();
    roles.put( "suzy", List.of( "Authenticated" ) );

    // suzy, who may no longer read the connection, saves her dataset (a description, say): it stays on the VFS connection
    DatasetDefinition edited = json.read( json.write( old.getDefinition() ) );
    edited.setDescription( "Daily sales" );
    StoredDataset saved = service.update( "sales", edited, old.getVersion() );
    assertEquals( "vfs", remoteOf( saved ).getConnectionKind() );
    assertEquals( v.id, remoteOf( saved ).getConnectionId() );
    assertEquals( 403, refused( () -> service.pull( "sales", saved.getVersion(), false ) ).getCode().getStatus() );

    // given the role back, it fetches from the VFS connection
    roles.put( "suzy", List.of( "Business Analyst" ) );
    assertEquals( "sales-2026-12-02.csv", service.pull( "sales", saved.getVersion(), false ).file.getName() );
    assertEquals( List.of(), pdiRead );
  }

  @Test
  public void anOldDatasetSavedBySomeoneWithoutAccessStaysOnItsVfsConnection() throws Exception {
    oldDatasetSavedBySomeoneWithoutAccess( false );
  }

  @Test
  public void anOldDatasetSavedBySomeoneWithoutAccessIsNotMovedToAPdiConnectionWithTheName() throws Exception {
    oldDatasetSavedBySomeoneWithoutAccess( true );
  }

  @Test
  public void aPdiConnectionNamedLikeAnyVfsConnectionIsNotListedEvenToThoseWhoCantReadThatOne() throws Exception {
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    pdiConnection( "SALES bucket" );
    pdiConnection( "Landing" );
    user.set( "tiffany" );
    assertEquals( List.of( "Landing" ), service.fileConnections().stream().map( c -> c.name ).collect( Collectors.toList() ) );
    user.set( "suzy" );
    assertEquals( List.of( "Sales bucket", "Landing" ), service.fileConnections().stream().map( c -> c.name ).collect( Collectors.toList() ) );
  }

  @Test
  public void aDeliberateSaveRepairsADatasetWhoseConnectionWasReplacedButAFetchNeverDoes() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    user.set( "admin" );
    service.vfsAdmin().delete( v.id, true );
    VfsConnectionAdmin.AdminView replacement = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );

    user.set( "suzy" );
    String version = s.getVersion();
    assertEquals( org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), refused( () -> service.pull( "sales", version, false ) ).getMessage() );
    assertEquals( "a fetch keeps the old id", v.id, remoteOf( datasets.load( "sales" ).get() ).getConnectionId() );

    // choosing "Sales bucket" again in the editor sends the same name: the save decides again, as the old id is gone
    StoredDataset repaired = service.update( "sales", remote( "Sales bucket", "sales" ), version );
    assertEquals( "vfs", remoteOf( repaired ).getConnectionKind() );
    assertEquals( replacement.id, remoteOf( repaired ).getConnectionId() );
    assertEquals( "sales-2026-12-02.csv", service.pull( "sales", repaired.getVersion(), false ).file.getName() );
  }

  @Test
  public void afterARenameTheEditorShowsTheConnectionsNameNowAndASaveKeepsIt() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    service.create( remote( "Sales bucket", "sales" ) );
    List<org.pentaho.platform.dataaccess.vfs.VfsConnectionRecord> all = stored.get();
    all.get( 0 ).setName( "Sales archive" );
    stored.set( all );

    StoredDataset shown = service.get( "sales" );
    assertEquals( "Sales archive", remoteOf( shown ).getConnection() );
    assertEquals( "nothing saved by reading it", "Sales bucket", remoteOf( datasets.load( "sales" ).get() ).getConnection() );

    // saving what the editor shows keeps the connection (by id) and saves its name now
    StoredDataset saved = service.update( "sales", json.read( json.write( shown.getDefinition() ) ), shown.getVersion() );
    assertEquals( "Sales archive", remoteOf( saved ).getConnection() );
    assertEquals( v.id, remoteOf( saved ).getConnectionId() );

    // someone who may not read the connection is shown the saved name, not the new one
    all = stored.get();
    all.get( 0 ).setName( "Sales 2027" );
    stored.set( all );
    roles.put( "suzy", List.of( "Authenticated" ) );
    assertEquals( "Sales archive", remoteOf( service.get( "sales" ) ).getConnection() );
  }

  @Test
  public void anExportCarriesNoConnectionIdAndAnImportNeverKeepsAForeignOne() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    byte[] exported = service.export( "sales" );
    DatasetDefinition.RemoteSource out = DatasetPackage.read( exported, json ).definition.getSource().getFile().getRemote();
    assertEquals( "Sales bucket", out.getConnection() );
    assertEquals( null, out.getConnectionId() );
    assertEquals( null, out.getConnectionKind() );

    // a package from another server, or edited by hand, with that server's id: over the dataset here, and as a new one
    DatasetDefinition foreign = DatasetPackage.read( exported, json ).definition;
    foreign.getSource().getFile().getRemote().setConnectionKind( "vfs" );
    foreign.getSource().getFile().getRemote().setConnectionId( "id-on-another-server" );
    byte[] pkg = DatasetPackage.write( foreign, List.of(), Map.of(), json );
    service.importPackage( pkg, true, false, null );
    assertEquals( v.id, remoteOf( datasets.load( "sales" ).get() ).getConnectionId() );

    service.delete( "sales", datasets.load( "sales" ).get().getVersion(), true );
    service.importPackage( pkg, true, false, null );
    DatasetDefinition.RemoteSource imported = remoteOf( datasets.load( "sales" ).get() );
    assertEquals( "vfs", imported.getConnectionKind() );
    assertEquals( "found here by its name", v.id, imported.getConnectionId() );
    assertFalse( json.write( datasets.load( "sales" ).get().getDefinition() ).contains( "id-on-another-server" ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Renaming a connection that datasets keep by id

  private VfsConnectionAdmin.Request renamed( String name ) {
    VfsConnectionAdmin.Request r = new VfsConnectionAdmin.Request();
    r.name = name;
    return r;
  }

  private StoredDataset dataset( String id, String connection ) {
    DatasetDefinition d = remote( connection, "sales" );
    d.setId( id );
    d.setName( "Sales " + id );
    return service.create( d );
  }

  @Test
  public void renamingAConnectionWhoseDatasetsKeepItsIdIsAllowedAndTheyKeepWorkingAlsoFromASchedule() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset one = dataset( "one", "Sales bucket" );
    dataset( "two", "Sales bucket" );

    user.set( "admin" );
    assertEquals( "Sales archive", service.vfsAdmin().update( v.id, renamed( "Sales archive" ) ).name );

    user.set( "suzy" );
    assertEquals( "sales-2026-12-02.csv", service.pull( "one", one.getVersion(), false ).file.getName() );
    DatasetRefresh scheduled = service.reload( "two", DatasetRefresh.Trigger.SCHEDULE );
    assertEquals( scheduled.getError(), DatasetRefresh.State.SUCCEEDED, scheduled.getState() );
    assertEquals( "the editor shows the name now", "Sales archive", remoteOf( service.get( "two" ) ).getConnection() );

    // they still count as using it, by id, whatever name they show
    user.set( "admin" );
    DatasetApiException del = refused( () -> service.vfsAdmin().delete( v.id, false ) );
    assertEquals( 409, del.getCode().getStatus() );
    assertEquals( 2, del.getProblems().size() );
    assertEquals( 2, service.vfsAdmin().usage( "Sales archive" ).size() );
  }

  @Test
  public void oneDatasetWithoutTheIdStillStopsTheRenameAndIsNamed() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    dataset( "kept", "Sales bucket" );
    StoredDataset old = dataset( "older", "Sales bucket" );
    DatasetDefinition before = old.getDefinition();
    before.getSource().getFile().getRemote().setConnectionKind( null );
    before.getSource().getFile().getRemote().setConnectionId( null );
    before.getSource().getFile().getRemote().setConnection( "SALES BUCKET" );
    old = datasets.update( before, old.getVersion() );

    user.set( "admin" );
    DatasetApiException e = refused( () -> service.vfsAdmin().update( v.id, renamed( "Sales archive" ) ) );
    assertEquals( 409, e.getCode().getStatus() );
    assertEquals( "only the one without the id", List.of( "datasets.older" ), e.getProblems().stream().map( p -> p.getPath() )
      .collect( Collectors.toList() ) );
    assertTrue( e.getMessage(), e.getMessage().contains( "1 dataset reads from Sales bucket by its name" ) );
    assertTrue( e.getMessage(), e.getMessage().contains( "saved again" ) );
    assertEquals( "Sales bucket", service.vfsAdmin().get( v.id ).name );

    // once it is saved (which keeps the id), the rename goes through
    user.set( "suzy" );
    service.update( "older", json.read( json.write( old.getDefinition() ) ), old.getVersion() );
    user.set( "admin" );
    assertEquals( "Sales archive", service.vfsAdmin().update( v.id, renamed( "Sales archive" ) ).name );
  }

  @Test
  public void scheduledOutputToARenamedConnectionStillWorks() throws Exception {
    roles.put( "pat", List.of( "Business Analyst" ) );
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Reports bucket", share( "role", "Business Analyst", "READ",
      "SCHEDULED_OUTPUT" ) ) );
    user.set( "pat" );
    dataset( "sales", "Reports bucket" );
    user.set( "admin" );
    service.vfsAdmin().update( v.id, renamed( "Reports archive" ) );

    org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget target =
      new org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget( () -> service.output() );
    assertEquals( "OK", target.check( v.id, "reports/daily", "pat" ) );
    assertEquals( "Reports archive", target.describe( v.id ) );
    try ( java.io.OutputStream o = target.open( v.id, "reports/daily/after-rename.csv", "pat", "Daily sales", false ) ) {
      o.write( "a\n1\n".getBytes( StandardCharsets.UTF_8 ) );
    }
    assertEquals( "a\n1\n", new String( memory.objects.get( "data/exports/reports/daily/after-rename.csv" ), StandardCharsets.UTF_8 ) );
  }

  @Test
  public void twoConnectionsThatSwapNamesNeverServeEachOthersDatasets() throws Exception {
    VfsConnectionAdmin.AdminView alpha = service.vfsAdmin().create( mem( "Alpha", share( "role", "Business Analyst", "READ" ) ) );
    VfsConnectionAdmin.Request b = mem( "Beta", share( "role", "Business Analyst", "READ" ) );
    b.prefix = "other";
    VfsConnectionAdmin.AdminView beta = service.vfsAdmin().create( b );
    drop( "data/other/sales/sales-beta.csv", "region,amount\nBeta,1\n", "2026-12-03T06:00:00Z" );
    user.set( "suzy" );
    StoredDataset onAlpha = dataset( "on-alpha", "Alpha" );
    StoredDataset onBeta = dataset( "on-beta", "Beta" );

    // swap: Alpha -> Gamma, Beta -> Alpha, Gamma -> Beta (names are unique ignoring case, so it takes three steps)
    user.set( "admin" );
    service.vfsAdmin().update( alpha.id, renamed( "Gamma" ) );
    service.vfsAdmin().update( beta.id, renamed( "Alpha" ) );
    service.vfsAdmin().update( alpha.id, renamed( "Beta" ) );

    user.set( "suzy" );
    assertEquals( "the first connection's file", "sales-2026-12-02.csv", service.pull( "on-alpha", onAlpha.getVersion(), false ).file.getName() );
    assertEquals( "the second connection's file", "sales-beta.csv", service.pull( "on-beta", onBeta.getVersion(), false ).file.getName() );
    assertEquals( alpha.id, remoteOf( datasets.load( "on-alpha" ).get() ).getConnectionId() );
    assertEquals( "shown by the name it has now", "Beta", remoteOf( service.get( "on-alpha" ) ).getConnection() );
    assertEquals( "Alpha", remoteOf( service.get( "on-beta" ) ).getConnection() );

    // saving what the editor shows keeps each on its own connection
    StoredDataset shown = service.get( "on-alpha" );
    StoredDataset saved = service.update( "on-alpha", json.read( json.write( shown.getDefinition() ) ), shown.getVersion() );
    assertEquals( alpha.id, remoteOf( saved ).getConnectionId() );
    // and a dataset made now on "Alpha" is on the second connection
    assertEquals( beta.id, remoteOf( dataset( "new-alpha", "Alpha" ) ).getConnectionId() );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-515: the connection's root, an empty folder

  @Test
  public void filesAtTheConnectionsRootAreListedPreviewedLoadedAndReloaded() throws Exception {
    drop( "data/exports/sales-root.csv", "region,amount\nRoot,7\nTop,8\n", "2026-12-04T06:00:00Z" );
    service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    DatasetDefinition d = remote( "Sales bucket", "" );
    assertEquals( List.of(), new org.pentaho.platform.dataaccess.dataset.DatasetValidator().validate( d ) );
    StoredDataset s = service.create( d );
    assertEquals( "only the root's files, not those of its folders", List.of( "sales-root.csv" ),
      service.remoteFiles( "Sales bucket", "", "sales-*.csv" ).stream().map( f -> f.name ).collect( java.util.stream.Collectors.toList() ) );

    DatasetService.Pulled p = service.pull( "sales", s.getVersion(), false );
    assertEquals( "sales-root.csv", p.file.getName() );
    assertEquals( 2, service.sample( "sales", 10, null ).getRows().size() );
    service.stage( "sales", p.dataset.getVersion() );
    DatasetRefresh r = service.reload( "sales", DatasetRefresh.Trigger.SCHEDULE );
    assertEquals( r.getError(), DatasetRefresh.State.SUCCEEDED, r.getState() );
    assertEquals( Long.valueOf( 2 ), r.getRows() );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-422: a connection that doesn't exist and one that isn't shared look the same, in every way

  /** Everything a refusal shows a user: status, code, path, problems and words. */
  private static String shown( DatasetApiException e ) {
    return e.getCode().getStatus() + "|" + e.getCode() + "|" + e.getPath() + "|" + e.getProblems() + "|" + e.getMessage();
  }

  @Test
  public void datasetsAnswerTheSameForAConnectionThatIsGoneAndOneThatIsntShared() throws Exception {
    VfsConnectionAdmin.AdminView payroll = service.vfsAdmin().create( mem( "Payroll" ) );   // shared with nobody
    user.set( "suzy" );
    String listUnshared = shown( refused( () -> service.remoteFiles( "Payroll", "", null ) ) );
    String foldersUnshared = shown( refused( () -> service.remoteFolders( "Payroll", "" ) ) );
    user.set( "admin" );
    audit.clear();
    service.vfsAdmin().delete( payroll.id, true );
    user.set( "suzy" );
    assertEquals( listUnshared, shown( refused( () -> service.remoteFiles( "Payroll", "", null ) ) ) );
    assertEquals( foldersUnshared, shown( refused( () -> service.remoteFolders( "Payroll", "" ) ) ) );
    assertTrue( listUnshared, listUnshared.startsWith( "403|FORBIDDEN|source.file.remote.connection|" ) );
    assertFalse( listUnshared, listUnshared.contains( "shared with you" ) || listUnshared.contains( "any more" ) );

    // a PDI connection datasets may not use, and a name that is nothing at all: the same answer as well
    String pdi = shown( refused( () -> service.remoteFiles( "etl", "", null ) ) ).replace( "\"etl\"", "\"X\"" );
    String nothing = shown( refused( () -> service.remoteFiles( "zzz", "", null ) ) ).replace( "\"zzz\"", "\"X\"" );
    assertEquals( pdi, nothing );
    assertEquals( listUnshared.replace( "\"Payroll\"", "\"X\"" ), nothing );
  }

  @Test
  public void aDatasetsFetchAnswersTheSameWhenItsConnectionIsGoneOrNoLongerShared() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    String version = service.create( remote( "Sales bucket", "sales" ) ).getVersion();
    user.set( "admin" );
    VfsConnectionAdmin.Request unshare = new VfsConnectionAdmin.Request();
    unshare.shares = List.of();
    service.vfsAdmin().update( v.id, unshare );
    user.set( "suzy" );
    audit.clear();
    String unshared = shown( refused( () -> service.pull( "sales", version, false ) ) );
    assertTrue( audit.toString(), audit.get( 0 ).endsWith( "result=refused FORBIDDEN" ) );
    user.set( "admin" );
    service.vfsAdmin().delete( v.id, true );
    user.set( "suzy" );
    audit.clear();
    assertEquals( unshared, shown( refused( () -> service.pull( "sales", version, false ) ) ) );
    assertTrue( "the administrators' log keeps the reason: " + audit, audit.get( 0 ).endsWith( "result=refused NOT_FOUND" ) );
  }

  @Test
  public void scheduledOutputAnswersTheSameForAnIdThatIsGoneAndOneThatIsntShared() throws Exception {
    roles.put( "pat", List.of( "Business Analyst" ) );
    VfsConnectionAdmin.AdminView secret = service.vfsAdmin().create( mem( "Board reports" ) );   // shared with nobody
    org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget target =
      new org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget( () -> service.output() );
    user.set( "pat" );
    audit.clear();
    String[] unshared = { target.check( secret.id, "x", "pat" ), String.valueOf( target.describe( secret.id ) ),
      shown( refused( () -> service.output().outputFolders( secret.id, "", null ) ) ),
      service.output().outputMessage( service.output().checkOutput( secret.id, "x", "pat" ), secret.id, "pat" ) };
    String[] gone = { target.check( "no-such-id", "x", "pat" ), String.valueOf( target.describe( "no-such-id" ) ),
      shown( refused( () -> service.output().outputFolders( "no-such-id", "", null ) ) ),
      service.output().outputMessage( service.output().checkOutput( "no-such-id", "x", "pat" ), "no-such-id", "pat" ) };
    assertEquals( List.of( unshared ), List.of( gone ) );
    assertEquals( "NOT_SHARED", unshared[ 0 ] );
    assertEquals( "no name for an id the user may not use: the platform puts it in its messages", "null", unshared[ 1 ] );
    assertFalse( unshared[ 2 ], unshared[ 2 ].contains( "Board reports" ) );
    assertTrue( audit.toString(), audit.stream().anyMatch( l -> l.contains( "id=\"no-such-id\"" ) && l.endsWith( "refused NOT_FOUND" ) ) );
    assertTrue( audit.toString(), audit.stream().anyMatch( l -> l.contains( "name=\"Board reports\"" ) && l.endsWith( "refused FORBIDDEN" ) ) );

    // someone who may use it still gets its name
    user.set( "admin" );
    assertEquals( "Board reports", target.describe( secret.id ) );
  }

  @Test
  public void theConnectionTestAnswersTheSameToNonAdministrators() throws Exception {
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Payroll" ) );
    user.set( "suzy" );
    String there = shown( refused( () -> service.vfsAdmin().test( v.id, null ) ) );
    String gone = shown( refused( () -> service.vfsAdmin().test( "no-such-id", null ) ) );
    assertEquals( there, gone );
    assertTrue( there, there.startsWith( "403|" ) );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-393: what scheduled output answers, word for word, before and after the adapter goes

  private static final Path TEXTS = Path.of( "src/test/resources/org/pentaho/platform/dataaccess/dataset/service/scheduled-output-texts.txt" );

  /** A call's answer as one line: its value, or the refusal's status, code, path, problems and message. */
  private String answer( java.util.concurrent.Callable<Object> call ) {
    try {
      Object o = call.call();
      if ( o instanceof CloudOutput.Written ) {
        return "= written " + ( (CloudOutput.Written) o ).key + " " + ( (CloudOutput.Written) o ).size;
      }
      return "= " + ( o instanceof String || o instanceof Boolean || o == null ? String.valueOf( o )
        : DatasetJson.mapper().writeValueAsString( o ) );
    } catch ( DatasetApiException e ) {
      return "! " + shown( e );
    } catch ( Exception e ) {
      return "! " + e.getClass().getSimpleName() + "|" + e.getMessage();
    }
  }

  @Test
  public void scheduledOutputAnswersWordForWordAsBefore() throws Exception {
    roles.put( "pat", List.of( "Business Analyst" ) );
    roles.put( "olga", List.of( "Report Author" ) );
    VfsConnectionAdmin.AdminView v = service.vfsAdmin().create( mem( "Reports bucket", share( "role", "Business Analyst", "READ",
      "SCHEDULED_OUTPUT" ), share( "role", "Report Author", "READ" ) ) );
    VfsConnectionAdmin.AdminView hidden = service.vfsAdmin().create( mem( "Board reports" ) );   // shared with nobody
    org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget target =
      new org.pentaho.platform.dataaccess.dataset.output.CloudOutputTarget( () -> service.output() );
    Path out = Files.createTempFile( "report", ".pdf" );
    Files.writeString( out, "%PDF-1.7" );
    List<String> lines = new java.util.ArrayList<>();
    java.util.function.BiConsumer<String, String> add = ( what, answer ) -> {
      lines.add( what + " " + answer );
      for ( String a : audit ) {
        lines.add( "    audit " + a );
      }
      audit.clear();
    };
    audit.clear();

    String[] ids = { v.id, hidden.id, "no-such-id" };
    String[] users = { "pat", "olga", "suzy", "admin" };
    for ( String caller : users ) {
      user.set( caller );
      add.accept( caller + " targets", answer( () -> service.output().outputTargets( null ) ) );
      add.accept( caller + " targets of pat", answer( () -> service.output().outputTargets( "pat" ) ) );
      for ( String id : ids ) {
        add.accept( caller + " describe " + id, answer( () -> target.describe( id ) ) );
        for ( String folder : new String[] { "", "reports", "../up", null } ) {
          add.accept( caller + " folders " + id + " " + folder, answer( () -> service.output().outputFolders( id, folder, null ) ) );
        }
        add.accept( caller + " folders of pat " + id, answer( () -> service.output().outputFolders( id, "", "pat" ) ) );
      }
    }
    user.set( "pat" );
    for ( String runAs : users ) {
      for ( String id : ids ) {
        for ( String folder : new String[] { "reports", "../up" } ) {
          add.accept( "check " + runAs + " " + id + " " + folder, answer( () -> target.check( id, folder, runAs ) ) );
          add.accept( "message " + runAs + " " + id + " " + folder, answer( () -> service.output().outputMessage(
            service.output().checkOutput( id, folder, runAs ), id, runAs ) ) );
        }
        for ( String key : new String[] { "reports/a.pdf", "../up/a.pdf", "/abs.pdf", "reports/" } ) {
          add.accept( "exists " + runAs + " " + id + " " + key, answer( () -> service.output().outputExists( id, key, runAs ) ) );
          add.accept( "write " + runAs + " " + id + " " + key, answer( () -> service.output().writeOutput( id, key, runAs, "Daily", out,
            false ) ) );
          add.accept( "open " + runAs + " " + id + " " + key, answer( () -> {
            target.open( id, key, runAs, "Daily", false ).close();
            return "closed";
          } ) );
        }
      }
    }
    // a folder not there yet, a missing bucket, a store that is down; a failed write
    memory.listFailure = new io.github.rmansoor.vfs.VfsException.NotFound( "Gone." );
    add.accept( "folders, no folder yet", answer( () -> service.output().outputFolders( v.id, "reports/daily", null ) ) );
    memory.listFailure = new io.github.rmansoor.vfs.VfsException.NotFound( "The bucket does not exist.",
      io.github.rmansoor.vfs.VfsException.NotFound.Missing.CONTAINER );
    add.accept( "folders, no bucket", answer( () -> service.output().outputFolders( v.id, "reports/daily", null ) ) );
    memory.listFailure = new io.github.rmansoor.vfs.VfsException.Unavailable( "The store is down." );
    add.accept( "folders, store down", answer( () -> service.output().outputFolders( v.id, "", null ) ) );
    memory.listFailure = null;
    memory.writeFailure = new io.github.rmansoor.vfs.VfsException.Unavailable( "The store is down." );
    add.accept( "write, store down", answer( () -> service.output().writeOutput( v.id, "reports/b.pdf", "pat", "Daily", out, true ) ) );
    add.accept( "open, store down", answer( () -> {
      target.open( v.id, "reports/c.pdf", "pat", "Daily", true ).close();
      return "closed";
    } ) );
    memory.writeFailure = null;
    // already there; overwriting
    add.accept( "write again", answer( () -> service.output().writeOutput( v.id, "reports/a.pdf", "pat", "Daily", out, false ) ) );
    add.accept( "open again", answer( () -> target.open( v.id, "reports/a.pdf", "pat", "Daily", false ) ) );
    add.accept( "overwrite", answer( () -> service.output().writeOutput( v.id, "reports/a.pdf", "pat", "Daily", out, true ) ) );
    // the share is taken away: the next run
    roles.put( "pat", List.of() );
    add.accept( "revoked write", answer( () -> service.output().writeOutput( v.id, "reports/d.pdf", "pat", "Daily", out, true ) ) );
    add.accept( "revoked open", answer( () -> {
      target.open( v.id, "reports/d.pdf", "pat", "Daily", true ).close();
      return "closed";
    } ) );
    for ( String n : new String[] { "a.PDF", "b.csv", "c.html", "d.htm", "e.txt", "f.xml", "g.json", "h.xlsx", "i.xls", "j.rtf", "k.zip",
      "l.png", "m", "n.docx" } ) {
      Files.writeString( out, n );
      roles.put( "pat", List.of( "Business Analyst" ) );
      service.output().writeOutput( v.id, "types/" + n, "pat", "Daily", out, true );
      lines.add( "content type " + n + " " + memory.contentTypes.get( "data/exports/types/" + n ) );
      audit.clear();
    }
    Files.deleteIfExists( out );

    String got = String.join( "\n", lines ).replace( v.id, "<reports>" ).replace( hidden.id, "<board>" ) + "\n";
    // condition (b): no audit line carries a connection's settings or secrets, only its id, name, path and the reason
    for ( String l : lines ) {
      if ( l.trim().startsWith( "audit" ) ) {
        for ( String never : List.of( "AKIAEXAMPLE", MemoryProvider.GOOD_SECRET, "us-east-1", "secretKey", "accessKey", "region" ) ) {
          assertFalse( l, l.contains( never ) );
        }
      }
    }
    if ( Boolean.getBoolean( "texts.update" ) ) {
      Files.writeString( TEXTS, got );
    }
    assertEquals( Files.readString( TEXTS ), got );
  }
}
