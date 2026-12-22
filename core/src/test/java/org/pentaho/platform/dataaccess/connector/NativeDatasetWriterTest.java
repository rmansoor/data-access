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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;
import org.pentaho.helix.connector.spi.Column;
import org.pentaho.helix.connector.spi.ConnectorSession;
import org.pentaho.helix.connector.spi.Namespace;
import org.pentaho.helix.connector.spi.PortableType;
import org.pentaho.helix.connector.spi.ReadRequest;
import org.pentaho.helix.connector.spi.RowStream;
import org.pentaho.helix.connector.spi.TableRef;
import org.pentaho.helix.connector.spi.TableSchema;
import org.pentaho.helix.connector.spi.WriteMode;
import org.pentaho.helix.connector.spi.WriteRequest;
import org.pentaho.helix.connector.spi.WriteResult;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ConnectorOutput;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;

/** The SPI request a dataset output becomes, and which connectors can be told UPSERT's keys (CWBA-728). */
public class NativeDatasetWriterTest {

  private static final TableSchema SCHEMA = new TableSchema( TableRef.of( "t" ), List.of( Column.of( "id",
    PortableType.INTEGER ), Column.of( "name", PortableType.STRING ) ) );

  private static ConnectorOutput output( ConnectorOutput.Mode mode, String... keys ) {
    ConnectorOutput o = new ConnectorOutput();
    o.setMode( mode );
    o.setKeys( new java.util.ArrayList<>( List.of( keys ) ) );
    return o;
  }

  @Test
  public void eachModeBecomesItsRequest() {
    assertEquals( WriteRequest.of( WriteMode.APPEND ), NativeDatasetWriter.request( output( ConnectorOutput.Mode.APPEND ),
      SCHEMA ) );
    assertEquals( WriteRequest.of( WriteMode.REPLACE ), NativeDatasetWriter.request( output(
      ConnectorOutput.Mode.REPLACE ), SCHEMA ) );
    assertEquals( WriteRequest.upsert( "id" ), NativeDatasetWriter.request( output( ConnectorOutput.Mode.UPSERT, "id" ),
      SCHEMA ) );
  }

  @Test
  public void upsertKeysMustBeWrittenColumns() {
    try {
      NativeDatasetWriter.request( output( ConnectorOutput.Mode.UPSERT, "code" ), SCHEMA );
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
      assertEquals( "connectorOutput.keys", e.getPath() );
      return;
    }
    throw new AssertionError( "expected a refusal" );
  }

  @Test
  public void onlyASessionThatOverridesTheRequestFormIsToldTheKeys() {
    assertFalse( NativeDatasetWriter.takesRequests( new OldStyle() ) );
    assertTrue( NativeDatasetWriter.takesRequests( new Keyed() ) );
  }

  private static class OldStyle implements ConnectorSession {
    @Override public void test() { }

    @Override public List<Namespace> namespaces() {
      return List.of();
    }

    @Override public List<TableRef> tables( Namespace namespace ) {
      return List.of();
    }

    @Override public TableSchema describe( TableRef table ) {
      return SCHEMA;
    }

    @Override public RowStream read( TableRef table, ReadRequest request ) {
      throw new UnsupportedOperationException();
    }

    @Override public WriteResult write( TableRef table, WriteMode mode, RowStream rows ) {
      return new WriteResult( 0 );
    }

    @Override public void close() { }
  }

  private static final class Keyed extends OldStyle {
    @Override public WriteResult write( TableRef table, WriteRequest request, RowStream rows ) {
      return new WriteResult( 0 );
    }
  }
}
