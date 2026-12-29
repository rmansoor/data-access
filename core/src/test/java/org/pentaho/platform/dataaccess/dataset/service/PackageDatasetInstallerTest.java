/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.di.core.plugins.DatabasePluginType;
import org.pentaho.di.core.plugins.PluginRegistry;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.model.PublishedIds;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter;

/**
 * CWBA-1126: the samples packages' datasets, through the real dataset service (import, publish) on small stand-ins for the
 * SaaS and Retail tables: made as the given user, who owns them; waiting for a connection that isn't there; an id that is
 * there refused unless replacing; removed; the first administrator. The definitions are copies of the samples packages'
 * (pentaho-platform assemblies/pentaho-samples/src/main/packages/<id>/datasets).
 */
public class PackageDatasetInstallerTest {

  private static final String SAAS = "saas-mrr-by-plan";
  private static final String RETAIL = "retail-sales-by-region";

  private Connection db;
  private Connection retailDb;
  private boolean retailThere = true;
  private boolean connectionsThere = true;
  private DatasetService service;
  private final AtomicReference<String> user = new AtomicReference<>( "nobody" );
  private Viewer viewer = Viewer.nobody();
  private final List<String> ranAs = new ArrayList<>();
  private List<String> administrators = new ArrayList<>( List.of( "zed", "Amy", "mo" ) );
  private PackageDatasetInstaller installer;

