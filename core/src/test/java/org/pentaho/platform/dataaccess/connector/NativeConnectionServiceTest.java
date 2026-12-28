/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService.Access;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService.Request;
import org.pentaho.platform.dataaccess.connector.NativeConnectionService.ShareView;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-717: native connector connections. Only data source managers make, see, change, test and delete them; secrets
 * are sealed, write-only and never in an answer, an error or a log line; users get only what is shared with them,
 * checked again at every use.
 */
public class NativeConnectionServiceTest {

  static final String TOKEN = "tok-3f9a-SECRET-77";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final AtomicBoolean manager = new AtomicBoolean( true );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final List<String> audit = new ArrayList<>();
  private final NativeConnectionStore.InMemory store = new NativeConnectionStore.InMemory();
  private final FakeConnectors connectors = new FakeConnectors();
  private final ObjectMapper mapper = new ObjectMapper();
  private NativeConnectionService service;

  @Before
  public void setUp() {
    roles.put( "admin", List.of( "Administrator" ) );
    roles.put( "suzy", List.of( "Business Analyst" ) );
    roles.put( "tiffany", List.of( "Report Author" ) );
    service = service( store );
  }

  private NativeConnectionService service( NativeConnectionStore s ) {
    return new NativeConnectionService( s, new CloudSecrets( () -> folder.getRoot().toPath().resolve( "secrets.key" ) ),
      connectors, manager::get, user::get, u -> roles.getOrDefault( u, List.of() ), "Administrator", audit::add,
      Clock.fixed( Instant.parse( "2026-12-22T10:00:00Z" ), ZoneOffset.UTC ) );
  }

  static Request request( String name, String host, String token, ShareView... shares ) {
    Request r = new Request();
    r.name = name;
    r.connector = FakeConnectors.ID;
    r.settings = new LinkedHashMap<>( Map.of( "host", host ) );
    if ( token != null ) {
      r.secrets = new LinkedHashMap<>( Map.of( "token", token ) );
    }
    r.shares = List.of( shares );
    return r;
  }

  static ShareView share( String kind, String name, String... access ) {
    ShareView s = new ShareView();
    s.kind = kind;
    s.name = name;
    s.access = new java.util.TreeSet<>( List.of( access ) );
    return s;
  }

  private static void assertRefused( Code code, Runnable r ) {
    try {
      r.run();
      fail( "expected " + code );
    } catch ( DatasetApiException e ) {
      assertEquals( e.getMessage(), code, e.getCode() );
    }
  }

  // ---- (c) secrets are never answered ---------------------------------------------------------------------------------

  @Test
  public void listAndGetNeverReturnASecretOnlyWhetherOneIsSaved() throws Exception {
    NativeConnectionService.View made = service.create( request( "Shop", "api.example.com", TOKEN ) );

    String list = mapper.writeValueAsString( service.list() );
    String one = mapper.writeValueAsString( service.get( made.id ) );
    String created = mapper.writeValueAsString( made );
    for ( String json : List.of( list, one, created ) ) {
      assertFalse( json, json.contains( TOKEN ) );
      assertFalse( "not even sealed: " + json, json.contains( CloudSecrets.PREFIX ) );
      assertTrue( json, json.contains( "\"secrets\":{\"token\":true}" ) );
    }
    assertEquals( "api.example.com", service.get( made.id ).settings.get( "host" ) );
    String saved = store.get().get( 0 ).secrets.get( "token" );
    assertTrue( "kept sealed", CloudSecrets.isSealed( saved ) );
    assertFalse( saved.contains( TOKEN ) );
    for ( String line : audit ) {
      assertFalse( line, line.contains( TOKEN ) );
    }
  }

  @Test
  public void aSecretSentAsASettingIsRefusedSoItIsNeverKeptInClear() {
    Request r = request( "Shop", "api.example.com", TOKEN );
    r.settings.put( "token", TOKEN );
    assertRefused( Code.VALIDATION_FAILED, () -> service.create( r ) );
    assertTrue( store.get().isEmpty() );
  }

