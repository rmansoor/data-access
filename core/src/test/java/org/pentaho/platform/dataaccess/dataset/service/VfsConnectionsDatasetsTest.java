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

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.api.vfs.VfsConnectionException;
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
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.dataaccess.vfs.FakeVfsService;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionRecord;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionStore;
import org.pentaho.platform.dataaccess.vfs.VfsConnectionUsageImpl;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Datasets on Helix VFS connections (CWBA-367, CWBA-376), through the platform's VFS connections service (CWBA-392,
 * CWBA-393): the same behaviour through {@code DatasetService}, with the same messages. Since CWBA-573 the connections
 * are made and shared, and scheduled output is sent, by the helix-cloud-storage plugin (its own tests); here they are
 * written straight to the store, and the service is {@link FakeVfsService}, as the plugin answers.
 */
public class VfsConnectionsDatasetsTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private Connection db;
  private DatasetService service;
  private final VfsConnectionStore.InMemory stored = new VfsConnectionStore.InMemory();
  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final FakeVfsService memory = new FakeVfsService( stored, u -> roles.getOrDefault( u, List.of() ), "Administrator" );
  /** The service PentahoSystem has: null when the cloud storage plugin isn't there. */
  private final AtomicReference<org.pentaho.platform.api.vfs.IVfsConnectionService> installed = new AtomicReference<>( memory );
  private final DatasetJson json = new DatasetJson();
  private final List<String> audit = new ArrayList<>();
  private final InMemoryDatasetStore datasets = new InMemoryDatasetStore();

  /** PDI's own connections: "etl", that datasets haven't been allowed, and any a test adds. */
  private final List<String> pdiNames = new ArrayList<>( List.of( "etl" ) );
  private final FileConnectionAccess.InMemory pdiAllowed = new FileConnectionAccess.InMemory();
  /** What was read from a PDI connection, by name: none of it should be, where a VFS one is meant. */
  private final List<String> pdiRead = new ArrayList<>();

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
    List<FileConnectionAccess.Allowed> a = new ArrayList<>( pdiAllowed.get() );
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
      .withVfs( stored, new CloudSecrets( () -> key ), u -> roles.getOrDefault( u, List.of() ) )
      .withVfsService( installed::get ).withVfsAudit( audit::add );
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

  // ---- connections, as the cloud storage plugin saves them (its own tests cover making and sharing them) ----

  private static VfsConnectionRecord.Share share( String kind, String name, String... access ) {
    return new VfsConnectionRecord.Share( kind, name, new LinkedHashSet<>( List.of( access ) ) );
  }

  private static VfsConnectionRecord mem( String name, VfsConnectionRecord.Share... shares ) {
    VfsConnectionRecord r = new VfsConnectionRecord();
    r.setId( UUID.randomUUID().toString() );
    r.setName( name );
    r.setType( "mem" );
    r.setSettings( new LinkedHashMap<>( Map.of( "auth", "keys", "accessKey", "AKIAEXAMPLE", "region", "us-east-1" ) ) );
    r.setContainer( "data" );
    r.setPrefix( "exports" );
    r.setShares( new ArrayList<>( List.of( shares ) ) );
    return r;
  }

  /** Saves it; answers its id. */
  private String create( VfsConnectionRecord r ) {
    List<VfsConnectionRecord> all = stored.get();
    all.add( r );
    stored.set( all );
    return r.getId();
  }

  private void change( String id, java.util.function.Consumer<VfsConnectionRecord> how ) {
    List<VfsConnectionRecord> all = stored.get();
    all.stream().filter( c -> c.getId().equals( id ) ).forEach( how );
    stored.set( all );
  }

  private void reshare( String id, VfsConnectionRecord.Share... shares ) {
    change( id, c -> c.setShares( new ArrayList<>( List.of( shares ) ) ) );
  }

  private void rename( String id, String name ) {
    change( id, c -> c.setName( name ) );
  }

  private void remove( String id ) {
    List<VfsConnectionRecord> all = stored.get();
    all.removeIf( c -> c.getId().equals( id ) );
    stored.set( all );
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
  public void onlyThoseItIsSharedWithUseItAndOnlyUnderItsRoot() throws Exception {
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    create( mem( "Finance" ) );

    // a Business Analyst sees the shared one (by name and type only), browses under the prefix, and builds a dataset
    user.set( "suzy" );
    assertEquals( List.of( "Sales bucket" ), service.fileConnections().stream().map( c -> c.name ).collect( Collectors.toList() ) );
    assertEquals( List.of( "sales" ), service.remoteFolders( "Sales bucket", "" ) );
    assertEquals( "sales-2026-12-02.csv", service.remoteFiles( "Sales bucket", "sales", "*.csv" ).get( 0 ).name );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    DatasetService.Pulled p = service.pull( "sales", s.getVersion(), false );
    assertEquals( "sales-2026-12-02.csv", p.file.getName() );
    assertFalse( json.write( p.dataset.getDefinition() ).contains( "AKIAEXAMPLE" ) );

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
    create( mem( "Sales bucket", share( "user", "suzy", "READ" ) ) );
    user.set( "suzy" );
    String version = service.create( remote( "Sales bucket", "sales" ) ).getVersion();
    for ( String gone : List.of( "There is no folder sales.", "There is nothing at sales." ) ) {
      memory.listFailure = new VfsConnectionException( VfsConnectionException.Kind.NOT_FOUND, gone );
      assertEquals( List.of(), service.remoteFiles( "Sales bucket", "sales", null ) );
      assertEquals( List.of(), service.remoteFolders( "Sales bucket", "sales" ) );
      assertTrue( refused( () -> service.pull( "sales", version, false ) ).getMessage().startsWith( "No file in sales" ) );
    }
    // the service marks a missing bucket or container by the exception's type (VfsMissing: data-access's, or the cloud
    // storage plugin's own of that name), whatever its words
    for ( String words : List.of( "The bucket does not exist.", "There is no folder sales." ) ) {
      memory.listFailure = new org.pentaho.platform.dataaccess.vfs.VfsMissing( words );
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
  public void everyRefusedReadIsAudited() {
    String v = create( mem( "Sales bucket", share( "user", "suzy", "READ" ), share( "user", "pat", "READ" ) ) );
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
    reshare( v, share( "user", "pat", "READ" ) );
    audit.clear();
    refused( () -> service.pull( "sales", version, false ) );
    audited( "list", "suzy", "\"Sales bucket\"", "sales", "FORBIDDEN" );
    user.set( "suzy" );
    refused( () -> service.pull( "sales", version, false ) );
    audited( "list", "suzy", "\"Sales bucket\"", "sales", "FORBIDDEN" );
    user.set( "admin" );

    // the connection is deleted: the dataset's next fetch
    remove( v );
    audit.clear();
    refused( () -> service.pull( "sales", version, false ) );
    audited( "list", "admin", "\"Sales bucket\"", "sales", "NOT_FOUND" );
  }

  @Test
  public void revokingAccessStopsTheOwnersDatasetsFromFetching() throws Exception {
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    s = service.pull( "sales", s.getVersion(), false ).dataset;

    // fail closed: the role's share is removed, so suzy's dataset no longer fetches, even when an administrator runs it
    user.set( "admin" );
    reshare( v );
    String version = s.getVersion();
    DatasetApiException e = refused( () -> service.pull( "sales", version, false ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertTrue( e.getMessage(), e.getMessage().contains( "its owner, suzy, may no longer use" ) );
    user.set( "suzy" );
    assertEquals( org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), refused( () -> service.pull( "sales", version, false ) ).getMessage() );

    // the same by taking the role from suzy: her next fetch fails with no change to the connection
    user.set( "admin" );
    reshare( v, share( "role", "Business Analyst", "READ" ) );
    user.set( "suzy" );
    s = service.pull( "sales", version, false ).dataset;
    roles.put( "suzy", List.of( "Authenticated" ) );
    String again = s.getVersion();
    assertEquals( 403, refused( () -> service.pull( "sales", again, false ) ).getCode().getStatus() );

    // what the cloud storage plugin checks before a delete: the datasets that read from it
    roles.put( "suzy", List.of( "Business Analyst" ) );
    user.set( "admin" );
    assertEquals( List.of( "sales" ), service.vfsUsage().uses( v, "Sales bucket" ).stream().map( u -> u.datasetId() )
      .collect( Collectors.toList() ) );
    remove( v );
    assertEquals( "deleted: the same answer as not shared", org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), refused( () -> service.pull( "sales", again, false ) ).getMessage() );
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
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    assertEquals( "vfs", remoteOf( s ).getConnectionKind() );
    assertEquals( v, remoteOf( s ).getConnectionId() );
    com.fasterxml.jackson.databind.JsonNode saved = new com.fasterxml.jackson.databind.ObjectMapper().readTree( json.write( s.getDefinition() ) );
    assertEquals( "it is in the stored JSON", "vfs", saved.at( "/source/file/remote/connectionKind" ).asText() );
    assertEquals( v, saved.at( "/source/file/remote/connectionId" ).asText() );

    // what a client sends for them is not trusted: the server decides again when the name changes, and keeps them otherwise
    DatasetDefinition forged = remote( "Sales bucket", "sales" );
    forged.getSource().getFile().getRemote().setConnectionKind( "pdi" );
    forged.getSource().getFile().getRemote().setConnectionId( "someone-elses" );
    StoredDataset again = service.update( "sales", forged, s.getVersion() );
    assertEquals( "vfs", remoteOf( again ).getConnectionKind() );
    assertEquals( v, remoteOf( again ).getConnectionId() );
  }

  @Test
  public void aRenamedVfsConnectionStillServesTheDatasetsSavedWithIt() throws Exception {
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );

    // the connection is deleted, and a new one takes its name, with different data under it
    user.set( "admin" );
    remove( v );
    memory.objects.put( "data/exports/sales/sales-2027-01-01.csv", "region,amount\nSomeone,99\n".getBytes( StandardCharsets.UTF_8 ) );
    memory.modified.put( "data/exports/sales/sales-2027-01-01.csv", Instant.parse( "2027-01-01T06:00:00Z" ) );
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );

    user.set( "suzy" );
    String version = s.getVersion();
    DatasetApiException e = refused( () -> service.pull( "sales", version, false ) );
    assertEquals( 403, e.getCode().getStatus() );
    assertEquals( org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), e.getMessage() );
  }

  @Test
  public void aPdiConnectionWithTheSameNameNeverStandsInForAVfsOne() throws Exception {
    // the PDI connection "etl" exists (and datasets aren't allowed to use it); a VFS connection is named the same
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    assertEquals( v, remoteOf( saved ).getConnectionId() );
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
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    pdiConnection( "SALES bucket" );
    pdiConnection( "Landing" );
    user.set( "tiffany" );
    assertEquals( List.of( "Landing" ), service.fileConnections().stream().map( c -> c.name ).collect( Collectors.toList() ) );
    user.set( "suzy" );
    assertEquals( List.of( "Sales bucket", "Landing" ), service.fileConnections().stream().map( c -> c.name ).collect( Collectors.toList() ) );
  }

  @Test
  public void aDeliberateSaveRepairsADatasetWhoseConnectionWasReplacedButAFetchNeverDoes() throws Exception {
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset s = service.create( remote( "Sales bucket", "sales" ) );
    user.set( "admin" );
    remove( v );
    String replacement = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );

    user.set( "suzy" );
    String version = s.getVersion();
    assertEquals( org.pentaho.platform.dataaccess.vfs.ConnectionRefusal.named( "Sales bucket" ), refused( () -> service.pull( "sales", version, false ) ).getMessage() );
    assertEquals( "a fetch keeps the old id", v, remoteOf( datasets.load( "sales" ).get() ).getConnectionId() );

    // choosing "Sales bucket" again in the editor sends the same name: the save decides again, as the old id is gone
    StoredDataset repaired = service.update( "sales", remote( "Sales bucket", "sales" ), version );
    assertEquals( "vfs", remoteOf( repaired ).getConnectionKind() );
    assertEquals( replacement, remoteOf( repaired ).getConnectionId() );
    assertEquals( "sales-2026-12-02.csv", service.pull( "sales", repaired.getVersion(), false ).file.getName() );
  }

  @Test
  public void afterARenameTheEditorShowsTheConnectionsNameNowAndASaveKeepsIt() throws Exception {
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    assertEquals( v, remoteOf( saved ).getConnectionId() );

    // someone who may not read the connection is shown the saved name, not the new one
    all = stored.get();
    all.get( 0 ).setName( "Sales 2027" );
    stored.set( all );
    roles.put( "suzy", List.of( "Authenticated" ) );
    assertEquals( "Sales archive", remoteOf( service.get( "sales" ) ).getConnection() );
  }

  @Test
  public void anExportCarriesNoConnectionIdAndAnImportNeverKeepsAForeignOne() throws Exception {
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    assertEquals( v, remoteOf( datasets.load( "sales" ).get() ).getConnectionId() );

    service.delete( "sales", datasets.load( "sales" ).get().getVersion(), true );
    service.importPackage( pkg, true, false, null );
    DatasetDefinition.RemoteSource imported = remoteOf( datasets.load( "sales" ).get() );
    assertEquals( "vfs", imported.getConnectionKind() );
    assertEquals( "found here by its name", v, imported.getConnectionId() );
    assertFalse( json.write( datasets.load( "sales" ).get().getDefinition() ).contains( "id-on-another-server" ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Renaming a connection that datasets keep by id

  private StoredDataset dataset( String id, String connection ) {
    DatasetDefinition d = remote( connection, "sales" );
    d.setId( id );
    d.setName( "Sales " + id );
    return service.create( d );
  }

  @Test
  public void datasetsThatKeepAConnectionsIdKeepWorkingAfterARenameAlsoFromASchedule() throws Exception {
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    StoredDataset one = dataset( "one", "Sales bucket" );
    dataset( "two", "Sales bucket" );

    user.set( "admin" );
    rename( v, "Sales archive" );

    user.set( "suzy" );
    assertEquals( "sales-2026-12-02.csv", service.pull( "one", one.getVersion(), false ).file.getName() );
    DatasetRefresh scheduled = service.reload( "two", DatasetRefresh.Trigger.SCHEDULE );
    assertEquals( scheduled.getError(), DatasetRefresh.State.SUCCEEDED, scheduled.getState() );
    assertEquals( "the editor shows the name now", "Sales archive", remoteOf( service.get( "two" ) ).getConnection() );

    // they still count as using it, by id, whatever name they show
    user.set( "admin" );
    List<org.pentaho.platform.api.vfs.IVfsConnectionUsage.VfsConnectionUse> uses = service.vfsUsage().uses( v, "Sales archive" );
    assertEquals( List.of( "one", "two" ), uses.stream().map( u -> u.datasetId() ).sorted().collect( Collectors.toList() ) );
    assertTrue( "both keep the id", uses.stream().allMatch( u -> u.byId() ) );
  }

  @Test
  public void twoConnectionsThatSwapNamesNeverServeEachOthersDatasets() throws Exception {
    String alpha = create( mem( "Alpha", share( "role", "Business Analyst", "READ" ) ) );
    VfsConnectionRecord b = mem( "Beta", share( "role", "Business Analyst", "READ" ) );
    b.setPrefix( "other" );
    String beta = create( b );
    drop( "data/other/sales/sales-beta.csv", "region,amount\nBeta,1\n", "2026-12-03T06:00:00Z" );
    user.set( "suzy" );
    StoredDataset onAlpha = dataset( "on-alpha", "Alpha" );
    StoredDataset onBeta = dataset( "on-beta", "Beta" );

    // swap: Alpha -> Gamma, Beta -> Alpha, Gamma -> Beta (names are unique ignoring case, so it takes three steps)
    user.set( "admin" );
    rename( alpha, "Gamma" );
    rename( beta, "Alpha" );
    rename( alpha, "Beta" );

    user.set( "suzy" );
    assertEquals( "the first connection's file", "sales-2026-12-02.csv", service.pull( "on-alpha", onAlpha.getVersion(), false ).file.getName() );
    assertEquals( "the second connection's file", "sales-beta.csv", service.pull( "on-beta", onBeta.getVersion(), false ).file.getName() );
    assertEquals( alpha, remoteOf( datasets.load( "on-alpha" ).get() ).getConnectionId() );
    assertEquals( "shown by the name it has now", "Beta", remoteOf( service.get( "on-alpha" ) ).getConnection() );
    assertEquals( "Alpha", remoteOf( service.get( "on-beta" ) ).getConnection() );

    // saving what the editor shows keeps each on its own connection
    StoredDataset shown = service.get( "on-alpha" );
    StoredDataset saved = service.update( "on-alpha", json.read( json.write( shown.getDefinition() ) ), shown.getVersion() );
    assertEquals( alpha, remoteOf( saved ).getConnectionId() );
    // and a dataset made now on "Alpha" is on the second connection
    assertEquals( beta, remoteOf( dataset( "new-alpha", "Alpha" ) ).getConnectionId() );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-515: the connection's root, an empty folder

  @Test
  public void filesAtTheConnectionsRootAreListedPreviewedLoadedAndReloaded() throws Exception {
    drop( "data/exports/sales-root.csv", "region,amount\nRoot,7\nTop,8\n", "2026-12-04T06:00:00Z" );
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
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
    String payroll = create( mem( "Payroll" ) );   // shared with nobody
    user.set( "suzy" );
    String listUnshared = shown( refused( () -> service.remoteFiles( "Payroll", "", null ) ) );
    String foldersUnshared = shown( refused( () -> service.remoteFolders( "Payroll", "" ) ) );
    user.set( "admin" );
    audit.clear();
    remove( payroll );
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
    String v = create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    user.set( "suzy" );
    String version = service.create( remote( "Sales bucket", "sales" ) ).getVersion();
    user.set( "admin" );
    reshare( v );
    user.set( "suzy" );
    audit.clear();
    String unshared = shown( refused( () -> service.pull( "sales", version, false ) ) );
    assertTrue( audit.toString(), audit.get( 0 ).endsWith( "result=refused FORBIDDEN" ) );
    user.set( "admin" );
    remove( v );
    user.set( "suzy" );
    audit.clear();
    assertEquals( unshared, shown( refused( () -> service.pull( "sales", version, false ) ) ) );
    assertTrue( "the administrators' log keeps the reason: " + audit, audit.get( 0 ).endsWith( "result=refused NOT_FOUND" ) );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-573: without the cloud storage plugin

  @Test
  public void withoutTheServiceThereAreNoVfsConnectionsAndPdiOnesStillWork() throws Exception {
    create( mem( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    pdiConnection( "Landing" );
    user.set( "suzy" );
    String version = service.create( remote( "Sales bucket", "sales" ) ).getVersion();
    installed.set( null );

    assertEquals( "a VFS connection's name is never offered as a PDI one either", List.of( "Landing" ),
      service.fileConnections().stream().map( c -> c.name ).collect( Collectors.toList() ) );
    for ( Runnable r : List.<Runnable>of( () -> service.remoteFiles( "Sales bucket", "sales", null ),
      () -> service.remoteFolders( "Sales bucket", "" ), () -> service.pull( "sales", version, false ) ) ) {
      DatasetApiException e = refused( r );
      assertEquals( DatasetApiException.Code.SOURCE_FAILED, e.getCode() );
      assertTrue( e.getMessage(), e.getMessage().contains( "helix-cloud-storage" ) );
      assertFalse( e.getMessage(), e.getMessage().contains( "Sales bucket" ) );
    }
    assertEquals( "the saved name is shown as it is", "Sales bucket", remoteOf( service.get( "sales" ) ).getConnection() );
    assertEquals( "and the source is still a VFS one", "vfs", remoteOf( datasets.load( "sales" ).get() ).getConnectionKind() );
    assertEquals( List.of(), pdiRead );

    // the plugin starts: the same dataset fetches again
    installed.set( memory );
    assertEquals( "sales-2026-12-02.csv", service.pull( "sales", version, false ).file.getName() );
  }

  @Test
  public void aServiceThatCantBeReachedCountsAsNone() {
    VfsDatasetFiles files = new VfsDatasetFiles( user::get, () -> {
      throw new IllegalStateException( "no platform" );
    }, r -> true, ( u, id, name, op, path, kind ) -> fail( "nothing of a connection's was asked for" ) );
    assertEquals( List.of(), files.usable() );
    assertEquals( java.util.Optional.empty(), files.currentName( "6d1c" ) );
    DatasetDefinition.RemoteSource r = new DatasetDefinition.RemoteSource();
    r.setConnection( "Sales bucket" );
    r.setFolder( "" );
    assertEquals( VfsDatasetFiles.NO_SERVICE, refused( () -> files.folders( r ) ).getMessage() );
  }
}
