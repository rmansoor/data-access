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

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.plugins.connector.ConnectorDescriptor.Capability;
import org.pentaho.platform.api.scheduler2.IConnectorRowTarget.Check;
import org.pentaho.platform.api.scheduler2.IConnectorRowTarget.Mode;
import org.pentaho.platform.api.scheduler2.IConnectorRowTarget.WriteFailed;
import org.pentaho.platform.api.scheduler2.RowSource;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * CWBA-729: a schedule's report rows written to a native connector table as the schedule's owner, with Write read at
 * each call; only connectors that write, REPLACE only in one transaction; errors never carry the connection's secret.
 */
public class ConnectorRowTargetTest {
  private static final String TOKEN = "tok-729-SECRET-41";

  @Rule
  public TemporaryFolder folder = new TemporaryFolder();
  private final AtomicReference<String> user = new AtomicReference<>( "admin" );
  private final Map<String, List<String>> roles = new HashMap<>();
  private final List<String> audit = new ArrayList<>();
  private final NativeConnectionStore.InMemory store = new NativeConnectionStore.InMemory();
  private final FakeConnectors connectors = new FakeConnectors();
  private NativeConnectionService service;
  private ConnectorRowTarget target;

  @Before
  public void setUp() {
    roles.put( "admin", List.of( "Administrator" ) );
    roles.put( "suzy", List.of( "Business Analyst" ) );
    roles.put( "tiffany", List.of( "Report Author" ) );
    connectors.capabilities.add( Capability.WRITE );
    service = new NativeConnectionService( store, new CloudSecrets( () -> folder.getRoot().toPath().resolve( "secrets.key" ) ),
      connectors, () -> "admin".equals( user.get() ), user::get, u -> roles.getOrDefault( u, List.of() ), "Administrator",
      audit::add, Clock.fixed( Instant.parse( "2026-12-22T10:00:00Z" ), ZoneOffset.UTC ) );
    target = new ConnectorRowTarget( () -> service );
    warehouse( "db1", "READ", "WRITE" );
  }

  /** As admin: "Warehouse", shared with the Business Analysts for the given access. */
  private NativeConnectionService.View warehouse( String host, String... access ) {
    user.set( "admin" );
    NativeConnectionService.Request r = NativeConnectionServiceTest.request( "Warehouse", host, TOKEN,
      NativeConnectionServiceTest.share( "role", "Business Analyst", access ) );
    List<NativeConnectionService.View> all = service.list();
    NativeConnectionService.View v = all.isEmpty() ? service.create( r ) : service.update( all.get( 0 ).id, r );
    user.set( "nobody" ); // the target never reads the signed-in user: it is told whom it writes for
    return v;
  }

  /** The report's rows: id (Integer), name, amount, day (java.sql.Date); a limit like the reporting plugin's. */
  private static RowSource rows( int count, long limit ) {
    return new RowSource() {
      int i;

      @Override
      public List<Column> columns() {
        return List.of( new Column( "id", Integer.class ), new Column( "name", String.class ),
          new Column( "amount", BigDecimal.class ), new Column( "day", java.sql.Date.class ) );
      }

      @Override
      public boolean hasNext() {
        return i < count;
      }

      @Override
      public Object[] next() {
        if ( i >= limit ) {
          throw new RowLimitExceeded( limit );
        }
        i++;
        return new Object[] { i, "n" + i, new BigDecimal( i + ".25" ), java.sql.Date.valueOf( LocalDate.of( 2026, 1, i ) ) };
      }

      @Override
      public void close() {
      }
    };
  }

  @Test
  public void theRowsAreWrittenAsTheOwnerWithPortableValues() throws Exception {
    assertEquals( Check.OK, target.check( "Warehouse", "shop.orders", Mode.APPEND, "suzy" ) );
    assertEquals( 3, target.write( "Warehouse", "shop.orders", Mode.APPEND, "suzy", "Sales", rows( 3, 100 ) ).rows() );
    List<Object[]> written = connectors.written.get( "shop.orders" );
    assertEquals( 3, written.size() );
    assertEquals( 1L, written.get( 0 )[ 0 ] );
    assertEquals( new BigDecimal( "1.25" ), written.get( 0 )[ 2 ] );
    assertEquals( LocalDate.of( 2026, 1, 1 ), written.get( 0 )[ 3 ] );
    assertEquals( PortableType.INTEGER, connectors.writtenSchemas.get( "shop.orders" ).columns().get( 0 ).type() );
    assertTrue( audit.toString(), audit.stream().anyMatch( a -> a.startsWith( "user=suzy connection=Warehouse op=write result=ok" ) ) );
  }