  @Test
  public void aSecretLeftOutIsKeptWhileTheSettingsStayTheSameAndAnEmptyOneRemovesIt() {
    NativeConnectionService.View made = service.create( request( "Shop", "api.example.com", TOKEN ) );
    String sealed = store.get().get( 0 ).secrets.get( "token" );

    Request rename = new Request();
    rename.name = "Shop 2";
    rename.settings = null;
    rename.secrets = null;
    service.update( made.id, rename );
    assertEquals( sealed, store.get().get( 0 ).secrets.get( "token" ) );

    Request remove = new Request();
    remove.settings = null;
    remove.secrets = Map.of( "token", "" );
    assertRefused( Code.VALIDATION_FAILED, () -> service.update( made.id, remove ) ); // the token is required
  }

  @Test
  public void changingASettingNeedsEverySavedSecretAgainSoItCantBeSentSomewhereNew() {
    NativeConnectionService.View made = service.create( request( "Shop", "api.example.com", TOKEN ) );
    Request moved = request( null, "attacker.example.net", null );
    moved.secrets = null;
    try {
      service.update( made.id, moved );
      fail( "the token would go to a new host" );
    } catch ( DatasetApiException e ) {
      assertEquals( Code.VALIDATION_FAILED, e.getCode() );
      assertEquals( "secrets.token", e.getPath() );
    }
    assertEquals( "api.example.com", store.get().get( 0 ).settings.get( "host" ) );

    service.update( made.id, request( null, "api2.example.com", "new-token" ) );
    assertEquals( "api2.example.com", store.get().get( 0 ).settings.get( "host" ) );
  }

  // ---- who may manage ------------------------------------------------------------------------------------------------

  @Test
  public void onlyDataSourceManagersSeeMakeChangeTestOrDeleteConnections() {
    NativeConnectionService.View made = service.create( request( "Shop", "api.example.com", TOKEN ) );
    manager.set( false );
    user.set( "suzy" );
    assertRefused( Code.FORBIDDEN, service::list );
    assertRefused( Code.FORBIDDEN, () -> service.get( made.id ) );
    assertRefused( Code.FORBIDDEN, () -> service.create( request( "Other", "h", TOKEN ) ) );
    assertRefused( Code.FORBIDDEN, () -> service.update( made.id, request( "Shop", "h", TOKEN ) ) );
    assertRefused( Code.FORBIDDEN, () -> service.delete( made.id, true ) );
    assertRefused( Code.FORBIDDEN, () -> service.test( made.id, null ) );
    assertEquals( 1, store.get().size() );
    assertEquals( "api.example.com", store.get().get( 0 ).settings.get( "host" ) );
  }

  @Test
  public void aConnectorThatIsNotInstalledOrNotNativeCantBeUsedForANewConnection() {
    Request r = request( "Shop", "api.example.com", TOKEN );
    r.connector = "postgresql";
    assertRefused( Code.VALIDATION_FAILED, () -> service.create( r ) );
    connectors.installed = false;
    assertRefused( Code.VALIDATION_FAILED, () -> service.create( request( "Shop", "api.example.com", TOKEN ) ) );
  }

  @Test
  public void namesAreUniqueIgnoringCase() {
    service.create( request( "Shop", "a", TOKEN ) );
    assertRefused( Code.ALREADY_EXISTS, () -> service.create( request( "shop", "b", TOKEN ) ) );
  }

  @Test
  public void aConnectionDatasetsReadFromIsDeletedOnlyWhenConfirmed() {
    NativeConnectionService.View made = service.create( request( "Shop", "a", TOKEN ) );
    service.withUsage( name -> name.equals( "Shop" ) ? List.of( "Orders" ) : List.of() );
    assertRefused( Code.IN_USE, () -> service.delete( made.id, false ) );
    assertRefused( Code.CONFLICT, () -> service.update( made.id, request( "Renamed", "a", TOKEN ) ) );
    service.delete( made.id, true );
    assertTrue( store.get().isEmpty() );
  }

  // ---- testing -------------------------------------------------------------------------------------------------------

