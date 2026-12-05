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

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.dataaccess.dataset.DatasetPaths;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * Named API connections (CWBA-77): a base URL and the headers that authenticate to it, kept by administrators. A
 * dataset reading a REST endpoint names the connection and gives only a path under its base URL, so authors can't send
 * the server's requests elsewhere, and secrets are never in a definition or an export.
 */
public final class ApiConnections {

  private ApiConnections() {
  }

  /** One connection, with its secrets (only the server reads these). */
  @JsonIgnoreProperties( ignoreUnknown = true )
  @JsonPropertyOrder( { "name", "baseUrl", "headers" } )
  public static final class ApiConnection {
    private String name;
    private String baseUrl;
    private Map<String, String> headers = new LinkedHashMap<>();

    public ApiConnection() {
    }

    public ApiConnection( String name, String baseUrl, Map<String, String> headers ) {
      this.name = name;
      this.baseUrl = baseUrl;
      this.headers = headers == null ? new LinkedHashMap<>() : new LinkedHashMap<>( headers );
    }

    public String getName() {
      return name;
    }

    public void setName( String name ) {
      this.name = name;
    }

    public String getBaseUrl() {
      return baseUrl;
    }

    public void setBaseUrl( String baseUrl ) {
      this.baseUrl = baseUrl;
    }

    public Map<String, String> getHeaders() {
      return headers;
    }

    public void setHeaders( Map<String, String> headers ) {
      this.headers = headers == null ? new LinkedHashMap<>() : new LinkedHashMap<>( headers );
    }
  }

  /** A connection as an API shows it: header names, never their values. */
  @JsonInclude( JsonInclude.Include.NON_EMPTY )
  @JsonPropertyOrder( { "name", "baseUrl", "headers" } )
  public static final class View {
    private final ApiConnection c;

    public View( ApiConnection c ) {
      this.c = c;
    }

    public String getName() {
      return c.getName();
    }

    public String getBaseUrl() {
      return c.getBaseUrl();
    }

    public List<String> getHeaders() {
      return new ArrayList<>( c.getHeaders().keySet() );
    }
  }

  /** Where the connections are kept. */
  public interface Store {
    List<ApiConnection> get();

    void set( List<ApiConnection> connections );
  }

  public static final class InMemory implements Store {
    private List<ApiConnection> connections = new ArrayList<>();

    @Override
    public synchronized List<ApiConnection> get() {
      return MAPPER.convertValue( connections, LIST );
    }

    @Override
    public synchronized void set( List<ApiConnection> connections ) {
      this.connections = MAPPER.convertValue( connections, LIST );
    }
  }

  /** In the repository at {@code /etc/datasets/api-connections.json} (administrators and the system only), as the system. */
  /**
   * In {@code /etc/datasets/secure/api-connections.json}: administrator-only, checked before use, header values
   * encrypted (see {@link SecureFiles}). One saved at the old path, {@code /etc/datasets/api-connections.json}, is read
   * until the next save moves it.
   */
  public static final class InRepository implements Store {
    static final String NAME = "api-connections.json";
    static final String LEGACY_PATH = DatasetPaths.ROOT + "/" + NAME;
    private final Supplier<IUnifiedRepository> repository;

    public InRepository() {
      this( () -> PentahoSystem.get( IUnifiedRepository.class ) );
    }

    public InRepository( Supplier<IUnifiedRepository> repository ) {
      this.repository = repository;
    }

    @Override
    public List<ApiConnection> get() {
      return asSystem( () -> {
        String json;
        try {
          json = SecureFiles.read( repository.get(), NAME, LEGACY_PATH );
        } catch ( IllegalStateException untrusted ) {
          return new ArrayList<>(); // none used until an administrator saves them again
        }
        if ( json == null ) {
          return new ArrayList<>();
        }
        List<ApiConnection> list = MAPPER.readValue( json, LIST );
        list.forEach( c -> c.getHeaders().replaceAll( ( k, v ) -> SecureFiles.unseal( v ) ) );
        return list;
      } );
    }

