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
package org.pentaho.platform.dataaccess.dataset.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/** CWBA-77: JSON read as rows. */
public class JsonRowsTest {

  private static List<Map<String, String>> rows( String json, String path ) throws Exception {
    return JsonRows.rows( new ObjectMapper().readTree( json ), JsonRows.parse( path ) );
  }

  @Test
  public void aDocumentOfRecordsFlattensNestedObjects() throws Exception {
    List<Map<String, String>> r = rows( "[{\"id\":1,\"customer\":{\"name\":\"Atelier\",\"address\":{\"city\":\"Nantes\"}},\"tags\":[\"a\",\"b\"],"
      + "\"paid\":true,\"note\":null},{\"id\":2,\"customer\":{\"name\":\"Signal\"},\"extra\":[{\"x\":1}]}]", null );
    assertEquals( 2, r.size() );
    assertEquals( "{id=1, customer.name=Atelier, customer.address.city=Nantes, tags=a, b, paid=true, note=null}", r.get( 0 ).toString() );
    assertEquals( "{id=2, customer.name=Signal, extra=[{\"x\":1}]}", r.get( 1 ).toString() );
    // One object: one row.
    assertEquals( 1, rows( "{\"id\":1}", "$" ).size() );
  }

  @Test
  public void aPathSaysWhereTheRowsAre() throws Exception {
    String doc = "{\"data\":{\"items\":[{\"sku\":\"S10\"},{\"sku\":\"S24\"}]},\"orders\":[{\"id\":10,\"status\":\"Shipped\",\"lines\":"
      + "[{\"sku\":\"S10\",\"qty\":3},{\"sku\":\"S24\",\"qty\":1}]},{\"id\":11,\"lines\":[{\"sku\":\"S10\",\"qty\":7}]}]}";
    assertEquals( "[{sku=S10}, {sku=S24}]", rows( doc, "data.items[*]" ).toString() );
    assertEquals( "[{sku=S10}, {sku=S24}]", rows( doc, "$.data.items" ).toString() );
    assertEquals( "[{orders.id=10, orders.status=Shipped, sku=S10, qty=3}, {orders.id=10, orders.status=Shipped, sku=S24, qty=1}, "
      + "{orders.id=11, sku=S10, qty=7}]", rows( doc, "orders[*].lines[*]" ).toString() );
    assertEquals( "[]", rows( doc, "nothing[*]" ).toString() );
  }

  @Test
  public void aPathThatIsntOneIsRefused() {
    for ( String bad : List.of( "a..b", "a[1]", "a.[*]x" ) ) {
      try {
        JsonRows.check( bad );
        fail( bad );
      } catch ( IllegalArgumentException e ) {
        assertEquals( "\"" + bad + "\" isn't a path such as data.items[*] or orders[*].lines[*]", e.getMessage() );
      }
    }
  }
}
