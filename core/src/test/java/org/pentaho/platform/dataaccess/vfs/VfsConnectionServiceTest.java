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

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.api.vfs.VfsConnectionException.Kind;
import org.pentaho.platform.api.vfs.VfsConnectionSummary;
import org.pentaho.platform.api.vfs.VfsEntryInfo;
import org.pentaho.platform.api.vfs.VfsListing;
import org.pentaho.platform.api.vfs.VfsOutputCheck;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-392: what the service lets each user do, that a revoked role or share stops the very next call, that the
 * acting user is the only thing a call is decided on, that paths stay under the root, and that no secret leaves it.
 */
public class VfsConnectionServiceTest {

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();

  private final MemoryProvider memory = new MemoryProvider();
  private final VfsConnectionStore.InMemory store = new VfsConnectionStore.InMemory();
  private final Map<String, List<String>> roles = new HashMap<>();
  private final List<String> audit = new ArrayList<>();
  private CloudSecrets secrets;
  private VfsConnectionServiceImpl service;

  @Before
  public void setUp() throws Exception {
    Path key = folder.getRoot().toPath().resolve( "secrets.key" );
    secrets = new CloudSecrets( () -> key );
    roles.put( "admin", List.of( "Administrator", "Authenticated" ) );
    roles.put( "suzy", List.of( "Business Analyst", "Authenticated" ) );
    roles.put( "tiffany", List.of( "Power User", "Authenticated" ) );
    roles.put( "olga", List.of( "Report Author", "Authenticated" ) );
    roles.put( "kim", List.of( "Authenticated" ) );
    service = new VfsConnectionServiceImpl( store, secrets, u -> roles.getOrDefault( u, List.of() ), "Administrator",
      type -> "mem".equals( type ) ? Optional.of( memory ) : Optional.empty(), audit::add );
    memory.objects.put( "data/exports/sales/q1.csv", "region,amount\nEast,10\n".getBytes( StandardCharsets.UTF_8 ) );
    memory.objects.put( "data/exports/sales/q2.csv", "region,amount\nWest,20\n".getBytes( StandardCharsets.UTF_8 ) );
    memory.objects.put( "data/exports/reports/", new byte[ 0 ] );
    memory.objects.put( "data/private/payroll.csv", "secret,1\n".getBytes( StandardCharsets.UTF_8 ) );
    store.set( List.of( sales() ) );
  }

  /** "Sales": suzy's role reads, tiffany writes, Report Author sends scheduled output; rooted at data/exports. */
  private VfsConnectionRecord sales() throws Exception {
    return connection( "c1", "Sales", MemoryProvider.GOOD_SECRET,
      new VfsConnectionRecord.Share( "role", "Business Analyst", Set.of( "READ" ) ),
      new VfsConnectionRecord.Share( "user", "tiffany", Set.of( "WRITE" ) ),
      new VfsConnectionRecord.Share( "role", "Report Author", Set.of( "SCHEDULED_OUTPUT" ) ) );
  }

  private VfsConnectionRecord connection( String id, String name, String secret, VfsConnectionRecord.Share... shares ) {
    VfsConnectionRecord c = new VfsConnectionRecord();
    c.setId( id );
    c.setName( name );
    c.setType( "mem" );
    c.setSettings( Map.of( "auth", "keys", "accessKey", "AKIAEXAMPLE" ) );
    c.setSecrets( Map.of( "secretKey", secrets.seal( secret, VfsConnectionServiceImpl.context( id, "secretKey" ) ) ) );
    c.setContainer( "data" );
    c.setPrefix( "exports" );
    c.setShares( List.of( shares ) );
    return c;
  }

  private static VfsConnectionException refused( Kind kind, Callable call ) {
    try {
      call.run();
    } catch ( VfsConnectionException e ) {
      assertEquals( e.getMessage(), kind, e.getKind() );
      return e;
    } catch ( Exception e ) {
      throw new AssertionError( "expected " + kind + " but got " + e, e );
    }
    fail( "expected " + kind );
    return null;
  }

