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

import io.github.rmansoor.vfs.VfsProvider;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a connection's requests go (CWBA-392), as text to compare: two connections with the same address talk to the
 * same servers. Secrets belong to an address, so when it changes {@link VfsConnectionAdmin} asks for them again.
 *
 * <p>Defaults are filled in as the providers do, so an endpoint left out and the same one written out are equal. What
 * counts, by type:
 * <ul>
 *   <li>{@code s3}: the endpoint, and with {@code pathStyleAccess=false} the bucket, which is then part of the host name.
 *       Without an endpoint the host is always Amazon's, whatever the region and bucket, so only Amazon's partition (the
 *       standard regions, China, ...) counts.</li>
 *   <li>{@code azure}: the endpoint, the storage account, and the tenant a service principal signs in to.</li>
 *   <li>{@code gcs}: the endpoint. The sign-in address is part of the key file, which is itself the secret.</li>
 *   <li>any other type: every setting but the authentication method, the preset and the region, until it is listed here.</li>
 * </ul>
 * A preset is only a label: it fills in the endpoint, which is what is compared.
 */
final class VfsAddress {
  /** A region is one part of a host name: no dots, slashes or other characters that end or change it. */
  static final String REGION_RULE = "[A-Za-z0-9-]{1,40}";
  /** Regions outside Amazon's standard partition, whose host names end differently (the SDK's own patterns). */
  private static final Pattern OTHER_PARTITION = Pattern.compile( "(cn|us-iso|us-isob|us-isof|eu-isoe|eusc-de)-\\w+-\\d+" );

  /** Where Amazon's host names end, in each partition (the SDK's own list). */
  private static final String AMAZON = "(?:amazonaws\\.com(?:\\.cn)?|amazonaws\\.eu|api\\.aws|api\\.amazonwebservices\\.(?:com\\.cn|eu)"
    + "|c2s\\.ic\\.gov|api\\.aws\\.ic\\.gov|sc2s\\.sgov\\.gov|api\\.aws\\.scloud|cloud\\.adc-e\\.uk|api\\.cloud-aws\\.adc-e\\.uk"
    + "|csp\\.hci\\.ic\\.gov|api\\.aws\\.hci\\.ic\\.gov)";
  private static final String REGION = "[a-z]{2,4}(?:-[a-z]+)+-\\d{1,2}";
  /**
   * An S3 host: anything (a bucket, an access point, a private endpoint's id), then S3's own name, then at most
   * {@code dualstack}, a region and {@code vpce}, then one of Amazon's domains. Other names under those domains (load
   * balancers, API gateways, instances) belong to Amazon's customers, so the domain alone isn't enough.
   */
  private static final Pattern S3_HOST = Pattern.compile( "(?:[a-z0-9-]+\\.)*(?:s3|s3-fips|s3-" + REGION
    + "|s3-accelerate|s3-accesspoint|s3-accesspoint-fips|s3-outposts|s3express(?:-fips)?-[a-z0-9]+-az\\d+)(?:\\.dualstack)?(?:\\." + REGION
    + ")?(?:\\.vpce)?\\." + AMAZON );

  private VfsAddress() {
  }

  /**
   * Why a connection that signs in as the server itself can't use its endpoint, or null when it can or when it signs in
   * with a secret of its own. The server's identity is the vendor's to check, so it goes to the vendor's own hosts, over
   * https; a private endpoint is one of those. A type that isn't listed here can't combine the two.
   */
  static String serverIdentityProblem( VfsProvider provider, Map<String, String> settings ) {
    String endpoint = settings.get( "endpoint" );
    String method = text( settings.get( "auth" ) ).isEmpty() ? provider.authMethods().get( 0 ) : text( settings.get( "auth" ) );
    if ( endpoint == null || endpoint.isBlank() || provider.fields().stream().anyMatch( f -> f.secret() && f.appliesTo( method ) ) ) {
      return null;
    }
    if ( "s3".equals( provider.type() ) ) {
      return ownHost( endpoint, S3_HOST ) ? null
        : "must be an Amazon S3 address over https when the connection signs in with this server's identity; another store needs access keys";
    }
    return "must be empty when the connection signs in with this server's identity";
  }

  private static boolean ownHost( String endpoint, Pattern hosts ) {
    try {
      URI u = URI.create( endpoint.trim() );
      return "https".equalsIgnoreCase( u.getScheme() ) && u.getHost() != null && u.getRawUserInfo() == null
        && hosts.matcher( u.getHost().toLowerCase( Locale.ROOT ) ).matches();
    } catch ( IllegalArgumentException notAnAddress ) {
      return false;
    }
  }

  static String of( String type, Map<String, String> settings, String container ) {
    String endpoint = settings.get( "endpoint" );
    boolean hasEndpoint = endpoint != null && !endpoint.isBlank();
    switch ( type == null ? "" : type ) {
      case "s3":
        if ( !hasEndpoint ) {
          Matcher m = OTHER_PARTITION.matcher( text( settings.get( "region" ) ) );
          return "amazon " + ( m.matches() ? m.group( 1 ) : "standard" );
        }
        return canonical( endpoint ) + ( "false".equals( text( settings.get( "pathStyleAccess" ) ) ) ? " bucket=" + text( container ) : "" );
      case "azure":
        String account = text( settings.get( "accountName" ) );
        return canonical( hasEndpoint ? endpoint : "https://" + account + ".blob.core.windows.net" ) + " account=" + account
          + " tenant=" + text( settings.get( "tenantId" ) );
      case "gcs":
        return canonical( hasEndpoint ? endpoint : "https://storage.googleapis.com" );
      default:
        Map<String, String> all = new TreeMap<>( settings );
        all.keySet().removeAll( java.util.Set.of( "auth", "preset", "region" ) );
        return type + " " + all;
    }
  }

  /** Scheme, host, port and path, with the default port filled in and upper case and a trailing slash evened out. */
  private static String canonical( String endpoint ) {
    String e = endpoint.trim();
    try {
      URI u = URI.create( e );
      if ( u.getScheme() == null || u.getHost() == null ) {
        return e;
      }
      String scheme = u.getScheme().toLowerCase( Locale.ROOT );
      int port = u.getPort() >= 0 ? u.getPort() : "https".equals( scheme ) ? 443 : 80;
      String path = u.getRawPath() == null ? "" : u.getRawPath().replaceAll( "/+$", "" );
      return scheme + "://" + u.getHost().toLowerCase( Locale.ROOT ) + ":" + port + path
        + ( u.getRawQuery() == null ? "" : "?" + u.getRawQuery() );
    } catch ( IllegalArgumentException notAnAddress ) {
      return e;
    }
  }

  private static String text( String s ) {
    return s == null ? "" : s.trim();
  }
}
