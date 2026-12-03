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
import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.migration.WizardSources;
import org.pentaho.platform.dataaccess.dataset.model.PhysicalSource;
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
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** CWBA-186: the wizard's one-to-one joins are read from the side that repeats, as the database shows. */
public class WizardJoinDirectionTest {

  private Connection db;
  private DatasetService service;
  private InMemoryDatasetStore store;
  private boolean slow;

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:joins" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      // Steel Wheels' shape: an order has several lines, a customer several orders, a product several lines.
      st.execute( "CREATE TABLE CUSTOMER_W_TER (CUSTOMERNUMBER INTEGER, CUSTOMERNAME VARCHAR(40))" );
      st.execute( "CREATE TABLE ORDERS (ORDERNUMBER INTEGER, CUSTOMERNUMBER INTEGER, STATUS VARCHAR(20))" );
      st.execute( "CREATE TABLE ORDERDETAILS (ORDERNUMBER INTEGER, PRODUCTCODE VARCHAR(10), QUANTITYORDERED INTEGER)" );
      st.execute( "CREATE TABLE PRODUCTS (PRODUCTCODE VARCHAR(10), PRODUCTNAME VARCHAR(40))" );
      st.execute( "INSERT INTO CUSTOMER_W_TER VALUES (1, 'Atelier'), (2, 'Signal')" );
      st.execute( "INSERT INTO ORDERS VALUES (10, 1, 'Shipped'), (11, 1, 'Shipped'), (12, 2, 'On Hold')" );
      st.execute( "INSERT INTO ORDERDETAILS VALUES (10, 'C1', 2), (10, 'P1', 1), (11, 'C1', 5), (12, 'P1', 1)" );
      st.execute( "INSERT INTO PRODUCTS VALUES ('C1', 'Mustang'), ('P1', 'Spitfire')" );
    }
    WizardSources.InMemory wizard = new WizardSources.InMemory();
    String xmi = WizardUpgradeTest.file( "Sample_DB_Table_Joins" );
    wizard.add( "Sample_DB_Table_Joins.xmi", WizardUpgradeTest.parse( xmi ), xmi );
    TablesSourceAdapter tables = new TablesSourceAdapter( name -> {
      if ( !"SampleData".equals( name ) ) {
        throw new NoSuchElementException( name );
      }
      return (Connection) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { Connection.class },
        ( proxy, method, args ) -> {
          if ( "close".equals( method.getName() ) ) {
            return null;
          }
          Object out = method.invoke( db, args );
          if ( slow && "createStatement".equals( method.getName() ) ) {
            Statement real = (Statement) out;
            // A database that stops every query for taking too long, with a driver message nobody should read.
            return Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { Statement.class }, ( p, m, a ) -> {
              if ( "executeQuery".equals( m.getName() ) ) {
                throw new java.sql.SQLException( "ERROR: canceling statement due to statement timeout [internal: pid 4242]", "57014" );
              }
              return m.invoke( real, a );
            } );
          }
          return out;
        } );
    }, SourceLimits.standard() );
    store = new InMemoryDatasetStore();
    service = new DatasetService( store, new DatasetPermissions() {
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
        return false;
      }
    }, () -> "admin", new InMemoryDatasetSharing( () -> "admin", List::of ),
      new SourceAdapters( new ArrayList<>( List.of( tables ) ) ).withWizardSources( wizard ) );
  }

  @After
  public void tearDown() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "SHUTDOWN" );
    }
  }

  private static List<String> joins( DatasetDefinition d ) {
    List<String> out = new ArrayList<>();
    d.getRelationships().forEach( r -> out.add( r.getFromTable() + "." + r.getFromColumn() + " -> " + r.getToTable() + "." + r.getToColumn()
      + " " + r.getCardinality() ) );
    return out;
  }

  @Test
  public void eachJoinIsReadFromTheSideThatRepeats() {
    DatasetService.WizardPreview p = service.wizardSource( "Sample_DB_Table_Joins.xmi" );
    DatasetDefinition d = p.getConversion().getDefinition();
    // Two of the wizard's joins were listed from their one side; the lines' product join already read right.
    assertEquals( List.of( "ORDERDETAILS.ORDERNUMBER -> ORDERS.ORDERNUMBER MANY_TO_ONE",
      "ORDERS.CUSTOMERNUMBER -> CUSTOMER_W_TER.CUSTOMERNUMBER MANY_TO_ONE",
      "ORDERDETAILS.PRODUCTCODE -> PRODUCTS.PRODUCTCODE MANY_TO_ONE" ), joins( d ) );
    assertTrue( p.getConversion().getNotes().toString(), p.getConversion().getNotes().stream()
      .anyMatch( n -> n.startsWith( "The join of \"ORDERS\" and \"ORDERDETAILS\" is read from \"ORDERDETAILS\"" ) ) );
    // The order lines are the fact table now, and publishing still keeps every name reports use.
    PhysicalSource source = PhysicalSource.of( d, "SampleData", null );
    assertEquals( "ORDERDETAILS", source.getTables().get( 0 ).getName() );
    assertNull( p.getCheck().getUnpublishable() );
    assertEquals( List.of(), p.getCheck().getDifferences() );
    // And no join repeats its looked-up key any more.
    assertEquals( List.of(), service.joinWarnings( service.upgrade( "Sample_DB_Table_Joins.xmi" ).getDataset().getDefinition().getId() ) );
  }

  @Test
  public void aCheckThatTakesTooLongLeavesTheJoinAndSaysSoBriefly() {
    slow = true;
    DatasetService.WizardPreview p = service.wizardSource( "Sample_DB_Table_Joins.xmi" );
    List<String> notes = p.getConversion().getNotes();
    assertTrue( notes.toString(), notes.stream().anyMatch( n ->
      n.equals( "The direction of the join of \"ORDERS\" and \"ORDERDETAILS\" couldn't be checked in the database (the check took "
        + "too long): it is read as the wizard listed it" ) ) );
    assertTrue( notes.toString(), notes.stream().noneMatch( n -> n.contains( "pid 4242" ) ) );
  }
}
