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
import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.di.core.plugins.DatabasePluginType;
import org.pentaho.di.core.plugins.PluginRegistry;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.model.DatasetPreview;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.service.SampleDatasets.Entry;
import org.pentaho.platform.dataaccess.dataset.service.SampleDatasets.Outcome;
import org.pentaho.platform.dataaccess.dataset.service.SampleDatasets.SampleSet;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * CWBA-525: the sample datasets the server installs for itself. Runs the shipped set against small stand-ins for the
 * Healthcare and SaaS tables, through the real dataset service (import, publish).
 */
public class SampleDatasetsTest {

  private static final String HEALTHCARE_DATASET = "healthcare-encounters-by-region";
  private static final String SAAS_DATASET = "saas-mrr-by-plan";

  private Connection db;
  private DatasetService service;
  private final AtomicReference<String> user = new AtomicReference<>( "nobody" );
  private Viewer viewer = Viewer.nobody();
  private final SampleMarker.InMemory marker = new SampleMarker.InMemory();
  private final List<String> ranAs = new ArrayList<>();
  private boolean repositoryReady = true;
  private boolean connectionsThere = true;
  private List<String> administrators = new ArrayList<>( List.of( "zed", "Amy", "mo" ) );
  private boolean switchedOn = true;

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
  }

  private Connection open( String name ) {
    if ( !connectionsThere || !List.of( "Healthcare", "SaaS" ).contains( name ) ) {
      throw new NoSuchElementException( name );
    }
    return (Connection) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { Connection.class },
      ( proxy, method, args ) -> "close".equals( method.getName() ) ? null : method.invoke( db, args ) );
  }

  private SampleDatasets.Environment environment() {
    return new SampleDatasets.Environment() {
      @Override
      public boolean repositoryReady() {
        return repositoryReady;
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
      public DatasetService service() {
        return service;
      }
    };
  }

  private SampleDatasets installer( SampleSet set ) {
    return new SampleDatasets( environment(), marker, set, () -> switchedOn );
  }

  private SampleDatasets installer() {
    return installer( SampleSet.shipped() );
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

  private void delete( String id ) {
    service.delete( id, service.get( id ).getVersion(), true );
  }

  // ------------------------------------------------------------------------------------------------

  @Test
  public void theShippedSetListsTheSamplesAndEachOneIsAValidDefinition() {
    SampleSet set = SampleSet.shipped();
    assertTrue( "a set version", set.version >= 1 );
    assertEquals( List.of( HEALTHCARE_DATASET, SAAS_DATASET ), set.datasets.stream().map( e -> e.id ).toList() );
    for ( Entry e : set.datasets ) {
      DatasetDefinition d = set.definition( e );
      assertEquals( "the file's id is the list's", e.id, d.getId() );
      assertTrue( e.id + " names no owner: the importer owns it", d.getOwner() == null );
      assertTrue( e.since >= 1 && e.since <= set.version );
    }
  }

  @Test
  public void installsEverySampleOnceAndPublishesIt() {
    assertEquals( Outcome.DONE, installer().attempt() );
    assertTrue( exists( HEALTHCARE_DATASET ) );
    assertTrue( exists( SAAS_DATASET ) );
    assertEquals( "owned by whoever installed it, found through the role", "Amy", service.get( SAAS_DATASET ).getDefinition().getOwner() );
    assertTrue( "published", service.get( SAAS_DATASET ).getDefinition().getLegacy() != null );
    SampleMarker done = marker.read();
    assertEquals( 1, done.setVersion );
    assertEquals( new TreeMap<>( java.util.Map.of( HEALTHCARE_DATASET, 1, SAAS_DATASET, 1 ) ), done.installed );

    // the saas sample answers: MRR by plan
    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setFields( List.of( "plan" ) );
    req.setMeasures( List.of( "MRR" ) );
    TreeMap<Object, Object> byPlan = new TreeMap<>();
    service.preview( SAAS_DATASET, null, req ).getRows().forEach( r -> byPlan.put( r.get( 0 ), ( (Number) r.get( 1 ) ).doubleValue() ) );
    assertEquals( new TreeMap<>( java.util.Map.of( "Business", 1890.0, "Starter", 100.0 ) ), byPlan );
  }

  @Test
  public void runsAsAnAdministratorFoundThroughTheRoleNeverAFixedName() {
    installer().attempt();
    assertEquals( "the first by name, ignoring capitals", List.of( "Amy" ), ranAs );
    assertFalse( "no name of its own", ranAs.contains( "admin" ) );

    // an administrator with another name, and nobody called admin
    administrators = new ArrayList<>( List.of( "root-ops" ) );
    ranAs.clear();
    marker.write( new SampleMarker() );
    delete( HEALTHCARE_DATASET );
    delete( SAAS_DATASET );
    installer().attempt();
    assertEquals( List.of( "root-ops" ), ranAs );
    assertEquals( "root-ops", service.get( SAAS_DATASET ).getDefinition().getOwner() );
  }

  @Test
  public void waitsWithoutInstallingWhenNobodyHasTheAdministratorRole() {
    administrators = new ArrayList<>();
    assertEquals( Outcome.WAIT_ADMINISTRATOR, installer().attempt() );
    administrators = new ArrayList<>( java.util.Arrays.asList( null, " " ) );
    assertEquals( "blank names are nobody", Outcome.WAIT_ADMINISTRATOR, installer().attempt() );
    assertEquals( List.of(), ranAs );
    assertFalse( exists( HEALTHCARE_DATASET ) );
    assertEquals( "the marker is untouched", 0, marker.read().setVersion );

    administrators = new ArrayList<>( List.of( "late-admin" ) );
    assertEquals( Outcome.DONE, installer().attempt() );
    assertTrue( exists( HEALTHCARE_DATASET ) );
  }

  @Test
  public void waitsForTheRepository() {
    repositoryReady = false;
    assertEquals( Outcome.WAIT_REPOSITORY, installer().attempt() );
    assertEquals( List.of(), ranAs );
    repositoryReady = true;
    assertEquals( Outcome.DONE, installer().attempt() );
  }

  @Test
  public void waitsForTheConnectionsTheDefaultContentMakesAndInstallsNothingHalfway() {
    connectionsThere = false;
    assertEquals( Outcome.WAIT_CONNECTIONS, installer().attempt() );
    assertFalse( exists( HEALTHCARE_DATASET ) );
    assertFalse( "no draft is left behind", exists( SAAS_DATASET ) );
    assertEquals( 0, marker.read().setVersion );
    assertTrue( marker.read().installed.isEmpty() );
    connectionsThere = true;
    assertEquals( Outcome.DONE, installer().attempt() );
    assertTrue( exists( SAAS_DATASET ) );
  }

  @Test
  public void aDatasetAnAdministratorDeletedDoesNotComeBack() {
    installer().attempt();
    delete( HEALTHCARE_DATASET );
    assertEquals( Outcome.DONE, installer().attempt() );   // the next start
    assertFalse( "deleted for good", exists( HEALTHCARE_DATASET ) );
    assertTrue( exists( SAAS_DATASET ) );
    assertEquals( "the id stays listed", 1, (int) marker.read().installed.get( HEALTHCARE_DATASET ) );
  }

  @Test
  public void aLaterVersionAddsOnlyTheNewSamplesAndNeverBringsBackDeletedOnes() {
    SampleSet v1 = SampleSet.shipped();
    installer( v1 ).attempt();
    delete( SAAS_DATASET );                         // an administrator doesn't want it

    // the next Helix version: the same two, and a new third one
    Entry added = new Entry();
    added.id = "saas-mrr-by-plan-2";
    added.since = 2;
    added.file = "(made by the test)";
    List<Entry> all = new ArrayList<>( v1.datasets );
    all.add( added );
    SampleSet v2 = SampleSet.of( 2, all, e -> {
      DatasetDefinition d = e == added ? v1.definition( v1.datasets.get( 1 ) ) : v1.definition( e );
      d.setId( e.id );
      d.setName( e.id.equals( added.id ) ? "A new sample in set 2" : d.getName() );
      return d;
    } );
    assertEquals( Outcome.DONE, installer( v2 ).attempt() );
    assertTrue( "the new one is installed", exists( "saas-mrr-by-plan-2" ) );
    assertFalse( "the deleted one stays deleted", exists( SAAS_DATASET ) );
    assertTrue( exists( HEALTHCARE_DATASET ) );
    SampleMarker done = marker.read();
    assertEquals( 2, done.setVersion );
    assertEquals( "the first two keep the version that installed them", 1, (int) done.installed.get( SAAS_DATASET ) );
    assertEquals( 2, (int) done.installed.get( "saas-mrr-by-plan-2" ) );
  }

  @Test
  public void aDatasetWithTheSameIdThatIsAlreadyThereIsLeftAloneAndListed() {
    DatasetDefinition mine = SampleSet.shipped().definition( SampleSet.shipped().datasets.get( 1 ) );
    mine.setName( "My own MRR dataset" );
    user.set( "pat" );
    service.create( mine );
    user.set( "nobody" );
    assertEquals( Outcome.DONE, installer().attempt() );
    assertEquals( "My own MRR dataset", service.get( SAAS_DATASET ).getDefinition().getName() );
    assertEquals( "pat", service.get( SAAS_DATASET ).getDefinition().getOwner() );
    assertEquals( "listed, so it stays so", 1, (int) marker.read().installed.get( SAAS_DATASET ) );
  }

  @Test
  public void switchedOffItInstallsNothingAndTouchesNothing() {
    switchedOn = false;
    assertEquals( Outcome.DISABLED, installer().attempt() );
    assertEquals( List.of(), ranAs );
    assertFalse( exists( HEALTHCARE_DATASET ) );
    assertEquals( 0, marker.read().setVersion );
    assertTrue( marker.read().installed.isEmpty() );
  }

  @Test
  public void offByDefaultAndOnlyTrueSwitchesItOn() {
    assertFalse( "off when nothing is set (production servers)", SampleDatasets.enabled( null, null ) );
    assertFalse( "a blank setting is no setting", SampleDatasets.enabled( " ", "" ) );
    for ( String on : new String[] { "true", "TRUE", " true " } ) {
      assertTrue( on, SampleDatasets.enabled( on, null ) );
      assertTrue( on, SampleDatasets.enabled( null, on ) );
    }
    for ( String off : new String[] { "false", "yes", "1", "on", "truee" } ) {
      assertFalse( "'" + off + "' is not 'true'", SampleDatasets.enabled( off, null ) );
      assertFalse( "'" + off + "' is not 'true'", SampleDatasets.enabled( null, off ) );
    }
    // the property wins over the environment variable, both ways; a blank property leaves it to the variable
    assertFalse( SampleDatasets.enabled( "false", "true" ) );
    assertTrue( SampleDatasets.enabled( "true", "false" ) );
    assertTrue( SampleDatasets.enabled( "", "true" ) );
  }

  @Test
  public void theJvmPropertyIsRead() {
    String before = System.getProperty( SampleDatasets.PROPERTY );
    try {
      System.setProperty( SampleDatasets.PROPERTY, "true" );
      assertTrue( SampleDatasets.enabled() );
      System.setProperty( SampleDatasets.PROPERTY, "false" );
      assertFalse( SampleDatasets.enabled() );
    } finally {
      if ( before == null ) {
        System.clearProperty( SampleDatasets.PROPERTY );
      } else {
        System.setProperty( SampleDatasets.PROPERTY, before );
      }
    }
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-525: the row security sample

  private TreeMap<String, Number> encountersByRegionAs( String name, String... roles ) {
    viewer = new Viewer( name, List.of( roles ), a -> null );
    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setFields( List.of( "region" ) );
    req.setMeasures( List.of( "Encounters" ) );
    TreeMap<String, Number> out = new TreeMap<>();
    service.preview( HEALTHCARE_DATASET, null, req ).getRows().forEach( r -> out.put( String.valueOf( r.get( 0 ) ), (Number) r.get( 1 ) ) );
    return out;
  }

  @Test
  public void regionalSeesOnlyItsRegionAndTheOtherSampleRolesSeeEveryRegion() {
    installer().attempt();

    // regional: the Regional Analyst role, which sees the West only (two facilities, three encounters)
    TreeMap<String, Number> regional = encountersByRegionAs( "regional", "Authenticated", "Regional Analyst" );
    assertEquals( List.of( "West" ), new ArrayList<>( regional.keySet() ) );
    assertEquals( 3, regional.get( "West" ).intValue() );

    // the other sample users see every region
    for ( String role : new String[] { "Power User", "Business Analyst", "Report Author", "Administrator" } ) {
      TreeMap<String, Number> all = encountersByRegionAs( "someone", "Authenticated", role );
      assertEquals( role, List.of( "Midwest", "Northeast", "South", "West" ), new ArrayList<>( all.keySet() ) );
      assertEquals( role, 7, all.values().stream().mapToInt( Number::intValue ).sum() );
    }

    // viewer has no role a rule names: no rows, not every row
    assertEquals( TreeMap.class, encountersByRegionAs( "viewer", "Authenticated" ).getClass() );
    assertTrue( encountersByRegionAs( "viewer", "Authenticated" ).isEmpty() );

    // a person who is in both roles sees the union: the rules grant, they never take away
    assertEquals( 4, encountersByRegionAs( "both", "Authenticated", "Regional Analyst", "Power User" ).size() );
  }

  @Test
  public void anAdministratorCanPreviewAsTheRegionalRole() {
    installer().attempt();
    viewer = new Viewer( "admin", List.of( "Administrator", "Authenticated" ), a -> null );
    DatasetPreview.Request req = new DatasetPreview.Request();
    req.setFields( List.of( "region", "state" ) );
    req.setMeasures( List.of( "Total charges" ) );
    req.setAsRole( "Regional Analyst" );
    List<String> regions = new ArrayList<>();
    service.preview( HEALTHCARE_DATASET, null, req ).getRows().forEach( r -> regions.add( r.get( 0 ) + "/" + r.get( 1 ) ) );
    java.util.Collections.sort( regions );
    assertEquals( List.of( "West/California", "West/Washington" ), regions );
  }
}