    @Override
    public void set( List<ApiConnection> connections ) {
      asSystem( () -> {
        List<ApiConnection> stored = new ArrayList<>();
        for ( ApiConnection c : connections ) {
          Map<String, String> sealed = new LinkedHashMap<>();
          c.getHeaders().forEach( ( k, v ) -> sealed.put( k, SecureFiles.seal( v ) ) );
          stored.add( new ApiConnection( c.getName(), c.getBaseUrl(), sealed ) );
        }
        SecureFiles.write( repository.get(), NAME, MAPPER.writeValueAsBytes( stored ), "Change the datasets' API connections", LEGACY_PATH );
        return null;
      } );
    }

    private static <T> T asSystem( Callable<T> work ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( work );
      } catch ( RuntimeException e ) {
        throw e;
      } catch ( Exception e ) {
        throw new IllegalStateException( "The API connections could not be read or written", e );
      }
    }
  }

  /** What a GET answered: a file name for it (from its content type), and its body. */
  public static final class Fetched {
    public final String name;
    public final byte[] body;

    Fetched( String name, byte[] body ) {
      this.name = name;
      this.body = body;
    }
  }

  /** The URL {@code path} names under the connection: on the base URL's host, scheme and port, below its path. */
  public static URI resolve( ApiConnection c, String path ) throws IOException {
    URI base = URI.create( c.getBaseUrl().trim().replaceAll( "/+$", "" ) + "/" );
    if ( !"http".equalsIgnoreCase( base.getScheme() ) && !"https".equalsIgnoreCase( base.getScheme() ) ) {
      throw new IOException( "The API connection " + c.getName() + " isn't an http(s) address" );
    }
    String p = path.trim().replaceAll( "^/+", "" );
    URI u = base.resolve( p );
    if ( !base.getScheme().equalsIgnoreCase( u.getScheme() ) || !base.getAuthority().equalsIgnoreCase( u.getAuthority() )
      || !u.getPath().startsWith( base.getPath() ) || u.getPath().contains( "/../" ) ) {
      throw new IOException( "\"" + path + "\" leaves the API connection " + c.getName() );
    }
    return u;
  }

  /** GETs {@code path} under the connection, at most {@code maxBytes}; redirects aren't followed. */
  public static Fetched get( ApiConnection c, String path, long maxBytes ) throws IOException {
    URI u = resolve( c, path );
    HttpRequest.Builder req = HttpRequest.newBuilder( u ).timeout( Duration.ofSeconds( 120 ) ).GET();
    c.getHeaders().forEach( req::header );
    HttpClient http = HttpClient.newBuilder().connectTimeout( Duration.ofSeconds( 15 ) ).followRedirects( HttpClient.Redirect.NEVER ).build();
    HttpResponse<InputStream> res;
    try {
      res = http.send( req.build(), HttpResponse.BodyHandlers.ofInputStream() );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "Interrupted", e );
    }
    try ( InputStream in = res.body() ) {
      if ( res.statusCode() / 100 != 2 ) {
        throw new IOException( c.getName() + " answered " + res.statusCode() + " for " + u.getPath() );
      }
      byte[] body = in.readNBytes( (int) Math.min( Integer.MAX_VALUE - 8, maxBytes + 1 ) );
      if ( body.length > maxBytes ) {
        throw new IOException( "The answer is larger than " + maxBytes + " bytes" );
      }
      String type = res.headers().firstValue( "Content-Type" ).orElse( "" ).toLowerCase( Locale.ROOT );
      String last = u.getPath().substring( u.getPath().lastIndexOf( '/' ) + 1 );
      String stem = last.isEmpty() ? c.getName() : last.replaceAll( "\\.[A-Za-z0-9]+$", "" );
      String ext = type.contains( "csv" ) ? ".csv" : type.contains( "json" ) ? ".json"
        : last.matches( ".*\\.(csv|json|xlsx|parquet)$" ) ? last.substring( last.lastIndexOf( '.' ) ) : ".json";
      return new Fetched( stem + ext, body );
    }
  }

  static final ObjectMapper MAPPER = new ObjectMapper();
  static final TypeReference<List<ApiConnection>> LIST = new TypeReference<>() {
  };
}