  @BeforeClass
  public static void databaseTypes() throws Exception {
    PluginRegistry.addPluginType( DatabasePluginType.getInstance() );
    PluginRegistry.init( true );
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:samples" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      // the columns of the Healthcare and SaaS tables the samples use, with a few rows
      st.execute( "CREATE TABLE FACILITY (FACILITY_ID INTEGER, FACILITY_NAME VARCHAR(60), STATE_NAME VARCHAR(30), REGION VARCHAR(20))" );
      st.execute( "CREATE TABLE DIM_DATE (DATE_KEY INTEGER, YEAR_ID INTEGER, QTR_NAME VARCHAR(4))" );
      st.execute( "CREATE TABLE ENCOUNTER (ENCOUNTER_ID INTEGER, ENCOUNTER_TYPE VARCHAR(15), LENGTH_OF_STAY INTEGER,"
        + " TOTAL_CHARGES DECIMAL(12,2), FACILITY_ID INTEGER, ADMIT_DATE_KEY INTEGER)" );
      st.execute( "INSERT INTO FACILITY VALUES (1, 'Harbor Medical', 'Massachusetts', 'Northeast'), (2, 'Lakeshore', 'Illinois', 'Midwest'),"
        + " (3, 'Peachtree', 'Georgia', 'South'), (4, 'Bayview', 'California', 'West'), (5, 'Cascade', 'Washington', 'West')" );
      st.execute( "INSERT INTO DIM_DATE VALUES (20240115, 2024, 'QTR1'), (20240715, 2024, 'QTR3')" );
      st.execute( "INSERT INTO ENCOUNTER VALUES (1, 'Inpatient', 4, 9000.00, 1, 20240115), (2, 'Outpatient', 0, 300.00, 1, 20240115),"
        + " (3, 'Emergency', 1, 1500.00, 2, 20240715), (4, 'Inpatient', 6, 12000.00, 3, 20240715),"
        + " (5, 'Outpatient', 0, 250.00, 4, 20240115), (6, 'Inpatient', 3, 7000.00, 4, 20240715), (7, 'Emergency', 1, 1800.00, 5, 20240115)" );
      st.execute( "CREATE TABLE PLAN (PLAN_ID INTEGER, PLAN_NAME VARCHAR(20))" );
      st.execute( "CREATE TABLE DIM_MONTH (MONTH_KEY INTEGER, YEAR_ID INTEGER, YEAR_MONTH VARCHAR(7))" );
      st.execute( "CREATE TABLE MRR_MONTHLY (ACCOUNT_ID INTEGER, MONTH_KEY INTEGER, PLAN_ID INTEGER, SEATS INTEGER, MRR DECIMAL(12,2),"
        + " NET_NEW_MRR DECIMAL(12,2))" );
      st.execute( "INSERT INTO PLAN VALUES (1, 'Starter'), (2, 'Business')" );
      st.execute( "INSERT INTO DIM_MONTH VALUES (202401, 2024, '2024-01'), (202402, 2024, '2024-02')" );
      st.execute( "INSERT INTO MRR_MONTHLY VALUES (1, 202401, 1, 5, 100.00, 100.00), (2, 202401, 2, 20, 900.00, 900.00),"
        + " (2, 202402, 2, 22, 990.00, 90.00)" );
    }
    retailDb = DriverManager.getConnection( "jdbc:hsqldb:mem:retail" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = retailDb.createStatement() ) {
      // the columns of the Retail tables the sample uses: one line per region, two in the West
      st.execute( "CREATE TABLE CUSTOMER (CUSTOMER_ID INTEGER, STATE CHAR(2), REGION VARCHAR(10), LOYALTY_TIER VARCHAR(10))" );
      st.execute( "CREATE TABLE PRODUCT (PRODUCT_ID INTEGER, DEPARTMENT VARCHAR(20), CATEGORY_NAME VARCHAR(24))" );
      st.execute( "CREATE TABLE DIM_DATE (DATE_KEY INTEGER, YEAR_ID INTEGER, QTR_NAME VARCHAR(4))" );
      st.execute( "CREATE TABLE ORDER_LINE (LINE_ID INTEGER, ORDER_DATE_KEY INTEGER, PRODUCT_ID INTEGER, QUANTITY INTEGER,"
        + " LINE_TOTAL DECIMAL(10,2), CUSTOMER_ID INTEGER, CHANNEL VARCHAR(5), RETURNED INTEGER)" );
      st.execute( "INSERT INTO CUSTOMER VALUES (1, 'MA', 'Northeast', 'Member'), (2, 'IL', 'Midwest', 'Gold'),"
        + " (3, 'GA', 'South', 'Silver'), (4, 'CA', 'West', 'Member'), (5, 'CO', 'West', 'Platinum')" );
      st.execute( "INSERT INTO PRODUCT VALUES (1, 'Garden', 'Planters & Pots'), (2, 'Outdoor Living', 'Patio Heaters')" );
      st.execute( "INSERT INTO DIM_DATE VALUES (20240115, 2024, 'QTR1'), (20241120, 2024, 'QTR4')" );
      st.execute( "INSERT INTO ORDER_LINE VALUES (1, 20240115, 1, 2, 40.00, 1, 'Store', 0), (2, 20240115, 2, 1, 300.00, 2, 'Web', 0),"
        + " (3, 20241120, 1, 1, 20.00, 3, 'Store', 1), (4, 20241120, 2, 1, 280.00, 4, 'Web', 0), (5, 20241120, 1, 3, 60.00, 5, 'Store', 0)" );
    }
    TablesSourceAdapter tables = new TablesSourceAdapter( this::open, SourceLimits.standard() );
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
        return true;
      }

      @Override
      public Viewer viewer() {
        return viewer;
      }
    }, user::get, new InMemoryDatasetSharing( user::get, List::of ),
      new SourceAdapters( new ArrayList<>( List.of( tables ) ) ).withPublisher( new InMemoryModelPublisher() ).withConnections( this::open ) );
  }

  @After
  public void tearDown() throws Exception {
    db.close();
    retailDb.close();
  }

  private Connection open( String name ) {
    boolean retail = "Retail".equals( name );
    if ( !connectionsThere || retail && !retailThere || !retail && !List.of( "Healthcare", "SaaS" ).contains( name ) ) {
      throw new NoSuchElementException( name );
    }
    Connection target = retail ? retailDb : db;
    return (Connection) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { Connection.class },
      ( proxy, method, args ) -> "close".equals( method.getName() ) ? null : method.invoke( target, args ) );
  }

  @Before
  public void installer() {
    installer = new PackageDatasetInstaller( new PackageDatasetInstaller.Platform() {
      @Override
      public DatasetService service() {
        return service;
      }

      @Override
      public List<String> administrators() {
        return administrators;
      }

      @Override
      public <T> T runAs( String who, Callable<T> work ) throws Exception {
        ranAs.add( who );
        String before = user.getAndSet( who );
        try {
          return work.call();
        } finally {
          user.set( before );
        }
      }

      @Override
      public Optional<byte[]> read( String path ) {
        for ( String id : List.of( SAAS, RETAIL ) ) {
          if ( path.equals( DatasetPaths.definitionPath( id ) ) && exists( id ) ) {
            return Optional.of( new DatasetJson().write( service.get( id ).getDefinition() ).getBytes( StandardCharsets.UTF_8 ) );
          }
        }
        return Optional.empty();
      }
    } );
  }

  private static byte[] definition( String id ) throws IOException {
    try ( InputStream in = PackageDatasetInstallerTest.class.getResourceAsStream( "package-datasets/" + id + ".json" ) ) {
      return in.readAllBytes();
    }
  }

  private boolean exists( String id ) {
    try {
      service.get( id );
      return true;
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.NOT_FOUND, e.getCode() );
      return false;
    }
  }

  // ------------------------------------------------------------------------------------------------

  @Test
  public void theFirstAdministratorIsTheLowestNameIgnoringCase() {
    assertEquals( Optional.of( "Amy" ), installer.firstAdministrator() );
    administrators = new ArrayList<>();
    assertEquals( Optional.empty(), installer.firstAdministrator() );
  }

  @Test
  public void aDatasetIsMadeAndPublishedAsTheGivenUserWhoOwnsIt() throws Exception {
    Optional<String> state = installer.install( SAAS, definition( SAAS ), "Amy", false );
    assertTrue( state.isPresent() );
    assertEquals( state, installer.state( SAAS ) );
    assertEquals( List.of( "Amy" ), ranAs );
    assertEquals( "Amy", service.get( SAAS ).getDefinition().getOwner() );
    assertTrue( PublishedIds.published( service.get( SAAS ).getDefinition() ) );
    // the retail one too (its own connection, and the row rules)
    assertTrue( installer.install( RETAIL, definition( RETAIL ), "Amy", false ).isPresent() );
  }

  @Test
  public void aDatasetWhoseConnectionIsntThereWaits() throws Exception {
    retailThere = false;
    assertEquals( Optional.empty(), installer.install( RETAIL, definition( RETAIL ), "Amy", false ) );
    assertFalse( exists( RETAIL ) );
  }

  @Test
  public void anIdThatIsThereIsRefusedUnlessReplacing() throws Exception {
    installer.install( SAAS, definition( SAAS ), "Amy", false );
    try {
      installer.install( SAAS, definition( SAAS ), "Amy", false );
      fail( "installed twice" );
    } catch ( IOException expected ) {
      assertTrue( expected.getMessage(), expected.getMessage().contains( "is there already" ) );
    }
    String edited = new String( definition( SAAS ), StandardCharsets.UTF_8 ).replaceFirst( "\"name\": \"", "\"name\": \"New " );
    Optional<String> after = installer.install( SAAS, edited.getBytes( StandardCharsets.UTF_8 ), "Amy", true );
    assertTrue( after.isPresent() );
    assertTrue( service.get( SAAS ).getDefinition().getName().startsWith( "New " ) );
  }

  @Test
  public void aDefinitionForAnotherIdIsRefused() throws Exception {
    try {
      installer.install( RETAIL, definition( SAAS ), "Amy", false );
      fail( "installed under another id" );
    } catch ( IOException expected ) {
      assertTrue( expected.getMessage(), expected.getMessage().contains( "is for " + SAAS ) );
    }
  }

  @Test
  public void aDatasetIsRemovedAsTheFirstAdministrator() throws Exception {
    installer.install( SAAS, definition( SAAS ), "Amy", false );
    ranAs.clear();
    assertEquals( List.of(), installer.delete( SAAS ) );
    assertFalse( exists( SAAS ) );
    assertEquals( List.of( "Amy" ), ranAs );
    assertEquals( Optional.empty(), installer.state( SAAS ) );
    assertEquals( List.of(), installer.delete( SAAS ) );   // gone already: nothing to do
  }
}
