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

package org.pentaho.platform.dataaccess.vfs;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.rmansoor.vfs.VfsProvider;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetPermissions;
import org.pentaho.platform.dataaccess.dataset.service.InMemoryDatasetStore;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-392 (the cloud connections' CWBA-367 behaviour, kept): administrators make, test, share and delete VFS
 * connections; nobody else does; secrets are write-only; shares carry permissions.
 */
public class VfsConnectionAdminTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final List<String> audit = new ArrayList<>();
  private final VfsConnectionStore.InMemory store = new VfsConnectionStore.InMemory();
  private final InMemoryDatasetStore datasets = new InMemoryDatasetStore();
  private final MemoryProvider memory = new MemoryProvider();
  private final ObjectMapper mapper = new ObjectMapper();
  private final DatasetJson json = new DatasetJson();
  private VfsConnectionAdmin admin;
  private VfsConnectionServiceImpl service;

  @Before
  public void setUp() {
    Path key = folder.getRoot().toPath().resolve( "secrets.key" );
    CloudSecrets secrets = new CloudSecrets( () -> key );
    roles.put( "admin", List.of( "Administrator" ) );
    roles.put( "suzy", List.of( "Business Analyst" ) );
    service = new VfsConnectionServiceImpl( store, secrets, u -> roles.getOrDefault( u, List.of() ), "Administrator",
      type -> "mem".equals( type ) ? Optional.of( memory ) : Optional.empty(), audit::add );
    DatasetPermissions permissions = new DatasetPermissions() {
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
    };
    Supplier<List<VfsProvider>> providers = () -> List.of( memory );
    admin = new VfsConnectionAdmin( permissions, user::get, store, secrets, service, providers, () -> List.of( "etl" ), datasets::list, audit::add )
      .withPrincipals( () -> List.of( "Administrator", "Business Analyst", "Power User", "Report Author" ),
        () -> IntStream.range( 0, 300 ).mapToObj( i -> "user" + i ).collect( Collectors.toList() ) );
    memory.objects.put( "data/exports/sales/q1.csv", new byte[] { 1 } );
  }

  private static VfsConnectionAdmin.ShareView share( String kind, String name, String... access ) {
    VfsConnectionAdmin.ShareView s = new VfsConnectionAdmin.ShareView();
    s.kind = kind;
    s.name = name;
    s.access = Set.of( access );
    return s;
  }

  private VfsConnectionAdmin.Request request( String name, VfsConnectionAdmin.ShareView... shares ) {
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
    assertNull( admin.test( null, request( "Sales bucket" ) ) );
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    assertEquals( Map.of( "secretKey", true ), v.secrets );
    assertEquals( "admin", v.createdBy );
    assertEquals( "data", v.container );
    assertEquals( "exports", v.prefix );
    assertEquals( "Business Analyst", v.shares.get( 0 ).name );

    // the secret is in no answer, and stored only encrypted
    String listed = mapper.writeValueAsString( admin.list() ) + mapper.writeValueAsString( admin.get( v.id ) ) + mapper.writeValueAsString( v );
    assertFalse( listed, listed.contains( MemoryProvider.GOOD_SECRET ) );
    assertFalse( listed, listed.contains( "aesgcm1" ) );
    String atRest = mapper.writeValueAsString( store.get() );
    assertFalse( atRest, atRest.contains( MemoryProvider.GOOD_SECRET ) );
    assertTrue( atRest, atRest.contains( CloudSecrets.PREFIX ) );

    // editing without the secret keeps it; a wrong one fails the test, and the error doesn't repeat it
    VfsConnectionAdmin.Request edit = new VfsConnectionAdmin.Request();
    edit.settings = Map.of( "region", "us-east-2" );
    edit.secrets = null;
    admin.update( v.id, edit );
    assertNull( admin.test( v.id, null ) );
    assertEquals( MemoryProvider.GOOD_SECRET, memory.lastSecrets.get( "secretKey" ) );
    assertEquals( "us-east-2", memory.lastConnection.settings().get( "region" ) );
    VfsConnectionAdmin.Request wrong = new VfsConnectionAdmin.Request();
    wrong.secrets = Map.of( "secretKey", "not-the-secret-123" );
    String error = admin.test( v.id, wrong );
    assertNotNull( error );
    assertFalse( error, error.contains( "not-the-secret-123" ) );
    // an edit that leaves the secret null keeps it, and "" removes it (then it is required again)
    VfsConnectionAdmin.Request clear = new VfsConnectionAdmin.Request();
    clear.secrets = new LinkedHashMap<>();
    clear.secrets.put( "secretKey", "" );
    assertEquals( "secrets.secretKey", refused( () -> admin.update( v.id, clear ) ).getPath() );
    for ( String line : audit ) {
      assertFalse( line, line.contains( MemoryProvider.GOOD_SECRET ) || line.contains( "not-the-secret-123" ) );
    }
  }

  @Test
  public void nobodyButAnAdministratorManagesConnections_andTheRefusalIsAudited() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket" ) );
    user.set( "suzy" );
    assertEquals( 403, refused( () -> admin.list() ).getCode().getStatus() );
    assertEquals( 403, refused( () -> admin.get( v.id ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> admin.create( request( "Mine" ) ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> admin.update( v.id, request( "Mine" ) ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> admin.delete( v.id, true ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> admin.test( v.id, null ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> admin.types() ).getCode().getStatus() );
    assertEquals( 403, refused( () -> admin.principals( "roles", "", null ) ).getCode().getStatus() );
    assertEquals( 403, refused( () -> admin.usage( "Sales bucket" ) ).getCode().getStatus() );
    assertEquals( 1, store.get().size() );
    assertEquals( "Sales bucket", store.get().get( 0 ).getName() );
    assertTrue( audit.toString(), audit.stream().filter( l -> l.contains( "by=\"suzy\"" ) && l.endsWith( "result=refused" ) ).count() >= 9 );
  }

  @Test
  public void everyChangeIsAuditedWithoutSecretsAndSaysWhatChanged() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    VfsConnectionAdmin.Request edit = new VfsConnectionAdmin.Request();
    edit.name = "Sales data";
    edit.secrets = Map.of( "secretKey", MemoryProvider.GOOD_SECRET );
    edit.shares = List.of( share( "role", "Business Analyst", "READ", "SCHEDULED_OUTPUT" ), share( "user", "tiffany", "WRITE" ) );
    admin.update( v.id, edit );
    admin.delete( v.id, false );
    assertEquals( audit.toString(), 3, audit.size() );
    assertTrue( audit.get( 0 ), audit.get( 0 ).startsWith( "vfs-connection create by=\"admin\" id=\"" + v.id + "\" name=\"Sales bucket\" type=mem root=data/exports" ) );
    assertTrue( audit.get( 0 ), audit.get( 0 ).contains( "shares=[role:Business Analyst=READ]" ) );
    assertTrue( audit.get( 1 ), audit.get( 1 ).contains( "renamed from=\"Sales bucket\"" ) );
    assertTrue( audit.get( 1 ), audit.get( 1 ).contains( "secrets changed=[secretKey]" ) );
    assertTrue( audit.get( 1 ), audit.get( 1 ).contains( "shared shares=[role:Business Analyst=READ+SCHEDULED_OUTPUT, user:tiffany=WRITE]" ) );
    assertTrue( audit.get( 2 ), audit.get( 2 ).startsWith( "vfs-connection delete by=\"admin\"" ) );
    for ( String line : audit ) {
      assertFalse( line, line.contains( MemoryProvider.GOOD_SECRET ) || line.contains( "aesgcm1" ) );
    }
  }

  @Test
  public void sharesCarryPermissionsAndTheServiceHonoursThem() throws Exception {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ" ),
      share( "role", "Business Analyst", "WRITE" ), share( "user", "tiffany", "scheduled_output" ), share( "role", " Report Author ", "READ" ) ) );
    assertEquals( "the same role twice is one share with both permissions", 3, v.shares.size() );
    assertEquals( Set.of( "READ", "WRITE" ), v.shares.get( 0 ).access );
    assertEquals( "names of permissions are read in any case", Set.of( "SCHEDULED_OUTPUT" ), v.shares.get( 1 ).access );
    assertEquals( "Report Author", v.shares.get( 2 ).name );
    assertEquals( Set.of( org.pentaho.platform.api.vfs.VfsAccess.READ, org.pentaho.platform.api.vfs.VfsAccess.WRITE ), service.accessOf( "suzy", v.id ) );
  }

  @Test
  public void sharesAreChecked() {
    for ( VfsConnectionAdmin.ShareView bad : List.of( share( "group", "x", "READ" ), share( "role", "x", "ROOT" ), share( "role", "x" ),
      share( "role", "x\ny", "READ" ) ) ) {
      assertEquals( "shares", refused( () -> admin.create( request( "Bad", bad ) ) ).getPath() );
    }
    VfsConnectionAdmin.ShareView[] many = IntStream.range( 0, 201 ).mapToObj( i -> share( "user", "u" + i, "READ" ) ).toArray( VfsConnectionAdmin.ShareView[]::new );
    assertEquals( "shares", refused( () -> admin.create( request( "Many", many ) ) ).getPath() );
    assertEquals( "nothing was saved", 0, store.get().size() );
    // a name the server doesn't know is kept, with a warning
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales", share( "role", "Ghost", "READ" ), share( "user", "nobody", "READ" ), share( "role", "Power User", "READ" ) ) );
    assertEquals( 2, v.warnings.size() );
    assertTrue( v.warnings.get( 0 ), v.warnings.get( 0 ).contains( "role \"Ghost\"" ) );
    assertEquals( 3, v.shares.size() );
  }

  @Test
  public void sharedWithIsPickedFromTheServersListsOrTyped() {
    VfsConnectionAdmin.Principals roleSearch = admin.principals( "roles", "user", null );
    assertEquals( List.of( "Power User" ), roleSearch.names );
    assertFalse( roleSearch.more );
    VfsConnectionAdmin.Principals users = admin.principals( "users", "user", 50 );
    assertEquals( 50, users.names.size() );
    assertTrue( users.more );
    assertEquals( List.of( "user7" ), admin.principals( "users", "USER7", 10 ).names.subList( 0, 1 ) );
    assertEquals( "kind", refused( () -> admin.principals( "groups", "", null ) ).getPath() );
  }

  @Test
  public void requestsAreChecked() {
    VfsConnectionAdmin.Request r = request( "Sales" );
    r.name = "bad/name";
    assertEquals( "name", refused( () -> admin.create( r ) ).getPath() );
    VfsConnectionAdmin.Request pdi = request( "ETL" );
    assertEquals( "a PDI connection's name", "name", refused( () -> admin.create( pdi ) ).getPath() );
    VfsConnectionAdmin.Request type = request( "Sales" );
    type.type = "ftp";
    assertEquals( "type", refused( () -> admin.create( type ) ).getPath() );
    VfsConnectionAdmin.Request unknown = request( "Sales" );
    unknown.settings.put( "nope", "1" );
    assertEquals( "settings.nope", refused( () -> admin.create( unknown ) ).getPath() );
    VfsConnectionAdmin.Request secretAsSetting = request( "Sales" );
    secretAsSetting.settings.put( "secretKey", "oops" );
    assertEquals( "a secret can't be sent as a setting", "settings.secretKey", refused( () -> admin.create( secretAsSetting ) ).getPath() );
    VfsConnectionAdmin.Request settingAsSecret = request( "Sales" );
    settingAsSecret.secrets.put( "region", "oops" );
    assertEquals( "secrets.region", refused( () -> admin.create( settingAsSecret ) ).getPath() );
    VfsConnectionAdmin.Request auth = request( "Sales" );
    auth.settings.put( "auth", "magic" );
    assertEquals( "settings.auth", refused( () -> admin.create( auth ) ).getPath() );
    assertEquals( "The VFS connection's \"Authentication\" must be one of keys", refused( () -> admin.create( auth ) ).getMessage() );
    VfsConnectionAdmin.Request noKey = request( "Sales" );
    noKey.secrets = new LinkedHashMap<>();
    DatasetApiException named = refused( () -> admin.create( noKey ) );
    assertEquals( "secrets.secretKey", named.getPath() );
    assertEquals( "a message calls the field what the form calls it", "The VFS connection's \"Secret key\" is required", named.getMessage() );
    VfsConnectionAdmin.Request noAccess = request( "Sales" );
    noAccess.settings.remove( "accessKey" );
    assertEquals( "settings.accessKey", refused( () -> admin.create( noAccess ) ).getPath() );
    VfsConnectionAdmin.Request badEndpoint = request( "Sales" );
    badEndpoint.settings.put( "endpoint", "ftp://x" );
    assertEquals( "settings.endpoint", refused( () -> admin.create( badEndpoint ) ).getPath() );
    for ( String bucket : new String[] { "", "a/b", "..", "x\ny" } ) {
      VfsConnectionAdmin.Request c = request( "Sales" );
      c.container = bucket;
      assertEquals( bucket, "container", refused( () -> admin.create( c ) ).getPath() );
    }
    for ( String prefix : new String[] { "../x", "a/../b", "a\\b", "a%2e%2e" } ) {
      VfsConnectionAdmin.Request c = request( "Sales" );
      c.prefix = prefix;
      assertEquals( prefix, "prefix", refused( () -> admin.create( c ) ).getPath() );
    }
    VfsConnectionAdmin.Request slashes = request( "Sales" );
    slashes.prefix = "/exports/";
    assertEquals( "exports", admin.create( slashes ).prefix );
    VfsConnectionAdmin.Request dup = request( "sales" );
    assertEquals( "a name is unique ignoring case", "name", refused( () -> admin.create( dup ) ).getPath() );
    assertEquals( 1, store.get().size() );
  }

  @Test
  public void theProvidersOwnChecksAreRunToo() {
    // the strict provider needs both keys: dropping the access key the way a UI might is refused by name, not by a crash
    VfsConnectionAdmin.Request r = request( "Sales" );
    r.settings.put( "region", "x".repeat( 5000 ) );
    assertEquals( "settings.region", refused( () -> admin.create( r ) ).getPath() );
  }

  @Test
  public void aConnectionDatasetsReadFromCannotBeRenamedAndAsksBeforeItIsDeleted() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket" ) );
    datasets.create( json.read( "{\"schemaVersion\":1,\"id\":\"sales\",\"name\":\"Sales\",\"owner\":\"suzy\",\"source\":{\"type\":\"FILE\",\"file\":{\"format\":\"CSV\","
      + "\"headerRow\":true,\"remote\":{\"connection\":\"Sales bucket\",\"folder\":\"sales\",\"pattern\":\"sales-*.csv\"}}},"
      + "\"columns\":[{\"name\":\"region\",\"sourceName\":\"region\",\"type\":\"STRING\"}]}" ) );
    assertEquals( 1, admin.usage( "Sales bucket" ).size() );
    VfsConnectionAdmin.Request rename = new VfsConnectionAdmin.Request();
    rename.name = "Sales data";
    assertEquals( 409, refused( () -> admin.update( v.id, rename ) ).getCode().getStatus() );
    assertEquals( "Sales bucket", admin.get( v.id ).name );
    assertEquals( 409, refused( () -> admin.delete( v.id, false ) ).getCode().getStatus() );
    assertEquals( 1, store.get().size() );
    admin.delete( v.id, true );
    assertEquals( 0, store.get().size() );
    assertEquals( 404, refused( () -> admin.delete( v.id, true ) ).getCode().getStatus() );
  }

  /** A file dataset reading from a connection: by its id when {@code connectionId} is set, else by name. */
  void remoteDataset( String id, String connection, String connectionId, String kind ) {
    datasets.create( json.read( "{\"schemaVersion\":1,\"id\":\"" + id + "\",\"name\":\"D " + id + "\",\"owner\":\"suzy\","
      + "\"source\":{\"type\":\"FILE\",\"file\":{\"format\":\"CSV\",\"headerRow\":true,\"remote\":{\"connection\":\""
      + connection + "\"" + ( connectionId == null ? "" : ",\"connectionId\":\"" + connectionId + "\"" )
      + ( kind == null ? "" : ",\"connectionKind\":\"" + kind + "\"" ) + ",\"folder\":\"f\",\"pattern\":\"*.csv\"}}},"
      + "\"columns\":[{\"name\":\"region\",\"sourceName\":\"region\",\"type\":\"STRING\"}]}" ) );
  }

  @Test
  public void theUsageServiceFindsTheDatasetsThatReadFromAConnection() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket" ) );
    remoteDataset( "byid", "Old name", v.id, null );
    remoteDataset( "byname", "SALES BUCKET", null, null );
    remoteDataset( "otherid", "Sales bucket", "another-connection", null );
    remoteDataset( "pdi", "Sales bucket", null, "pdi" );
    List<org.pentaho.platform.api.vfs.IVfsConnectionUsage.VfsConnectionUse> uses =
      new VfsConnectionUsageImpl( datasets::list ).uses( v.id, "Sales bucket" );
    assertEquals( List.of( "byid true", "byname false" ), uses.stream().map( u -> u.datasetId() + " " + u.byId() )
      .sorted().collect( Collectors.toList() ) );
    assertEquals( "suzy", uses.get( 0 ).owner() );
    // the admin screen answers the same
    assertEquals( 2, admin.usage( "Sales bucket" ).size() );
  }

  @Test
  public void typesComeFromTheProvidersOnTheServer() throws Exception {
    List<VfsConnectionAdmin.TypeView> types = admin.types();
    assertEquals( 1, types.size() );
    VfsConnectionAdmin.TypeView t = types.get( 0 );
    assertEquals( "mem", t.key );
    assertEquals( List.of( "keys" ), t.auth );
    assertEquals( List.of( "auth", "accessKey", "secretKey", "region" ), t.fields.stream().map( f -> f.name ).collect( Collectors.toList() ) );
    assertTrue( t.fields.stream().filter( f -> f.name.equals( "secretKey" ) ).findFirst().orElseThrow().secret );
    assertEquals( "an authentication field with the methods as its choices", List.of( "keys" ), t.fields.get( 0 ).choices );
    assertNull( t.presets );
    assertFalse( mapper.writeValueAsString( types ).contains( MemoryProvider.GOOD_SECRET ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Review of #41: the old fields change the saved shares, as they changed the old settings

  /** The shares of a saved connection as name:ACCESS,ACCESS, in order. */
  private static List<String> shown( VfsConnectionAdmin.AdminView v ) {
    return v.shares.stream().map( s -> s.kind + " " + s.name + ":" + String.join( ",", s.access ) ).collect( Collectors.toList() );
  }

  private VfsConnectionAdmin.Request oldFields( Boolean allowOutput, List<String> roles, List<String> users ) {
    VfsConnectionAdmin.Request r = new VfsConnectionAdmin.Request();
    r.allowOutput = allowOutput;
    r.roles = roles;
    r.users = users;
    return r;
  }

  @Test
  public void allowOutputAloneChangesTheSavedSharesInBothDirections() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ", "SCHEDULED_OUTPUT" ),
      share( "user", "pat", "READ" ) ) );

    VfsConnectionAdmin.AdminView off = admin.update( v.id, oldFields( false, null, null ) );
    assertEquals( "output is taken from every share", List.of( "role Business Analyst:READ", "user pat:READ" ), shown( off ) );
    roles.put( "suzy", List.of( "Business Analyst" ) );
    assertEquals( "and the next check says so", false, service.usable( "suzy", org.pentaho.platform.api.vfs.VfsAccess.SCHEDULED_OUTPUT )
      .stream().anyMatch( c -> c.name().equals( "Sales bucket" ) ) );

    VfsConnectionAdmin.AdminView on = admin.update( v.id, oldFields( true, null, null ) );
    assertEquals( "output goes to everyone who may read", List.of( "role Business Analyst:READ,SCHEDULED_OUTPUT", "user pat:READ,SCHEDULED_OUTPUT" ),
      shown( on ) );
    assertTrue( service.usable( "suzy", org.pentaho.platform.api.vfs.VfsAccess.SCHEDULED_OUTPUT ).stream().anyMatch( c -> c.name().equals( "Sales bucket" ) ) );
  }

  @Test
  public void rolesAndUsersLeftOutKeepWhatIsSavedAndAllowOutputLeftOutKeepsTheSetting() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ", "SCHEDULED_OUTPUT" ),
      share( "user", "pat", "READ", "SCHEDULED_OUTPUT" ) ) );

    // only roles are sent: the users stay, and a new role gets what the connection had (output)
    VfsConnectionAdmin.AdminView v2 = admin.update( v.id, oldFields( null, List.of( "Business Analyst", "Power User" ), null ) );
    assertEquals( List.of( "role Business Analyst:READ,SCHEDULED_OUTPUT", "user pat:READ,SCHEDULED_OUTPUT", "role Power User:READ,SCHEDULED_OUTPUT" ),
      shown( v2 ) );

    // without output the setting is kept the other way round: nobody gains it
    VfsConnectionAdmin.AdminView plain = admin.create( request( "Archive", share( "role", "Business Analyst", "READ" ) ) );
    VfsConnectionAdmin.AdminView p2 = admin.update( plain.id, oldFields( null, null, List.of( "pat" ) ) );
    assertEquals( List.of( "role Business Analyst:READ", "user pat:READ" ), shown( p2 ) );
  }

  @Test
  public void aNameLeftOutOfRolesIsNoLongerSharedWithButAWritePermissionOfOneThatStaysIsKept() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ", "WRITE" ),
      share( "role", "Power User", "READ" ), share( "role", "Administrator", "SCHEDULED_OUTPUT" ) ) );
    VfsConnectionAdmin.AdminView v2 = admin.update( v.id, oldFields( null, List.of( "Business Analyst" ), null ) );
    assertEquals( "Power User is out; WRITE stays where the old fields can't see it; the output-only share stays",
      List.of( "role Business Analyst:READ,WRITE", "role Administrator:SCHEDULED_OUTPUT" ), shown( v2 ) );

    // turning output off also removes a share that only sent output
    VfsConnectionAdmin.AdminView off = admin.update( v.id, oldFields( false, null, null ) );
    assertEquals( List.of( "role Business Analyst:READ,WRITE" ), shown( off ) );
  }

  @Test
  public void aNewRoleGetsOutputOnlyWhenOneThatMayReadHasIt() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Administrator", "SCHEDULED_OUTPUT" ) ) );
    assertEquals( List.of( "role Administrator:SCHEDULED_OUTPUT", "role Power User:READ" ),
      shown( admin.update( v.id, oldFields( null, List.of( "Power User" ), null ) ) ) );
  }

  @Test
  public void allowOutputWithNobodyToApplyItToIsRefusedNotIgnored() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket" ) );
    DatasetApiException e = refused( () -> admin.update( v.id, oldFields( true, null, null ) ) );
    assertEquals( 400, e.getCode().getStatus() );
    assertTrue( e.getMessage(), e.getMessage().contains( "nobody" ) );
    assertEquals( "nothing was changed", 0, admin.get( v.id ).shares.size() );
  }

  @Test
  public void theNewSharesWinWhenBothKindsAreSent() {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    VfsConnectionAdmin.Request r = new VfsConnectionAdmin.Request();
    r.shares = List.of( share( "user", "pat", "READ", "WRITE" ) );
    r.roles = List.of( "Power User" );
    r.allowOutput = true;
    assertEquals( List.of( "user pat:READ,WRITE" ), shown( admin.update( v.id, r ) ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Review of #41: a file that can't be trusted is never replaced, and two saves never undo each other

  @Test
  public void aSaveIsRefusedWithAReasonWhenTheFileOfConnectionsCantBeTrusted() {
    VfsConnectionAdmin.AdminView kept = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );
    List<VfsConnectionRecord> saved = store.get();
    VfsConnectionStore untrusting = new VfsConnectionStore() {
      @Override
      public List<VfsConnectionRecord> get() {
        return new ArrayList<>();                      // what the service sees: nothing is used
      }

      @Override
      public List<VfsConnectionRecord> getForChange() {
        throw new VfsConnectionStore.Untrusted( "The file that holds the VFS connections isn't administrator-only any more", null );
      }

      @Override
      public void set( List<VfsConnectionRecord> connections ) {
        fail( "a save must not write over a file that can't be trusted" );
      }
    };
    VfsConnectionAdmin blocked = new VfsConnectionAdmin( new DatasetPermissions() {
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
        return true;
      }
    }, user::get, untrusting, new CloudSecrets( () -> folder.getRoot().toPath().resolve( "secrets.key" ) ), service, () -> List.of( memory ),
      () -> List.of(), datasets::list, audit::add );
    for ( Runnable change : List.<Runnable>of( () -> blocked.create( request( "New one" ) ), () -> blocked.update( kept.id, request( "Renamed" ) ),
      () -> blocked.delete( kept.id, true ) ) ) {
      DatasetApiException e = refused( change );
      assertEquals( 409, e.getCode().getStatus() );
      assertTrue( e.getMessage(), e.getMessage().contains( "isn't administrator-only" ) && e.getMessage().contains( "Restore" ) );
    }
    assertEquals( "the connections are as they were", saved.size(), store.get().size() );
  }

  @Test
  public void twoSavesAtTheSameMomentFromTwoRequestsDontUndoEachOther() throws Exception {
    VfsConnectionAdmin.AdminView v = admin.create( request( "Sales bucket", share( "role", "Business Analyst", "READ" ),
      share( "role", "Power User", "READ" ) ) );
    // every read waits a moment, so that two requests that were not held apart would both read the same list
    VfsConnectionStore slow = new VfsConnectionStore() {
      @Override
      public List<VfsConnectionRecord> get() {
        List<VfsConnectionRecord> copy = store.get();
        try {
          Thread.sleep( 150 );
        } catch ( InterruptedException e ) {
          Thread.currentThread().interrupt();
        }
        return copy;
      }

      @Override
      public void set( List<VfsConnectionRecord> connections ) {
        store.set( connections );
      }
    };
    DatasetPermissions allowed = new DatasetPermissions() {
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
        return true;
      }
    };
    // each request builds its own admin, as the REST layer does
    java.util.function.Supplier<VfsConnectionAdmin> perRequest = () -> new VfsConnectionAdmin( allowed, user::get, slow,
      new CloudSecrets( () -> folder.getRoot().toPath().resolve( "secrets.key" ) ), service, () -> List.of( memory ), () -> List.of(),
      datasets::list, audit::add );

    java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool( 2 );
    try {
      java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch( 1 );
      java.util.concurrent.Future<?> removes = pool.submit( () -> {
        go.await();
        return perRequest.get().update( v.id, request( "Sales bucket", share( "role", "Business Analyst", "READ" ) ) );   // Power User removed
      } );
      java.util.concurrent.Future<?> adds = pool.submit( () -> {
        go.await();
        return perRequest.get().create( request( "Archive", share( "role", "Business Analyst", "READ" ) ) );              // a second connection
      } );
      go.countDown();
      removes.get( 20, java.util.concurrent.TimeUnit.SECONDS );
      adds.get( 20, java.util.concurrent.TimeUnit.SECONDS );
    } finally {
      pool.shutdownNow();
    }
    assertEquals( "the new connection is not lost", 2, store.get().size() );
    assertEquals( "the removed share does not come back", List.of( "Business Analyst" ),
      store.byId( v.id ).get().getShares().stream().map( VfsConnectionRecord.Share::getName ).collect( Collectors.toList() ) );
  }
}
