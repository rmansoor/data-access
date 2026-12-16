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

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A VFS connection as stored (CWBA-392): its type, settings, the folder it is limited to, who it is shared with and what
 * each share allows. Secrets are encrypted ({@code CloudSecrets}, AES-256-GCM): only the server reads them and no API
 * returns them. This is the former cloud connection (CWBA-367) with per-share permissions.
 */
@JsonIgnoreProperties( ignoreUnknown = true )
@JsonInclude( JsonInclude.Include.NON_NULL )
public class VfsConnectionRecord {

  /** A share: a role or a user, and the permissions it grants (names of {@code VfsAccess}). */
  @JsonIgnoreProperties( ignoreUnknown = true )
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static class Share {
    public static final String ROLE = "role";
    public static final String USER = "user";
    private String kind;
    private String name;
    private Set<String> access = new LinkedHashSet<>();

    public Share() {
    }

    public Share( String kind, String name, Set<String> access ) {
      this.kind = kind;
      this.name = name;
      this.access = new LinkedHashSet<>( access );
    }

    public String getKind() {
      return kind;
    }

    public void setKind( String kind ) {
      this.kind = kind;
    }

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }

    public Set<String> getAccess() {
      return access;
    }

    public void setAccess( Set<String> access ) {
      this.access = access == null ? new LinkedHashSet<>() : new LinkedHashSet<>( access );
    }
  }

  private String id;
  private String name;
  private String type;
  private Map<String, String> settings = new LinkedHashMap<>();
  private Map<String, String> secrets = new LinkedHashMap<>();
  private String container;
  private String prefix;
  private List<Share> shares = new ArrayList<>();
  private String createdBy;
  private String created;
  private String changedBy;
  private String changed;

  public VfsConnectionRecord() {
  }

  /** A deep copy. */
  public VfsConnectionRecord copy() {
    VfsConnectionRecord c = new VfsConnectionRecord();
    c.id = id;
    c.name = name;
    c.type = type;
    c.settings = new LinkedHashMap<>( settings );
    c.secrets = new LinkedHashMap<>( secrets );
    c.container = container;
    c.prefix = prefix;
    c.shares = new ArrayList<>();
    for ( Share s : shares ) {
      c.shares.add( new Share( s.getKind(), s.getName(), s.getAccess() ) );
    }
    c.createdBy = createdBy;
    c.created = created;
    c.changedBy = changedBy;
    c.changed = changed;
    return c;
  }

  public String getId() {
    return id;
  }

  public void setId( String id ) {
    this.id = id;
  }

  public String getName() {
    return name;
  }

  public void setName( String name ) {
    this.name = name;
  }

  /** The provider type: {@code s3}, {@code azure}, {@code gcs}, ... */
  public String getType() {
    return type;
  }

  public void setType( String type ) {
    this.type = type;
  }

  /** The provider's settings, plus {@code auth} (the authentication method) and, for S3, {@code preset}. */
  public Map<String, String> getSettings() {
    return settings;
  }

  public void setSettings( Map<String, String> settings ) {
    this.settings = settings == null ? new LinkedHashMap<>() : new LinkedHashMap<>( settings );
  }

  /** Secret fields by name, each encrypted. */
  public Map<String, String> getSecrets() {
    return secrets;
  }

  public void setSecrets( Map<String, String> secrets ) {
    this.secrets = secrets == null ? new LinkedHashMap<>() : new LinkedHashMap<>( secrets );
  }

  /** The bucket (S3, GCS) or container (Azure) the connection is limited to. */
  public String getContainer() {
    return container;
  }

  public void setContainer( String container ) {
    this.container = container;
  }

  /** A folder in the container the connection is limited to; null for the whole container. */
  public String getPrefix() {
    return prefix;
  }

  public void setPrefix( String prefix ) {
    this.prefix = prefix;
  }

  public List<Share> getShares() {
    return shares;
  }

  public void setShares( List<Share> shares ) {
    this.shares = shares == null ? new ArrayList<>() : new ArrayList<>( shares );
  }

  public String getCreatedBy() {
    return createdBy;
  }

  public void setCreatedBy( String createdBy ) {
    this.createdBy = createdBy;
  }

  public String getCreated() {
    return created;
  }

  public void setCreated( String created ) {
    this.created = created;
  }

  public String getChangedBy() {
    return changedBy;
  }

  public void setChangedBy( String changedBy ) {
    this.changedBy = changedBy;
  }

  public String getChanged() {
    return changed;
  }

  public void setChanged( String changed ) {
    this.changed = changed;
  }
}