  @Test
  public void aTestSavesNothingAndItsErrorHasNoSecret() {
    assertNull( service.test( null, request( "Try", "api.example.com", TOKEN ) ) );
    assertTrue( "a test saves nothing", store.get().isEmpty() );

    String error = service.test( null, request( "Try", "bad", TOKEN ) );
    assertTrue( error, error.contains( "refused" ) );
    assertFalse( error, error.contains( TOKEN ) );

    String crash = service.test( null, request( "Try", "crash", TOKEN ) );
    assertFalse( crash, crash.contains( TOKEN ) );
  }

  @Test
  public void aSavedConnectionIsTestedWithItsSavedSecret() {
    NativeConnectionService.View made = service.create( request( "Shop", "api.example.com", TOKEN ) );
    assertNull( service.test( made.id, null ) );
    assertEquals( TOKEN, connectors.tokens.get( "api.example.com" ) );
  }

  // ---- (3) connector errors never carry a secret ----------------------------------------------------------------------

  @Test
  public void aConnectorErrorReachesTheUserAndTheAuditWithTheSecretMasked() {
    NativeConnectionService.View made = service.create( request( "Shop", "bad", TOKEN, share( "user", "suzy", "READ" ) ) );
    user.set( "suzy" );
    try {
      service.use( "suzy", "Shop", Access.READ, "preview", s -> null );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( Code.SOURCE_FAILED, e.getCode() );
      assertFalse( e.getMessage(), e.getMessage().contains( TOKEN ) );
      assertTrue( e.getMessage(), e.getMessage().contains( "refused by bad" ) );
      assertNull( "the cause, which has the secret, isn't kept", e.getCause() );
    }
    Request crash = request( null, "crash", TOKEN, share( "user", "suzy", "READ" ) );
    user.set( "admin" );
    service.update( made.id, crash );
    try {
      service.use( "suzy", "Shop", Access.READ, "preview", s -> null );
      fail();
    } catch ( DatasetApiException e ) {
      assertFalse( e.getMessage(), e.getMessage().contains( TOKEN ) );
      assertNull( e.getCause() );
    }
    try {
      service.use( "suzy", "Shop", Access.READ, "preview", s -> {
        throw new IllegalArgumentException( "column x has no value; token=" + TOKEN );
      } );
      fail();
    } catch ( DatasetApiException e ) {
      assertFalse( "an error while reading is masked as well: " + e.getMessage(), e.getMessage().contains( TOKEN ) );
    }
    for ( String line : audit ) {
      assertFalse( line, line.contains( TOKEN ) );
    }
  }

  // ---- (2) use only what is shared, checked at each use ---------------------------------------------------------------

  @Test
  public void aUserGetsOnlyWhatASharedRoleOrTheirNameGrants() {
    service.create( request( "Shop", "a", TOKEN, share( "role", "Business Analyst", "READ" ) ) );
    service.create( request( "Warehouse", "b", TOKEN, share( "user", "tiffany", "READ", "WRITE" ) ) );

    assertEquals( List.of( "Shop" ), service.usable( "suzy", null ).stream().map( NativeConnectionService.Summary::name ).toList() );
    assertEquals( Set.of( Access.READ, Access.WRITE ), service.usable( "tiffany", null ).get( 0 ).access() );
    assertTrue( service.usable( "suzy", Access.WRITE ).isEmpty() );
    assertTrue( service.usable( "nobody", null ).isEmpty() );

    service.check( "suzy", "Shop", Access.READ );
    assertRefused( Code.FORBIDDEN, () -> service.check( "suzy", "Shop", Access.WRITE ) );
    // an administrator may read every connection, but writes only where shared
    service.check( "admin", "Warehouse", Access.READ );
    assertRefused( Code.FORBIDDEN, () -> service.check( "admin", "Warehouse", Access.WRITE ) );
  }

