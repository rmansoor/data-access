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

  private VfsAddress() {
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
