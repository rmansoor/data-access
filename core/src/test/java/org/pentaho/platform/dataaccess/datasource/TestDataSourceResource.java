/*!
* This program is free software; you can redistribute it and/or modify it under the
* terms of the GNU Lesser General Public License, version 2.1 as published by the Free Software
* Foundation.
*
* You should have received a copy of the GNU Lesser General Public License along with this
* program; if not, you can obtain a copy at http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html
* or from the Free Software Foundation, Inc.,
* 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
*
* This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
* without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
* See the GNU Lesser General Public License for more details.
*
* Copyright (c) 2002-2017 Hitachi Vantara..  All rights reserved.
*/

package org.pentaho.platform.dataaccess.datasource;

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.json.JSONObject;
import org.pentaho.database.model.DatabaseAccessType;
import org.pentaho.database.model.DatabaseConnection;
import org.pentaho.database.model.IDatabaseConnection;

import org.glassfish.jersey.client.ClientProperties;
import org.glassfish.jersey.client.authentication.HttpAuthenticationFeature;

public class TestDataSourceResource {
  private static final String CONNECTION_NAME = "TylerSales";

  private static final String add_url =   "http://localhost:8080/pentaho/plugin/data-access/api/connection/add";


  private static final String update_url =   "http://localhost:8080/pentaho/plugin/data-access/api/connection/update";

  private static final String getURL =    "http://localhost:8080/pentaho/plugin/data-access/api/connection/get";

  private static final String delete_url ="http://localhost:8080/pentaho/plugin/data-access/api/connection/delete";

  private static Client client = null;

  public static void main(String[] args) {
    IDatabaseConnection conn = getConnectionByName(CONNECTION_NAME);
    
    if(conn == null)
      add();
    else
      update();
    conn = getConnectionByName(CONNECTION_NAME);
    if(conn != null){
      System.out.println("GetConn "+ conn.getName());
      delete();
    }
  }

  private static void update() {
    init();
    IDatabaseConnection connection = createConnectionObject();
    String conn = (new JSONObject(connection)).toString();
    System.out.println(conn);
    try {

      WebTarget resource = client.target(update_url);
      Response result = resource.request(MediaType.APPLICATION_JSON).post(Entity.json(conn));
      System.out.println(result);
    } catch (Exception ex) {
      System.out.println("Error in update");
    }
  }

  private static void delete() {
    init();
    WebTarget resource = client.target(delete_url);
    IDatabaseConnection connection = createConnectionObject();
    String conn = (new JSONObject(connection)).toString();
    System.out.println(conn);
    try {
      Response result = resource
          //.type(MediaType.APPLICATION_FORM_URLENCODED_TYPE)
          //.accept(MediaType.APPLICATION_JSON_TYPE)
          .request(MediaType.APPLICATION_JSON)
          .post(Entity.json(conn));
      System.out.println(result);
    } catch (Exception ex) {
      System.out.println("Error in Delete");
    }
  }

  private static void init() {
    client = ClientBuilder.newClient().register(HttpAuthenticationFeature.basic("joe", "password"));
  }

  private static void add() {
    init();
    IDatabaseConnection connection = createConnectionObject();
    String conn = (new JSONObject(connection)).toString();
    System.out.println(conn);
    try {

      WebTarget resource = client.target(add_url);
      Response result = resource.request(MediaType.APPLICATION_JSON).post(Entity.json(conn));
      System.out.println(result);
    } catch (Exception ex) {
      System.out.println("Error in Add");
    }
  }

  private static IDatabaseConnection createConnectionObject() {  
    IDatabaseConnection connection = new DatabaseConnection();
    connection.setAccessType(DatabaseAccessType.NATIVE);
//    connection.setDriverClass("org.hsqldb.jdbcDriver");
//    connection.setUrl("jdbc:hsqldb:hsql://localhost:9001/sampledata");
    connection.setUsername("pentaho_user");
    connection.setPassword("password");
    connection.setName(CONNECTION_NAME);
    return connection;
  }

  private static IDatabaseConnection getConnectionByName(String aConnecitonName) {
    // the name goes in the body of a GET, as before; the Jakarta client needs its HTTP check turned off for that
    Client client = ClientBuilder.newClient().property(ClientProperties.SUPPRESS_HTTP_COMPLIANCE_VALIDATION, true);
    IDatabaseConnection connection = null;
    WebTarget resource = client.target(getURL);
    try {
      connection = resource.request()
          .method("GET", Entity.entity(aConnecitonName, MediaType.APPLICATION_XML), DatabaseConnection.class);
    } catch (Exception ex) {
      ex.printStackTrace();
    }
    return connection;
  }
}
