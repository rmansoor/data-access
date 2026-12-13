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

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The kinds of cloud connection administrators can make (CWBA-367), the fields each takes and which of those are
 * secret. Each is read and written through its vendor's own SDK (CWBA-376, {@link CloudFiles.Sdk}), so every type is
 * always available. S3 has presets for S3-compatible stores: templates that fill the endpoint, region and path-style.
 */
public final class CloudTypes {
  private CloudTypes() {
  }

  /** One field of a connection type, as the console shows it. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class Field {
    public final String name;
    public final boolean secret;
    /** The authentication methods it belongs to (null: every one). */
    public final List<String> auth;
    /** Required for those methods. */
    public final boolean required;
    /** Allowed values, for a choice. */
    public final List<String> choices;

    Field( String name, boolean secret, List<String> auth, boolean required, List<String> choices ) {
      this.name = name;
      this.secret = secret;
      this.auth = auth;
      this.required = required;
      this.choices = choices;
    }

    public boolean appliesTo( String method ) {
      return auth == null || auth.contains( method );
    }
  }

  /**
   * An S3-compatible store (CWBA-376): its endpoint as a template ({region}, {account}... for the administrator to
   * fill in), the region to start with, and whether it needs path-style addresses.
   */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class Preset {
    public final String key;
    public final String label;
    public final String endpoint;
    public final String region;
    public final boolean pathStyle;
    /** What to fill in, for the console's hint. */
    public final String hint;

    Preset( String key, String label, String endpoint, String region, boolean pathStyle, String hint ) {
      this.key = key;
      this.label = label;
      this.endpoint = endpoint;
      this.region = region;
      this.pathStyle = pathStyle;
      this.hint = hint;
    }
  }

  /** A connection type: its key, its fields and, for S3, the S3-compatible presets. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class Type {
    public final String key;
    public final String label;
    /** Authentication methods; the first is the default. */
    public final List<String> auth;
    public final List<Field> fields;
    public final List<Preset> presets;

    Type( String key, String label, List<String> auth, List<Field> fields, List<Preset> presets ) {
      this.key = key;
      this.label = label;
      this.auth = auth;
      this.fields = fields;
      this.presets = presets;
    }

    public Optional<Field> field( String name ) {
      return fields.stream().filter( f -> f.name.equals( name ) ).findFirst();
    }

    /** The authentication method a connection uses (its "auth" setting, or the default). */
    public String method( CloudConnection c ) {
      String m = c.getSettings().get( "auth" );
      return m == null || m.isBlank() ? auth.get( 0 ) : m;
    }
  }

  private static Field setting( String name, List<String> auth, boolean required ) {
    return new Field( name, false, auth, required, null );
  }

  private static Field secret( String name, List<String> auth ) {
    return new Field( name, true, auth, true, null );
  }

  /** The S3-compatible stores offered as presets (their S3 APIs; endpoints as each vendor documents them). */
  public static final List<Preset> S3_PRESETS = List.of(
    new Preset( "minio", "MinIO", "http://{host}:9000", "us-east-1", true, "The MinIO server's address" ),
    new Preset( "wasabi", "Wasabi", "https://s3.{region}.wasabisys.com", "us-east-1", false, "Your bucket's region, such as us-east-1" ),
    new Preset( "r2", "Cloudflare R2", "https://{account}.r2.cloudflarestorage.com", "auto", true, "Your Cloudflare account ID" ),
    new Preset( "b2", "Backblaze B2", "https://s3.{region}.backblazeb2.com", "us-west-004", false, "Your bucket's region, such as us-west-004" ),
    new Preset( "ibm", "IBM Cloud Object Storage", "https://s3.{region}.cloud-object-storage.appdomain.cloud", "us-south", false,
      "Your bucket's region, such as us-south" ),
    new Preset( "oci", "Oracle OCI Object Storage", "https://{namespace}.compat.objectstorage.{region}.oraclecloud.com", "us-ashburn-1", true,
      "Your tenancy's Object Storage namespace and region" ) );

  public static final Type S3 = new Type( "s3", "Amazon S3 and S3-compatible", List.of( "keys", "iam" ), List.of(
    new Field( "auth", false, null, true, List.of( "keys", "iam" ) ),
    new Field( "preset", false, null, false, S3_PRESETS.stream().map( p -> p.key ).toList() ),
    setting( "accessKey", List.of( "keys" ), true ),
    secret( "secretKey", List.of( "keys" ) ),
    new Field( "sessionToken", true, List.of( "keys" ), false, null ),
    setting( "region", null, false ),
    setting( "endpoint", null, false ),
    new Field( "pathStyleAccess", false, null, false, List.of( "true", "false" ) ) ), S3_PRESETS );

  public static final Type AZURE = new Type( "azure", "Azure Blob Storage / Data Lake Gen2", List.of( "sharedKey", "sas", "servicePrincipal" ),
    List.of(
      new Field( "auth", false, null, true, List.of( "sharedKey", "sas", "servicePrincipal" ) ),
      setting( "accountName", null, true ),
      secret( "sharedKey", List.of( "sharedKey" ) ),
      secret( "sasToken", List.of( "sas" ) ),
      setting( "tenantId", List.of( "servicePrincipal" ), true ),
      setting( "clientId", List.of( "servicePrincipal" ), true ),
      secret( "clientSecret", List.of( "servicePrincipal" ) ),
      // a sovereign cloud, a private endpoint or Azurite; https://<account>.blob.core.windows.net when empty
      setting( "endpoint", null, false ) ), null );

  public static final Type GCS = new Type( "gcs", "Google Cloud Storage", List.of( "serviceAccount" ), List.of(
    secret( "serviceAccountKey", null ),
    // a private endpoint or an emulator; Google's when empty
    setting( "endpoint", null, false ) ), null );

  public static final List<Type> ALL = List.of( S3, AZURE, GCS );

  public static Optional<Type> of( String key ) {
    if ( key == null ) {
      return Optional.empty();
    }
    String k = key.trim().toLowerCase( Locale.ROOT );
    return ALL.stream().filter( t -> t.key.equals( k ) ).findFirst();
  }

  static String blankToNull( String s ) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}