  @Test
  public void aConnectionThatIsMissingOrNotSharedGetsTheSameAnswer() {
    service.create( request( "Shop", "a", TOKEN ) );
    String notShared = refusal( () -> service.check( "suzy", "Shop", Access.READ ) );
    String missing = refusal( () -> service.check( "suzy", "Nope", Access.READ ) );
    assertEquals( notShared, missing );
    assertTrue( audit.stream().anyMatch( l -> l.contains( "not-shared" ) ) );
    assertTrue( audit.stream().anyMatch( l -> l.contains( "no-such-connection" ) ) );
  }

  @Test
  public void aShareRevokedBetweenTwoUsesRefusesTheNextOne() {
    NativeConnectionService.View made = service.create( request( "Shop", "a", TOKEN, share( "role", "Business Analyst", "READ" ) ) );
    assertEquals( "ok", service.use( "suzy", "Shop", Access.READ, "refresh", s -> "ok" ) );

    Request revoke = new Request();
    revoke.settings = null;
    revoke.secrets = null;
    revoke.shares = List.of();
    service.update( made.id, revoke );

    assertRefused( Code.FORBIDDEN, () -> service.use( "suzy", "Shop", Access.READ, "refresh", s -> "ok" ) );
    // and a role taken away from the user counts at once as well: roles are read at each use
    service.update( made.id, request( null, "a", null, share( "role", "Business Analyst", "READ" ) ) );
    roles.put( "suzy", List.of() );
    assertRefused( Code.FORBIDDEN, () -> service.use( "suzy", "Shop", Access.READ, "refresh", s -> "ok" ) );
  }

  @Test
  public void aSealedSecretMovedToAnotherConnectionCantBeRead() {
    service.create( request( "Shop", "a", TOKEN, share( "user", "suzy", "READ" ) ) );
    service.create( request( "Other", "b", "other-token", share( "user", "suzy", "READ" ) ) );
    List<NativeConnectionRecord> all = store.get();
    all.get( 1 ).secrets.put( "token", all.get( 0 ).secrets.get( "token" ) );
    store.set( all );

    String why = refusal( () -> service.use( "suzy", "Other", Access.READ, "preview", s -> "ok" ) );
    assertTrue( why, why.contains( "can't be read" ) );
    assertFalse( connectors.tokens.containsKey( "b" ) );
  }

  @Test
  public void aConnectorThatIsRemovedLeavesItsConnectionsListedButUnusable() {
    NativeConnectionService.View made = service.create( request( "Shop", "a", TOKEN, share( "user", "suzy", "READ" ) ) );
    connectors.installed = false;
    assertFalse( service.get( made.id ).installed );
    String why = refusal( () -> service.use( "suzy", "Shop", Access.READ, "preview", s -> "ok" ) );
    assertTrue( why, why.contains( "isn't installed" ) );
  }

  @Test
  public void sharesAcceptOnlyRolesOrUsersWithReadOrWrite() {
    assertRefused( Code.VALIDATION_FAILED, () -> service.create( request( "Shop", "a", TOKEN, share( "group", "x", "READ" ) ) ) );
    assertRefused( Code.VALIDATION_FAILED, () -> service.create( request( "Shop", "a", TOKEN, share( "user", "x", "ADMIN" ) ) ) );
  }

  private static String refusal( Runnable r ) {
    try {
      r.run();
    } catch ( DatasetApiException e ) {
      return e.getMessage();
    }
    fail( "expected a refusal" );
    return null;
  }

  // ---- (CWBA-624e) Connector input and output steps --------------------------------------------------------------------