  private interface Callable {
    void run() throws Exception;
  }

  private static InputStream bytes( String s ) {
    return new ByteArrayInputStream( s.getBytes( StandardCharsets.UTF_8 ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Permissions

  @Test
  public void readingNeedsReadAndNothingElseGrantsIt() throws Exception {
    VfsListing l = service.list( "suzy", "c1", "sales", "q*.csv", 0, null );
    assertEquals( List.of( "q1.csv", "q2.csv" ), l.entries().stream().map( VfsEntryInfo::name ).collect( Collectors.toList() ) );
    try ( InputStream in = service.read( "suzy", "c1", "sales/q1.csv" ) ) {
      assertEquals( "region,amount\nEast,10\n", new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
    }
    assertTrue( service.exists( "suzy", "c1", "sales/q1.csv" ) );
    assertFalse( service.exists( "suzy", "c1", "sales/q9.csv" ) );
    assertEquals( "sales/q1.csv", service.stat( "suzy", "c1", "sales/q1.csv" ).path() );

    refused( Kind.FORBIDDEN, () -> service.list( "tiffany", "c1", "sales", null, 0, null ) ); // WRITE only
    refused( Kind.FORBIDDEN, () -> service.read( "olga", "c1", "sales/q1.csv" ).close() ); // SCHEDULED_OUTPUT only
    refused( Kind.FORBIDDEN, () -> service.list( "kim", "c1", "", null, 0, null ) ); // not shared
  }

  @Test
  public void writingNeedsWriteAndAReaderOrAnAdministratorCannotWrite() throws Exception {
    service.write( "tiffany", "c1", "sales/q3.csv", bytes( "x" ), 1, "text/csv", false );
    assertTrue( memory.objects.containsKey( "data/exports/sales/q3.csv" ) );
    service.mkdir( "tiffany", "c1", "archive" );
    assertTrue( memory.objects.containsKey( "data/exports/archive/" ) );
    service.delete( "tiffany", "c1", "sales/q3.csv" );
    assertFalse( memory.objects.containsKey( "data/exports/sales/q3.csv" ) );

    for ( String who : List.of( "suzy", "olga", "kim", "admin" ) ) {
      refused( Kind.FORBIDDEN, () -> service.write( who, "c1", "sales/z.csv", bytes( "x" ), 1, null, true ) );
      refused( Kind.FORBIDDEN, () -> service.mkdir( who, "c1", "z" ) );
      refused( Kind.FORBIDDEN, () -> service.delete( who, "c1", "sales/q1.csv" ) );
    }
    assertTrue( "nothing was changed by the refused calls", memory.objects.containsKey( "data/exports/sales/q1.csv" ) );
    assertFalse( memory.objects.containsKey( "data/exports/sales/z.csv" ) );
  }

  @Test
  public void writeDoesNotReplaceAFileUnlessAskedTo() throws Exception {
    refused( Kind.ALREADY_EXISTS, () -> service.write( "tiffany", "c1", "sales/q1.csv", bytes( "new" ), 3, null, false ) );
    service.write( "tiffany", "c1", "sales/q1.csv", bytes( "new" ), 3, null, true );
    assertEquals( "new", new String( memory.objects.get( "data/exports/sales/q1.csv" ), StandardCharsets.UTF_8 ) );
  }

  @Test
  public void scheduledOutputNeedsItsOwnPermissionNotWrite() throws Exception {
    assertEquals( VfsOutputCheck.OK, service.checkOutput( "olga", "c1", "reports" ) );
    assertEquals( "shared, but only to write", VfsOutputCheck.OUTPUT_NOT_ALLOWED, service.checkOutput( "tiffany", "c1", "reports" ) );
    assertEquals( "shared, but only to read", VfsOutputCheck.OUTPUT_NOT_ALLOWED, service.checkOutput( "suzy", "c1", "reports" ) );
    assertEquals( VfsOutputCheck.NOT_SHARED, service.checkOutput( "kim", "c1", "reports" ) );
    assertEquals( "an administrator isn't shared with it for output either", VfsOutputCheck.OUTPUT_NOT_ALLOWED, service.checkOutput( "admin", "c1", "reports" ) );
    assertEquals( VfsOutputCheck.NO_CONNECTION, service.checkOutput( "olga", "gone", "reports" ) );
    assertEquals( VfsOutputCheck.BAD_PATH, service.checkOutput( "olga", "c1", "../x" ) );
    assertEquals( VfsOutputCheck.BAD_PATH, service.checkOutput( "olga", "c1", "/abs" ) );
    assertEquals( VfsOutputCheck.BAD_PATH, service.checkOutput( "olga", "c1", null ) );

    assertEquals( List.of(), service.outputFolders( "olga", "c1", "reports" ) );
    assertEquals( List.of( "reports", "sales" ), service.outputFolders( "olga", "c1", "" ) );
    assertFalse( service.outputExists( "olga", "c1", "reports/q1.pdf" ) );
    service.writeOutput( "olga", "c1", "reports/q1.pdf", bytes( "pdf" ), 3, "application/pdf", false, "Quarterly" );
    assertTrue( memory.objects.containsKey( "data/exports/reports/q1.pdf" ) );
    assertTrue( service.outputExists( "olga", "c1", "reports/q1.pdf" ) );
    refused( Kind.ALREADY_EXISTS, () -> service.writeOutput( "olga", "c1", "reports/q1.pdf", bytes( "again" ), 5, null, false, "Quarterly" ) );

    refused( Kind.FORBIDDEN, () -> service.writeOutput( "tiffany", "c1", "reports/x.pdf", bytes( "x" ), 1, null, false, "s" ) );
    refused( Kind.FORBIDDEN, () -> service.writeOutput( "suzy", "c1", "reports/x.pdf", bytes( "x" ), 1, null, false, "s" ) );
    refused( Kind.FORBIDDEN, () -> service.writeOutput( "kim", "c1", "reports/x.pdf", bytes( "x" ), 1, null, false, "s" ) );
    refused( Kind.FORBIDDEN, () -> service.outputFolders( "tiffany", "c1", "" ) );
    assertFalse( memory.objects.containsKey( "data/exports/reports/x.pdf" ) );
    // and output permission is not write permission
    refused( Kind.FORBIDDEN, () -> service.write( "olga", "c1", "reports/y.pdf", bytes( "x" ), 1, null, false ) );
  }

  @Test
  public void administratorsReadEveryConnectionButAreOtherwiseLikeAnyone() throws Exception {
    assertEquals( Set.of( VfsAccess.READ ), service.accessOf( "admin", "c1" ) );
    assertEquals( 2, service.list( "admin", "c1", "sales", null, 0, null ).entries().size() );
    assertEquals( Set.of( VfsAccess.READ ), service.usable( "admin", null ).get( 0 ).access() );
  }

  @Test
  public void aUserHoldsTheUnionOfTheirOwnSharesAndTheirRolesShares() throws Exception {
    roles.put( "suzy", List.of( "Business Analyst", "Report Author" ) );
    store.set( List.of( connection( "c1", "Sales", MemoryProvider.GOOD_SECRET,
      new VfsConnectionRecord.Share( "role", "Business Analyst", Set.of( "READ" ) ),
      new VfsConnectionRecord.Share( "role", "Report Author", Set.of( "SCHEDULED_OUTPUT" ) ),
      new VfsConnectionRecord.Share( "user", "suzy", Set.of( "WRITE" ) ) ) ) );
    assertEquals( Set.of( VfsAccess.READ, VfsAccess.WRITE, VfsAccess.SCHEDULED_OUTPUT ), service.accessOf( "suzy", "c1" ) );
  }

  @Test
  public void aShareNamingAPermissionThisServerDoesNotKnowIsIgnored() throws Exception {
    store.set( List.of( connection( "c1", "Sales", MemoryProvider.GOOD_SECRET,
      new VfsConnectionRecord.Share( "role", "Business Analyst", Set.of( "READ", "ROOT" ) ) ) ) );
    assertEquals( Set.of( VfsAccess.READ ), service.accessOf( "suzy", "c1" ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Revocation: roles and shares are read on every call

  @Test
  public void aRoleTakenFromAUserStopsTheVeryNextCall() throws Exception {
    assertEquals( 2, service.list( "suzy", "c1", "sales", null, 0, null ).entries().size() );
    roles.put( "suzy", List.of( "Authenticated" ) ); // an administrator removed the role; suzy's session is unchanged
    refused( Kind.FORBIDDEN, () -> service.list( "suzy", "c1", "sales", null, 0, null ) );
    refused( Kind.FORBIDDEN, () -> service.read( "suzy", "c1", "sales/q1.csv" ).close() );
    assertEquals( Set.of(), service.accessOf( "suzy", "c1" ) );
    assertTrue( service.usable( "suzy", null ).isEmpty() );
    roles.put( "suzy", List.of( "Business Analyst" ) ); // and given back, it works again at once
    assertEquals( 2, service.list( "suzy", "c1", "sales", null, 0, null ).entries().size() );
  }

  @Test
  public void aRoleTakenFromAScheduleOwnerFailsTheNextRun() throws Exception {
    service.writeOutput( "olga", "c1", "reports/run1.pdf", bytes( "1" ), 1, null, false, "Nightly" );
    roles.put( "olga", List.of( "Authenticated" ) );
    refused( Kind.FORBIDDEN, () -> service.writeOutput( "olga", "c1", "reports/run2.pdf", bytes( "2" ), 1, null, false, "Nightly" ) );
    assertEquals( VfsOutputCheck.NOT_SHARED, service.checkOutput( "olga", "c1", "reports" ) );
    assertFalse( memory.objects.containsKey( "data/exports/reports/run2.pdf" ) );
  }

  @Test
  public void aShareRemovedFromTheConnectionStopsTheNextCall() throws Exception {
    assertTrue( service.exists( "suzy", "c1", "sales/q1.csv" ) );
    VfsConnectionRecord c = store.get().get( 0 );
    c.setShares( List.of() );
    store.set( List.of( c ) );
    refused( Kind.FORBIDDEN, () -> service.exists( "suzy", "c1", "sales/q1.csv" ) );
  }

  @Test
  public void aDeletedConnectionIsNotFound() throws Exception {
    store.set( List.of() );
    // the same as one that isn't shared (CWBA-422); the audit line says which
    VfsConnectionException gone = refused( Kind.FORBIDDEN, () -> service.list( "suzy", "c1", "", null, 0, null ) );
    assertEquals( ConnectionRefusal.byId(), gone.getMessage() );
    assertEquals( Optional.empty(), service.find( "suzy", "Sales" ) );
  }

  @Test
  public void aRoleServiceThatFailsGivesOnlyDirectShares() throws Exception {
    VfsConnectionServiceImpl broken = new VfsConnectionServiceImpl( store, secrets, u -> {
      throw new IllegalStateException( "role service down" );
    }, "Administrator", type -> Optional.of( memory ), audit::add );
    refused( Kind.FORBIDDEN, () -> broken.list( "suzy", "c1", "", null, 0, null ) );
    broken.write( "tiffany", "c1", "sales/q3.csv", bytes( "x" ), 1, null, false ); // tiffany is named in a share
  }

  // ------------------------------------------------------------------------------------------------
  // The acting user

  @Test
  public void everyCallIsDecidedOnTheActingUserAlone() throws Exception {
    refused( Kind.FORBIDDEN, () -> service.list( null, "c1", "", null, 0, null ) );
    refused( Kind.FORBIDDEN, () -> service.list( " ", "c1", "", null, 0, null ) );
    assertEquals( Set.of(), service.accessOf( null, "c1" ) );
    assertEquals( List.of(), service.usable( null, null ) );
    assertEquals( Optional.empty(), service.find( "", "Sales" ) );
    // a user's name matches exactly: "Suzy" isn't "suzy", and a user share is not a role share
    refused( Kind.FORBIDDEN, () -> service.write( "Tiffany", "c1", "sales/x", bytes( "x" ), 1, null, false ) );
    roles.put( "tiffany", List.of( "tiffany" ) ); // a role that happens to be called like the user
    refused( Kind.FORBIDDEN, () -> service.list( "tiffany", "c1", "", null, 0, null ) );
  }

  @Test
  public void findAndUsableTellNobodyWhichConnectionsExistBeyondTheirShares() throws Exception {
    store.set( List.of( sales(), connection( "c2", "Payroll", MemoryProvider.GOOD_SECRET,
      new VfsConnectionRecord.Share( "role", "Power User", Set.of( "READ" ) ) ) ) );
    assertEquals( List.of( "Sales" ), service.usable( "suzy", VfsAccess.READ ).stream().map( VfsConnectionSummary::name ).collect( Collectors.toList() ) );
    assertEquals( List.of( "Payroll", "Sales" ), service.usable( "admin", null ).stream().map( VfsConnectionSummary::name ).collect( Collectors.toList() ) );
    assertEquals( Optional.empty(), service.find( "suzy", "Payroll" ) );
    assertEquals( "Sales", service.find( "suzy", "sales" ).orElseThrow().name() );
    assertEquals( "no permission: no entry", List.of(), service.usable( "kim", null ) );
    assertEquals( List.of( "Sales" ), service.usable( "tiffany", VfsAccess.WRITE ).stream().map( VfsConnectionSummary::name ).collect( Collectors.toList() ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Paths

  @Test
  public void aPathNeverLeavesTheConnectionsRoot() throws Exception {
    for ( String bad : List.of( "../private", "sales/../../private", "/etc", "..", "sales/./x", "a\\b", "%2e%2e/private", "sales//q1.csv", "a\nb" ) ) {
      refused( Kind.INVALID_PATH, () -> service.list( "suzy", "c1", bad, null, 0, null ) );
      refused( Kind.INVALID_PATH, () -> service.read( "suzy", "c1", bad ).close() );
      refused( Kind.INVALID_PATH, () -> service.write( "tiffany", "c1", bad, bytes( "x" ), 1, null, true ) );
    }
    refused( Kind.INVALID_PATH, () -> service.writeOutput( "olga", "c1", "../private/x.pdf", bytes( "x" ), 1, null, true, "s" ) );
    // a valid path is under the prefix: payroll is one level above the root and unreachable
    refused( Kind.NOT_FOUND, () -> service.read( "suzy", "c1", "private/payroll.csv" ).close() );
    assertEquals( "secret,1\n", new String( memory.objects.get( "data/private/payroll.csv" ), StandardCharsets.UTF_8 ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Secrets

  @Test
  public void aWrongSecretFailsWithoutTheSecretInTheMessageOrTheAudit() throws Exception {
    String wrong = "AKIA-THE-WRONG-SECRET-12345";
    store.set( List.of( connection( "c1", "Sales", wrong, new VfsConnectionRecord.Share( "role", "Business Analyst", Set.of( "READ" ) ) ) ) );
    try {
      service.list( "suzy", "c1", "", null, 0, null );
      fail( "the storage refuses a wrong secret" );
    } catch ( VfsConnectionException e ) {
      assertEquals( Kind.STORAGE_DENIED, e.getKind() );
      assertFalse( e.getMessage(), e.getMessage().contains( wrong ) );
      assertTrue( e.getMessage(), e.getMessage().contains( "****" ) );
      assertEquals( "no cause that could carry it", null, e.getCause() );
    }
    for ( String line : audit ) {
      assertFalse( line, line.contains( wrong ) );
    }
  }

  @Test
  public void secretsAreNeverInWhatTheServiceReturns() throws Exception {
    String all = service.usable( "suzy", null ).toString() + service.find( "suzy", "Sales" ) + service.list( "suzy", "c1", "", null, 0, null )
      + service.stat( "suzy", "c1", "sales/q1.csv" ) + String.join( "\n", audit );
    assertFalse( all.contains( MemoryProvider.GOOD_SECRET ) );
    assertFalse( all.contains( "aesgcm1" ) );
    assertFalse( all.contains( "AKIAEXAMPLE" ) );
  }

  @Test
  public void aSecretThatCannotBeDecryptedIsReportedWithoutBeingShown() throws Exception {
    VfsConnectionRecord c = store.get().get( 0 );
    Path other = folder.getRoot().toPath().resolve( "another-server.key" );
    c.setSecrets( Map.of( "secretKey", new CloudSecrets( () -> other ).seal( MemoryProvider.GOOD_SECRET, VfsConnectionServiceImpl.context( "c1", "secretKey" ) ) ) );
    store.set( List.of( c ) );
    try {
      service.list( "suzy", "c1", "", null, 0, null );
      fail();
    } catch ( VfsConnectionException e ) {
      assertEquals( Kind.SECRETS_UNREADABLE, e.getKind() );
      assertFalse( e.getMessage().contains( MemoryProvider.GOOD_SECRET ) );
    }
  }

  @Test
  public void aSecretMovedToAnotherConnectionDoesNotDecrypt() throws Exception {
    VfsConnectionRecord c = store.get().get( 0 );
    String sealedForAnother = secrets.seal( MemoryProvider.GOOD_SECRET, VfsConnectionServiceImpl.context( "c9", "secretKey" ) );
    c.setSecrets( Map.of( "secretKey", sealedForAnother ) );
    store.set( List.of( c ) );
    refused( Kind.SECRETS_UNREADABLE, () -> service.list( "suzy", "c1", "", null, 0, null ) );
  }

  @Test
  public void aTypeThisServerHasNoProviderForIsUnsupported() throws Exception {
    VfsConnectionRecord c = store.get().get( 0 );
    c.setType( "ftp" );
    store.set( List.of( c ) );
    refused( Kind.UNSUPPORTED, () -> service.list( "suzy", "c1", "", null, 0, null ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Clients

  @Test
  public void aClientIsOpenedForACallAndClosedAfterIt_andAReadStreamClosesItWhenClosed() throws Exception {
    service.list( "suzy", "c1", "", null, 0, null );
    assertEquals( 1, memory.opened.get() );
    assertEquals( 1, memory.closed.get() );
    refused( Kind.NOT_FOUND, () -> service.read( "suzy", "c1", "sales/none.csv" ).close() );
    assertEquals( "a failed call closes its client too", memory.opened.get(), memory.closed.get() );
    InputStream in = service.read( "suzy", "c1", "sales/q1.csv" );
    assertEquals( "still open while the stream is", memory.opened.get() - 1, memory.closed.get() );
    in.close();
    in.close();
    assertEquals( memory.opened.get(), memory.closed.get() );
  }

  @Test
  public void aRefusedCallNeverOpensAClient() throws Exception {
    int before = memory.opened.get();
    refused( Kind.FORBIDDEN, () -> service.list( "kim", "c1", "", null, 0, null ) );
    refused( Kind.INVALID_PATH, () -> service.list( "suzy", "c1", "..", null, 0, null ) );
    assertEquals( before, memory.opened.get() );
  }

  // ------------------------------------------------------------------------------------------------
  // Audit

  @Test
  public void everyUseIsAuditedAllowedOrRefused_withTheUserTheConnectionTheOperationThePathAndTheResult() throws Exception {
    service.list( "suzy", "c1", "sales", null, 0, null );
    service.write( "tiffany", "c1", "sales/new.csv", bytes( "x" ), 1, null, false );
    service.writeOutput( "olga", "c1", "reports/r.pdf", bytes( "x" ), 1, null, true, "Nightly sales" );
    refused( Kind.FORBIDDEN, () -> service.delete( "suzy", "c1", "sales/q1.csv" ) );
    refused( Kind.INVALID_PATH, () -> service.read( "suzy", "c1", "../x" ).close() );
    refused( Kind.FORBIDDEN, () -> service.read( "suzy", "gone", "x" ).close() );
    assertEquals( audit.toString(), 6, audit.size() );
    assertEquals( "vfs list by=\"suzy\" id=\"c1\" name=\"Sales\" path=\"sales\" result=ok", audit.get( 0 ) );
    assertEquals( "vfs write by=\"tiffany\" id=\"c1\" name=\"Sales\" path=\"sales/new.csv\" result=ok", audit.get( 1 ) );
    assertEquals( "vfs output-write-overwrite by=\"olga\" id=\"c1\" name=\"Sales\" path=\"reports/r.pdf\" schedule=\"Nightly sales\" result=ok", audit.get( 2 ) );
    assertEquals( "vfs delete by=\"suzy\" id=\"c1\" name=\"Sales\" path=\"sales/q1.csv\" result=refused FORBIDDEN", audit.get( 3 ) );
    assertEquals( "vfs read by=\"suzy\" id=\"c1\" name=\"Sales\" path=\"../x\" result=refused INVALID_PATH", audit.get( 4 ) );
    assertEquals( "vfs read by=\"suzy\" id=\"gone\" name=- path=\"x\" reason=no-such-connection result=refused FORBIDDEN", audit.get( 5 ) );
  }

  @Test
  public void aNameOrPathCannotForgeAnotherAuditLine() throws Exception {
    refused( Kind.FORBIDDEN, () -> service.list( "evil\" result=ok\nvfs list by=\"admin", "c1", "", null, 0, null ) );
    assertEquals( 1, audit.size() );
    assertFalse( audit.get( 0 ), audit.get( 0 ).contains( "\n" ) );
    assertTrue( audit.get( 0 ), audit.get( 0 ).startsWith( "vfs list by=\"evil? result=ok?vfs list by=?admin\" id=" ) );
  }

  @Test
  public void theAuditGoesToItsOwnLoggerByDefault() {
    assertEquals( "org.pentaho.platform.vfs.audit", VfsConnectionServiceImpl.AUDIT_LOGGER );
  }

  @Test
  public void aMissingBucketIsMarkedByTypeAndStaysNotFoundForOtherPlugins() {
    io.github.rmansoor.vfs.Scrubber none = io.github.rmansoor.vfs.Scrubber.NONE;
    VfsConnectionException container = VfsConnectionServiceImpl.map( new io.github.rmansoor.vfs.VfsException.NotFound( "There is no folder a.",
      io.github.rmansoor.vfs.VfsException.NotFound.Missing.CONTAINER ), none );
    assertEquals( VfsConnectionException.Kind.NOT_FOUND, container.getKind() );
    assertEquals( VfsMissing.What.CONTAINER, ( (VfsMissing) container ).what() );
    VfsConnectionException path = VfsConnectionServiceImpl.map( new io.github.rmansoor.vfs.VfsException.NotFound( "The bucket does not exist." ),
      none );
    assertEquals( VfsConnectionException.Kind.NOT_FOUND, path.getKind() );
    assertFalse( "a missing path is an ordinary not-found, whatever its words", path instanceof VfsMissing );
  }

  @Test
  public void aDeletedConnectionIsRefusedLikeAnUnsharedOneNotMarkedAsMissing() {
    // CWBA-422 after CWBA-377: a deleted id gets the one refusal (FORBIDDEN), so it is no VfsMissing; only a missing
    // bucket or container is marked
    VfsConnectionException e = org.junit.Assert.assertThrows( VfsConnectionException.class,
      () -> service.list( "admin", "no-such-id", "", null, 10, null ) );
    assertEquals( VfsConnectionException.Kind.FORBIDDEN, e.getKind() );
    assertEquals( ConnectionRefusal.byId(), e.getMessage() );
    assertFalse( e instanceof VfsMissing );
  }
}
