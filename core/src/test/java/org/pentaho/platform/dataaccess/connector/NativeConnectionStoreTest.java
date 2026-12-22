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
package org.pentaho.platform.dataaccess.connector;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.pentaho.platform.api.engine.ISecurityHelper;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.dataaccess.dataset.SecureFolderRepo;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.engine.security.SecurityHelper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * CWBA-717 (b): the connections file goes through {@link SecureFiles} like the VFS and cloud connections: made with
 * administrator-only permissions in one call each, never there without them; and it fails closed: a file that isn't
 * administrator-only any more, or that was changed by hand and no longer reads, gives no connection to use (never one
 * with no shares, never an empty list to save over it).
 */
public class NativeConnectionStoreTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  private static final String FILE = SecureFiles.FOLDER + "/" + NativeConnectionStore.InRepository.NAME;
  private MockedStatic<SecurityHelper> security;
  private SecureFolderRepo fake;
  private NativeConnectionStore.InRepository store;
  private NativeConnectionService service;
  private final List<String> audit = new ArrayList<>();
  private final FakeConnectors connectors = new FakeConnectors();

  @Before
  @SuppressWarnings( "unchecked" )
  public void setUp() throws Exception {
    ISecurityHelper helper = mock( ISecurityHelper.class );
    when( helper.runAsSystem( any( Callable.class ) ) ).thenAnswer( call -> ( (Callable<?>) call.getArgument( 0 ) ).call() );
    security = mockStatic( SecurityHelper.class );
    security.when( SecurityHelper::getInstance ).thenReturn( helper );
    fake = new SecureFolderRepo();
    store = new NativeConnectionStore.InRepository( new NativeConnectionStore.SecureDocument( () -> fake.repo ) );
    service = new NativeConnectionService( store, new CloudSecrets( () -> folder.getRoot().toPath().resolve( "k" ) ),
      connectors, () -> true, () -> "admin", u -> List.of(), "Administrator", audit::add, Clock.systemUTC() );
  }

  @After
  public void tearDown() {
    security.close();
  }

  @Test
  public void theFirstSaveCreatesTheFolderAndFileAdministratorOnlyInOneCallEach() {
    service.create( NativeConnectionServiceTest.request( "Shop", "a", NativeConnectionServiceTest.TOKEN,
      NativeConnectionServiceTest.share( "user", "suzy", "READ" ) ) );

    assertEquals( List.of( "createFolder+acl", "createFile+acl" ), fake.calls );
    assertFalse( fake.everUntrusted );
    assertTrue( SecureFiles.isAdminOnly( fake.byPath.get( FILE ).acl, "Administrator" ) );
    String saved = new String( fake.byPath.get( FILE ).data, StandardCharsets.UTF_8 );
    assertFalse( "the secret is sealed in the file", saved.contains( NativeConnectionServiceTest.TOKEN ) );
    assertTrue( saved, saved.contains( CloudSecrets.PREFIX ) );
    assertEquals( "Shop", store.get().get( 0 ).name );
  }

  @Test
  public void aFileThatIsNoLongerAdministratorOnlyGivesNoConnectionAndIsNeverSavedOver() {
    service.create( NativeConnectionServiceTest.request( "Shop", "a", NativeConnectionServiceTest.TOKEN,
      NativeConnectionServiceTest.share( "user", "suzy", "READ" ) ) );
    fake.loosen( FILE );
    byte[] before = fake.byPath.get( FILE ).data.clone();
    int writes = fake.fileWrites;

    assertTrue( "nothing is used", store.get().isEmpty() );
    assertRefusedUse();
    try {
      store.getForChange();
      fail( "a change would start from an empty list" );
    } catch ( NativeConnectionStore.Untrusted expected ) {
      assertTrue( expected.getMessage(), expected.getMessage().contains( "isn't administrator-only" ) );
    }
    try {
      service.create( NativeConnectionServiceTest.request( "Other", "b", "t" ) );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.CONFLICT, e.getCode() );
    }
    assertEquals( writes, fake.fileWrites );
    assertEquals( new String( before, StandardCharsets.UTF_8 ), new String( fake.byPath.get( FILE ).data, StandardCharsets.UTF_8 ) );

    // restoring the permissions brings the connection back: nothing was lost
    SecureFolderRepo.Node file = fake.byPath.get( FILE );
    file.acl = new RepositoryFileAcl.Builder( file.acl ).entriesInheriting( false ).build();
    assertEquals( "Shop", store.get().get( 0 ).name );
  }

  @Test
  public void aFileChangedByHandThatNoLongerReadsGivesNoConnectionAndIsNeverSavedOver() {
    service.create( NativeConnectionServiceTest.request( "Shop", "a", NativeConnectionServiceTest.TOKEN,
      NativeConnectionServiceTest.share( "user", "suzy", "READ" ) ) );
    fake.byPath.get( FILE ).data = "{\"connections\": [ {\"name\": \"Shop\", \"shares\": 7".getBytes( StandardCharsets.UTF_8 );
    int writes = fake.fileWrites;

    assertTrue( store.get().isEmpty() );
    assertRefusedUse();
    try {
      store.getForChange();
      fail();
    } catch ( NativeConnectionStore.Untrusted expected ) {
      // refused
    }
    try {
      service.create( NativeConnectionServiceTest.request( "Other", "b", "t" ) );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.CONFLICT, e.getCode() );
    }
    assertEquals( writes, fake.fileWrites );
  }

  @Test
  public void aSecretInClearIsNeverWritten() {
    NativeConnectionRecord c = new NativeConnectionRecord();
    c.id = "x";
    c.name = "Shop";
    c.connector = FakeConnectors.ID;
    c.secrets.put( "token", "plain" );
    try {
      store.set( List.of( c ) );
      fail();
    } catch ( IllegalStateException expected ) {
      assertFalse( expected.getMessage(), expected.getMessage().contains( "plain" ) );
    }
    assertTrue( fake.calls.isEmpty() );
  }

  private void assertRefusedUse() {
    try {
      service.use( "suzy", "Shop", NativeConnectionService.Access.READ, "refresh", s -> "ok" );
      fail( "an untrusted file must not give a connection" );
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
    assertTrue( connectors.opened.isEmpty() );
  }
}