  @Test
  public void aStepGetsTheConnectionInClearOnlyAsSharedAndTheAuditHasNoValue() {
    service.create( request( "Shop", "api.example.com", TOKEN, share( "user", "suzy", "READ" ),
      share( "role", "Report Author", "READ", "WRITE" ) ) );
    user.set( "suzy" );
    NativeConnectionService.Opened o = service.forStep( "suzy", "Shop", NativeConnectionService.Access.READ ).orElseThrow();
    assertEquals( FakeConnectors.ID, o.connector() );
    assertEquals( "api.example.com", o.settings().get( "host" ) );
    assertEquals( TOKEN, o.secrets().get( "token" ) );
    assertFalse( o.toString().contains( TOKEN ) );
    assertTrue( service.forStep( "suzy", "Shop", NativeConnectionService.Access.WRITE ).isEmpty() );
    assertTrue( service.forStep( "tiffany", "Shop", NativeConnectionService.Access.WRITE ).isPresent() );
    assertTrue( service.forStep( "joe", "Shop", NativeConnectionService.Access.READ ).isEmpty() );
    assertTrue( service.forStep( "suzy", "Nope", NativeConnectionService.Access.READ ).isEmpty() );
    assertTrue( audit.stream().anyMatch( l -> l.contains( "op=step-read result=ok" ) ) );
    for ( String line : audit ) {
      assertFalse( line, line.contains( TOKEN ) );
    }
  }

  @Test
  public void usableByWorkersIsOnByDefaultAndTurningItOffNeedsNoSecretAgain() {
    NativeConnectionService.View made = service.create( request( "Shop", "api.example.com", TOKEN, share( "user", "suzy", "READ" ) ) );
    assertTrue( made.usableByWorkers );
    assertEquals( "Y", service.forStep( "suzy", "Shop", NativeConnectionService.Access.READ ).orElseThrow().settings()
      .get( NativeConnectionService.USABLE_BY_WORKERS ) );
    Request off = request( "Shop", "api.example.com", null, share( "user", "suzy", "READ" ) );
    off.usableByWorkers = false;
    assertFalse( service.update( made.id, off ).usableByWorkers );
    NativeConnectionService.Opened o = service.forStep( "suzy", "Shop", NativeConnectionService.Access.READ ).orElseThrow();
    assertEquals( "N", o.settings().get( NativeConnectionService.USABLE_BY_WORKERS ) );
    assertEquals( "the secret is kept", TOKEN, o.secrets().get( "token" ) );
    Request same = request( "Shop", "api.example.com", null, share( "user", "suzy", "READ" ) );
    assertFalse( "left out keeps the choice", service.update( made.id, same ).usableByWorkers );
    Request asSetting = request( "Shop", "api.example.com", null );
    asSetting.settings.put( NativeConnectionService.USABLE_BY_WORKERS, "Y" );
    assertRefused( Code.VALIDATION_FAILED, () -> service.update( made.id, asSetting ) );
  }

  @Test
  public void theRegistrarAnswersAsTheSessionsUser() {
    service.create( request( "Shop", "api.example.com", TOKEN, share( "user", "suzy", "READ" ) ) );
    AtomicReference<String> who = new AtomicReference<>( "suzy" );
    org.pentaho.helix.plugins.connector.runtime.NativeConnectionResolver r =
      NativeConnectionResolverRegistrar.Publish.resolver( () -> service, who::get );
    assertEquals( TOKEN, r.resolve( "Shop", org.pentaho.helix.plugins.connector.runtime.NativeConnectionResolver.Access.READ )
      .orElseThrow().secrets().get( "token" ) );
    assertTrue( r.resolve( "Shop", org.pentaho.helix.plugins.connector.runtime.NativeConnectionResolver.Access.WRITE )
      .isEmpty() );
    who.set( null );
    assertTrue( r.resolve( "Shop", org.pentaho.helix.plugins.connector.runtime.NativeConnectionResolver.Access.READ )
      .isEmpty() );
  }

  // ---- CWBA-652: a vfs-connection setting ------------------------------------------------------------------------------

  private org.pentaho.platform.api.vfs.IVfsConnectionService vfsSharedWith( String who, String id ) {
    org.pentaho.platform.api.vfs.IVfsConnectionService vfs = org.mockito.Mockito.mock(
      org.pentaho.platform.api.vfs.IVfsConnectionService.class );
    org.mockito.Mockito.when( vfs.accessOf( org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString() ) )
      .thenReturn( java.util.Set.of() );
    org.mockito.Mockito.when( vfs.accessOf( who, id ) ).thenReturn( java.util.Set.of(
      org.pentaho.platform.api.vfs.VfsAccess.READ, org.pentaho.platform.api.vfs.VfsAccess.WRITE ) );
    org.mockito.Mockito.when( vfs.usable( who, null ) ).thenReturn( List.of( new org.pentaho.platform.api.vfs.VfsConnectionSummary(
      id, "Sales bucket", "s3", java.util.Set.of( org.pentaho.platform.api.vfs.VfsAccess.READ ) ) ) );
    return vfs;
  }

