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

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A saved connection on a native (non-JDBC) connector plugin (CWBA-717): which connector, its settings, its secrets
 * (each sealed with the server's key, bound to the connection id and the property name) and who may use it.
 */
@JsonIgnoreProperties( ignoreUnknown = true )
@JsonInclude( JsonInclude.Include.NON_NULL )
public class NativeConnectionRecord {

  /** A share: a role or a user, and what it grants ({@link NativeConnectionService.Access} names). */
  @JsonIgnoreProperties( ignoreUnknown = true )
  public static class Share {
    public static final String ROLE = "role";
    public static final String USER = "user";
    public String kind;
    public String name;
    public Set<String> access = new LinkedHashSet<>();

    public Share() {
    }

    public Share( String kind, String name, Set<String> access ) {
      this.kind = kind;
      this.name = name;
      this.access = new LinkedHashSet<>( access );
    }
  }

  public String id;
  public String name;
  /** The connector's id, as in its connector.json. */
  public String connector;
  public Map<String, String> settings = new LinkedHashMap<>();
  /** Sealed values ({@code aesgcm1:…}), never clear text. */
  public Map<String, String> secrets = new LinkedHashMap<>();
  public List<Share> shares = new ArrayList<>();
  /**
   * Whether Tray and Carte workers and the PDI designer may use the connection (CWBA-624e); {@code null}, as in
   * connections saved before, means yes. Not a connector setting: changing it doesn't ask for the secrets again.
   */
  public Boolean usableByWorkers;
  public String createdBy;
  public String created;
  public String changedBy;
  public String changed;

  public NativeConnectionRecord copy() {
    NativeConnectionRecord c = new NativeConnectionRecord();
    c.id = id;
    c.name = name;
    c.connector = connector;
    c.settings = new LinkedHashMap<>( settings );
    c.secrets = new LinkedHashMap<>( secrets );
    c.shares = new ArrayList<>();
    for ( Share s : shares ) {
      c.shares.add( new Share( s.kind, s.name, s.access ) );
    }
    c.usableByWorkers = usableByWorkers;
    c.createdBy = createdBy;
    c.created = created;
    c.changedBy = changedBy;
    c.changed = changed;
    return c;
  }
}