  @Test
  public void eachReasonIsAnsweredWithoutConfirmingAConnectionToAStranger() {
    assertEquals( Check.NOT_SHARED, target.check( "Warehouse", "shop.orders", Mode.APPEND, "tiffany" ) );
    assertEquals( Check.NOT_SHARED, target.check( "Nowhere", "shop.orders", Mode.APPEND, "suzy" ) );
    assertEquals( Check.NOT_SHARED, target.check( "Warehouse", "shop.orders", Mode.APPEND, null ) );
    assertEquals( Check.BAD_TABLE, target.check( "Warehouse", "shop.nope", Mode.APPEND, "suzy" ) );
    assertEquals( Check.BAD_TABLE, target.check( "Warehouse", "shop..orders", Mode.APPEND, "suzy" ) );
    assertEquals( Check.MODE_NOT_SAFE, target.check( "Warehouse", "shop.orders", Mode.REPLACE, "suzy" ) );
    connectors.capabilities.add( Capability.REPLACE );
    connectors.capabilities.add( Capability.TRANSACTIONS );
    assertEquals( Check.OK, target.check( "Warehouse", "shop.orders", Mode.REPLACE, "suzy" ) );
    connectors.capabilities.remove( Capability.WRITE );
    assertEquals( Check.CANNOT_WRITE, target.check( "Warehouse", "shop.orders", Mode.APPEND, "suzy" ) );
  }

  @Test
  public void aShareCutToReadRefusesTheNextWrite() throws Exception {
    target.write( "Warehouse", "shop.orders", Mode.APPEND, "suzy", "Sales", rows( 1, 100 ) );
    warehouse( "db1", "READ" );
    try {
      target.write( "Warehouse", "shop.orders", Mode.APPEND, "suzy", "Sales", rows( 1, 100 ) );
      fail();
    } catch ( WriteFailed e ) {
      assertTrue( e.rolledBack() );
      assertEquals( 0, e.rowsWritten() );
    }
    assertEquals( 1, connectors.written.get( "shop.orders" ).size() );
    assertTrue( audit.stream().anyMatch( a -> a.contains( "user=suzy connection=Warehouse op=check-write result=refused not-shared" ) ) );
  }

  @Test
  public void aFailedReplaceLeavesTheOldRows() throws Exception {
    connectors.capabilities.add( Capability.REPLACE );
    connectors.capabilities.add( Capability.TRANSACTIONS );
    target.write( "Warehouse", "shop.orders", Mode.REPLACE, "suzy", "Sales", rows( 2, 100 ) );
    connectors.failWriteAfter = 1;
    try {
      target.write( "Warehouse", "shop.orders", Mode.REPLACE, "suzy", "Sales", rows( 3, 100 ) );
      fail();
    } catch ( WriteFailed e ) {
      assertTrue( e.rolledBack() );
      assertEquals( 0, e.rowsWritten() );
      assertFalse( "the secret is masked: " + e.getMessage(), e.getMessage().contains( TOKEN ) );
    }
    assertEquals( 2, connectors.written.get( "shop.orders" ).size() );
  }

  @Test
  public void aFailedAppendSaysAtMostHowManyRowsMayHaveStayed() throws Exception {
    connectors.failWriteAfter = 2;
    try {
      target.write( "Warehouse", "shop.orders", Mode.APPEND, "suzy", "Sales", rows( 5, 100 ) );
      fail();
    } catch ( WriteFailed e ) {
      assertFalse( e.rolledBack() );
      assertEquals( 3, e.rowsWritten() );
      assertFalse( e.getMessage(), e.getMessage().contains( TOKEN ) );
    }
  }

  @Test
  public void theRowLimitsMessageIsKept() throws Exception {
    try {
      target.write( "Warehouse", "shop.orders", Mode.APPEND, "suzy", "Sales", rows( 5, 2 ) );
      fail();
    } catch ( WriteFailed e ) {
      assertTrue( e.getMessage(), e.getMessage().startsWith( "The report has more than 2 rows" ) );
    }
  }

  @Test
  public void tablesAndTypes() {
    assertEquals( new TableRef( Namespace.of( "shop" ), "orders" ), ConnectorRowTarget.ref( "shop.orders" ) );
    assertEquals( new TableRef( Namespace.DEFAULT, "orders" ), ConnectorRowTarget.ref( "orders" ) );
    assertNull( ConnectorRowTarget.ref( " " ) );
    assertNull( ConnectorRowTarget.ref( "shop." ) );
    assertEquals( PortableType.INTEGER, ConnectorRowTarget.portable( Integer.class ) );
    assertEquals( PortableType.DOUBLE, ConnectorRowTarget.portable( Double.class ) );
    assertEquals( PortableType.TIMESTAMP, ConnectorRowTarget.portable( java.sql.Timestamp.class ) );
    assertEquals( PortableType.STRING, ConnectorRowTarget.portable( Object.class ) );
    assertEquals( "7", ConnectorRowTarget.value( 7, PortableType.STRING ) );
  }
}
