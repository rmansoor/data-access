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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The kinds of cloud connection administrators can make (CWBA-367), the fields each takes, which of those are secret,
 * and how they become the settings of PDI's own connection type (which reads the files). A type is offered only when
 * the server has PDI's plugin for it.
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

  /** A connection type: its key, PDI's connection type for it, and its fields. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class Type {
    public final String key;
    public final String label;
    public final String pdiType;
    /** Authentication methods; the first is the default. */
    public final List<String> auth;
    public final List<Field> fields;

    Type( String key, String label, String pdiType, List<String> auth, List<Field> fields ) {
      this.key = key;
      this.label = label;
      this.pdiType = pdiType;
      this.auth = auth;
      this.fields = fields;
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

  public static final Type S3 = new Type( "s3", "Amazon S3", "s3", List.of( "keys", "iam" ), List.of(
    new Field( "auth", false, null, true, List.of( "keys", "iam" ) ),
    setting( "accessKey", List.of( "keys" ), true ),
    secret( "secretKey", List.of( "keys" ) ),
    new Field( "sessionToken", true, List.of( "keys" ), false, null ),
    setting( "region", null, false ),
    setting( "endpoint", null, false ),
    new Field( "pathStyleAccess", false, null, false, List.of( "true", "false" ) ) ) );

  public static final Type AZURE = new Type( "azure", "Azure Blob / Data Lake", "abfss", List.of( "sharedKey", "sas", "servicePrincipal" ),
    List.of(
      new Field( "auth", false, null, true, List.of( "sharedKey", "sas", "servicePrincipal" ) ),
      setting( "accountName", null, true ),
      secret( "sharedKey", List.of( "sharedKey" ) ),
      secret( "sasToken", List.of( "sas" ) ),
      setting( "tenantId", List.of( "servicePrincipal" ), true ),
      setting( "clientId", List.of( "servicePrincipal" ), true ),
      secret( "clientSecret", List.of( "servicePrincipal" ) ) ) );

  public static final Type GCS = new Type( "gcs", "Google Cloud Storage", "gs", List.of( "serviceAccount" ), List.of(
    secret( "serviceAccountKey", null ) ) );

  public static final List<Type> ALL = List.of( S3, AZURE, GCS );

  public static Optional<Type> of( String key ) {
    if ( key == null ) {
      return Optional.empty();
    }
    String k = key.trim().toLowerCase( Locale.ROOT );
    return ALL.stream().filter( t -> t.key.equals( k ) ).findFirst();
  }

  /** The types whose PDI plugin is installed, given PDI's installed connection types. */
  public static List<Type> available( List<String> pdiTypes ) {
    List<Type> out = new ArrayList<>();
    for ( Type t : ALL ) {
      if ( pdiTypes.contains( t.pdiType ) ) {
        out.add( t );
      }
    }
    return out;
  }

  /**
   * PDI's settings for a connection, by PDI's property names, its secrets given in clear. Only the fields of the
   * connection's authentication method are passed on.
   */
  public static Map<String, Object> pdiSettings( Type t, CloudConnection c, Map<String, String> clearSecrets ) {
    String method = t.method( c );
    Map<String, Object> p = new LinkedHashMap<>();
    if ( t == S3 ) {
      String endpoint = blankToNull( c.getSettings().get( "endpoint" ) );
      p.put( "authType", "0" ); // keys; with none, the AWS SDK's default chain: the server's IAM role
      if ( "keys".equals( method ) ) {
        p.put( "accessKey", c.getSettings().get( "accessKey" ) );
        p.put( "secretKey", clearSecrets.get( "secretKey" ) );
        p.put( "sessionToken", blankToNull( clearSecrets.get( "sessionToken" ) ) );
      }
      p.put( "region", blankToNull( c.getSettings().get( "region" ) ) );
      p.put( "endpoint", endpoint );
      p.put( "connectionType", endpoint == null ? "0" : "1" );
      p.put( "pathStyleAccess", endpoint == null ? blankToNull( c.getSettings().get( "pathStyleAccess" ) )
        : Optional.ofNullable( blankToNull( c.getSettings().get( "pathStyleAccess" ) ) ).orElse( "true" ) );
      if ( endpoint != null ) {
        p.put( "signatureVersion", "AWSS3V4SignerType" );
      }
    } else if ( t == AZURE ) {
      p.put( "accountName", c.getSettings().get( "accountName" ) );
      switch ( method ) {
        case "sas":
          p.put( "authType", 2 );
          p.put( "sasToken", clearSecrets.get( "sasToken" ) );
          break;
        case "servicePrincipal":
          p.put( "authType", 1 );
          p.put( "tenantId", c.getSettings().get( "tenantId" ) );
          p.put( "clientId", c.getSettings().get( "clientId" ) );
          p.put( "clientSecret", clearSecrets.get( "clientSecret" ) );
          break;
        default:
          p.put( "authType", 0 );
          p.put( "sharedKey", clearSecrets.get( "sharedKey" ) );
      }
    } else if ( t == GCS ) {
      p.put( "serviceAccountKey", clearSecrets.get( "serviceAccountKey" ) );
    }
    return p;
  }

  private static String blankToNull( String s ) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}