  @Test
  public void aVfsConnectionSettingMustBeSharedWithWhoSavesIt() {
    connectors.withStorage = true;
    service.withVfs( () -> vfsSharedWith( "admin", "vfs-1" ) );
    Request ok = request( "Files", "h", TOKEN );
    ok.settings.put( "storage", "vfs-1" );
    service.create( ok );
    Request other = request( "Files 2", "h", TOKEN );
    other.settings.put( "storage", "vfs-2" );
    assertRefused( Code.VALIDATION_FAILED, () -> service.create( other ) );
    service.withVfs( () -> null );
    Request none = request( "Files 3", "h", TOKEN );
    none.settings.put( "storage", "vfs-1" );
    assertRefused( Code.VALIDATION_FAILED, () -> service.create( none ) );
  }

  @Test
  public void aSessionGetsTheFilesOfItsOneVfsConnectionAsTheActingUser() {
    connectors.withStorage = true;
    service.withVfs( () -> vfsSharedWith( "admin", "vfs-1" ) );
    Request r = request( "Files", "h", TOKEN );
    r.settings.put( "storage", "vfs-1" );
    NativeConnectionService.View made = service.create( r );
    service.test( made.id, null );
    org.pentaho.helix.connector.spi.ConnectorFiles f = connectors.files.get( connectors.files.size() - 1 );
    assertTrue( "the session has files", f instanceof VfsConnectorFiles );
    assertEquals( List.of( "admin", "vfs-1" ), ( (VfsConnectorFiles) f ).boundTo() );
    assertEquals( "the VFS connection \"Sales bucket\"", f.describe() );

    // without the setting, or without VFS connections on the server, a session has no files
    connectors.files.clear();
    service.test( null, request( "Plain", "h", TOKEN ) );
    service.withVfs( () -> null );
    service.test( made.id, null );
    assertEquals( java.util.Arrays.asList( null, null ), connectors.files );
  }

  @Test
  public void aConnectionsOwnTimeoutOnlyShortensTheConnectors() {
    ConnectorDescriptor d = connectors.descriptor(); // no limit given: the default, 5 minutes
    NativeConnectionRecord c = new NativeConnectionRecord();
    assertEquals( NativeConnectionService.DEFAULT_TIMEOUT, NativeConnectionService.timeout( d, c ) );
    c.timeoutSeconds = 120;
    assertEquals( java.time.Duration.ofSeconds( 120 ), NativeConnectionService.timeout( d, c ) );
    c.timeoutSeconds = 3600;
    assertEquals( NativeConnectionService.DEFAULT_TIMEOUT, NativeConnectionService.timeout( d, c ) );
  }

  @Test
  public void aTimeoutIsKeptUntilChangedAndZeroGoesBackToTheConnectors() {
    Request r = request( "Shop", "api.example.com", TOKEN );
    r.timeoutSeconds = 120;
    NativeConnectionService.View made = service.create( r );
    assertEquals( Integer.valueOf( 120 ), made.timeoutSeconds );
    Request rename = new Request();
    rename.name = "Shop 2";
    rename.settings = null;
    assertEquals( Integer.valueOf( 120 ), service.update( made.id, rename ).timeoutSeconds );
    Request back = new Request();
    back.name = "Shop 2";
    back.settings = null;
    back.timeoutSeconds = 0;
    assertNull( service.update( made.id, back ).timeoutSeconds );
    Request bad = request( "Other", "api.example.com", TOKEN );
    bad.timeoutSeconds = 4000;
    assertRefused( Code.VALIDATION_FAILED, () -> service.create( bad ) );
  }
}
