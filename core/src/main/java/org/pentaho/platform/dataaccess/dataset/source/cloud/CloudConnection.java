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
package org.pentaho.platform.dataaccess.dataset.source.cloud;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A cloud storage connection an administrator made in the console (CWBA-367): its type, settings and secrets, the
 * folder it is limited to (a bucket or container and an optional prefix) and who may use it. As stored, secrets are
 * encrypted ({@link CloudSecrets}); only the server reads them, and no API returns them.
 */
@JsonIgnoreProperties( ignoreUnknown = true )
@JsonInclude( JsonInclude.Include.NON_NULL )
public class CloudConnection {
  private String id;
  private String name;
  private String type;
  private Map<String, String> settings = new LinkedHashMap<>();
  private Map<String, String> secrets = new LinkedHashMap<>();
  private String bucket;
  private String prefix;
  private List<String> roles = new ArrayList<>();
  private List<String> users = new ArrayList<>();
  private String createdBy;
  private String created;
  private String changedBy;
  private String changed;
  /** CWBA-377: whether scheduled reports may write their output here (off unless an administrator allows it). */
  private boolean allowOutput;

  public CloudConnection() {
  }

  /** A copy (maps and lists copied too). */
  public CloudConnection copy() {
    CloudConnection c = new CloudConnection();
    c.id = id;
    c.name = name;
    c.type = type;
    c.settings = new LinkedHashMap<>( settings );
    c.secrets = new LinkedHashMap<>( secrets );
    c.bucket = bucket;
    c.prefix = prefix;
    c.roles = new ArrayList<>( roles );
    c.users = new ArrayList<>( users );
    c.createdBy = createdBy;
    c.created = created;
    c.changedBy = changedBy;
    c.changed = changed;
    c.allowOutput = allowOutput;
    return c;
  }

  public boolean isAllowOutput() {
    return allowOutput;
  }

  public void setAllowOutput( boolean allowOutput ) {
    this.allowOutput = allowOutput;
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

  /** {@code s3}, {@code azure} or {@code gcs}: the former store's types, read once by the upgrade (CWBA-392). */
  public String getType() {
    return type;
  }

  public void setType( String type ) {
    this.type = type;
  }

  public Map<String, String> getSettings() {
    return settings;
  }

  public void setSettings( Map<String, String> settings ) {
    this.settings = settings == null ? new LinkedHashMap<>() : new LinkedHashMap<>( settings );
  }

  public Map<String, String> getSecrets() {
    return secrets;
  }

  public void setSecrets( Map<String, String> secrets ) {
    this.secrets = secrets == null ? new LinkedHashMap<>() : new LinkedHashMap<>( secrets );
  }

  /** The bucket (S3, GCS) or container (Azure) the connection reads. */
  public String getBucket() {
    return bucket;
  }

  public void setBucket( String bucket ) {
    this.bucket = bucket;
  }

  /** A folder in the bucket the connection is limited to; null for the whole bucket. */
  public String getPrefix() {
    return prefix;
  }

  public void setPrefix( String prefix ) {
    this.prefix = prefix;
  }

  /** Roles whose members may use the connection (administrators always may). */
  public List<String> getRoles() {
    return roles;
  }

  public void setRoles( List<String> roles ) {
    this.roles = roles == null ? new ArrayList<>() : new ArrayList<>( roles );
  }

  /** Users who may use the connection. */
  public List<String> getUsers() {
    return users;
  }

  public void setUsers( List<String> users ) {
    this.users = users == null ? new ArrayList<>() : new ArrayList<>( users );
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
