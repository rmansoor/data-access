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
package org.pentaho.platform.dataaccess.dataset.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.source.RemoteFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnection;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudConnections;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudPaths;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudTypes;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Cloud storage connections administrators make in the console (CWBA-367), and who may use them. Administrators
 * (Administer Security) create, change, test, share and delete them; anyone else sees only those shared with them, by
 * name and type. Secrets are write-only: stored encrypted, never returned, and kept when an edit leaves them out.
 * Every use is checked here: listing, browsing, fetching and scheduled reloads.
 */
public class CloudConnectionsService {

  /** Audit lines: who changed which connection, how; never a secret's value. */
  private static final Log AUDIT = LogFactory.getLog( "org.pentaho.platform.dataaccess.dataset.audit.CloudConnections" );
  private static final Log LOG = LogFactory.getLog( CloudConnectionsService.class );
  static final String NAME_RULE = "[A-Za-z0-9][A-Za-z0-9 _.-]{0,63}";
  static final int MAX_SHARES = 200;

  private final DatasetPermissions permissions;
  private final Supplier<String> currentUser;
  private final CloudConnections.Store store;
  private final CloudSecrets secrets;
  private final CloudFiles files;
  private final Supplier<List<String>> pdiConnectionNames;
  private final Function<String, List<String>> rolesOf;
  private final String adminRole;
  private final Supplier<List<StoredDataset>> datasets;

  public CloudConnectionsService( DatasetPermissions permissions, Supplier<String> currentUser, CloudConnections.Store store,
                                  CloudSecrets secrets, CloudFiles files, Supplier<List<String>> pdiConnectionNames,
                                  Function<String, List<String>> rolesOf, String adminRole, Supplier<List<StoredDataset>> datasets ) {
    this.permissions = permissions;
    this.currentUser = currentUser;
    this.store = store;
    this.secrets = secrets;
    this.files = files;
    this.pdiConnectionNames = pdiConnectionNames;
    this.rolesOf = rolesOf;
    this.adminRole = adminRole;
    this.datasets = datasets;
  }

  private Supplier<List<String>> allRoles = List::of;
  private Supplier<List<String>> allUsers = List::of;

  /** CWBA-376: the platform's roles and users, for the "Shared with" lists and for warning about unknown names. */
  public CloudConnectionsService withPrincipals( Supplier<List<String>> roles, Supplier<List<String>> users ) {
    this.allRoles = roles;
    this.allUsers = users;
    return this;
  }

  /** Roles or users matching a search, for the "Shared with" lists: at most {@code limit}, and whether there are more. */
  public static final class Principals {
    public final List<String> names;
    public final boolean more;

    Principals( List<String> names, boolean more ) {
      this.names = names;
      this.more = more;
    }
  }

  /** CWBA-376: the platform's roles or users whose names contain {@code q} (ignoring case), searched on the server. */
  public Principals principals( String kind, String q, Integer limit ) {
    requireAdmin( "share cloud connections" );
    boolean users = "users".equals( kind );
    if ( !users && !"roles".equals( kind ) ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "kind", "kind is roles or users", null, null );
    }
    int max = limit == null ? 50 : Math.max( 1, Math.min( 100, limit ) );
    String needle = q == null ? "" : q.trim().toLowerCase( Locale.ROOT );
    List<String> all;
    try {
      all = ( users ? allUsers : allRoles ).get();
    } catch ( RuntimeException e ) {
      LOG.warn( "The platform's " + kind + " couldn't be listed", e );
      all = List.of();
    }
    List<String> found = all.stream().filter( n -> n != null && n.toLowerCase( Locale.ROOT ).contains( needle ) )
      .sorted( String.CASE_INSENSITIVE_ORDER ).distinct().limit( max + 1L ).collect( Collectors.toList() );
    boolean more = found.size() > max;
    return new Principals( more ? found.subList( 0, max ) : found, more );
  }

  /**
   * Names the connection is shared with that the platform doesn't list. They are kept: LDAP, AD and SSO users and
   * groups often appear only once they sign in. Nothing is said when the platform can't list them.
   */
  List<String> unknownShares( CloudConnection c ) {
    List<String> out = new ArrayList<>();
    try {
      List<String> roles = allRoles.get();
      if ( !roles.isEmpty() ) {
        c.getRoles().stream().filter( r -> !roles.contains( r ) )
          .forEach( r -> out.add( "The role \"" + r + "\" isn't known on this server; it applies once a user with it signs in" ) );
      }
      List<String> users = allUsers.get();
      if ( !users.isEmpty() ) {
        c.getUsers().stream().filter( u -> !users.contains( u ) )
          .forEach( u -> out.add( "The user \"" + u + "\" isn't known on this server; it applies once they sign in" ) );
      }
    } catch ( RuntimeException e ) {
      LOG.warn( "The platform's roles and users couldn't be listed", e );
    }
    return out.isEmpty() ? null : out;
  }

  // ------------------------------------------------------------------------------------------------
  // What callers send and see

  /** A connection as an administrator sends it. A secret left out, or null, keeps the saved value; "" removes it. */
  @JsonIgnoreProperties( ignoreUnknown = true )
  public static class Request {
    public String name;
    public String type;
    public Map<String, String> settings = new LinkedHashMap<>();
    public Map<String, String> secrets = new LinkedHashMap<>();
    public String bucket;
    public String prefix;
    public List<String> roles = new ArrayList<>();
    public List<String> users = new ArrayList<>();
    /** CWBA-377: allow scheduled output; null keeps the saved choice. */
    public Boolean allowOutput;
  }

  /** A connection as administrators see it: everything but secrets, which show only whether one is saved. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class AdminView {
    public final String id;
    public final String name;
    public final String type;
    public final Map<String, String> settings;
    /** Each secret field of the type, and whether a value is saved. */
    public final Map<String, Boolean> secrets;
    public final String bucket;
    public final String prefix;
    public final List<String> roles;
    public final List<String> users;
    public final String createdBy;
    public final String created;
    public final String changedBy;
    public final String changed;
    /** CWBA-377: whether scheduled reports may write their output here. */
    public final boolean allowOutput;
    /** CWBA-376: after a save, names shared with that this server doesn't list (kept; see unknownShares). */
    public List<String> warnings;

    AdminView( CloudConnection c ) {
      id = c.getId();
      name = c.getName();
      type = c.getType();
      settings = new LinkedHashMap<>( c.getSettings() );
      secrets = new LinkedHashMap<>();
      CloudTypes.of( c.getType() ).ifPresent( t -> t.fields.stream().filter( f -> f.secret )
        .forEach( f -> secrets.put( f.name, c.getSecrets().get( f.name ) != null && !c.getSecrets().get( f.name ).isEmpty() ) ) );
      bucket = c.getBucket();
      prefix = c.getPrefix();
      roles = List.copyOf( c.getRoles() );
      users = List.copyOf( c.getUsers() );
      createdBy = c.getCreatedBy();
      created = c.getCreated();
      changedBy = c.getChangedBy();
      changed = c.getChanged();
      allowOutput = c.isAllowOutput();
    }
  }

  /** A dataset that reads from a connection: what deleting or renaming it would break. */
  public static final class Use {
    public final String id;
    public final String name;
    public final String owner;

    Use( String id, String name, String owner ) {
      this.id = id;
      this.name = name;
      this.owner = owner;
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Administrators

  private void requireAdmin( String what ) {
    if ( !permissions.canAdminister() ) {
      throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may " + what );
    }
  }

  /** The connection types this server can make: every provider, each through its own SDK (CWBA-376). */
  public List<CloudTypes.Type> types() {
    requireAdmin( "manage cloud connections" );
    return CloudTypes.ALL;
  }

  public List<AdminView> list() {
    requireAdmin( "see the cloud connections" );
    return store.get().stream().sorted( ( a, b ) -> a.getName().compareToIgnoreCase( b.getName() ) ).map( AdminView::new )
      .collect( Collectors.toList() );
  }

  public AdminView get( String id ) {
    requireAdmin( "see the cloud connections" );
    return new AdminView( find( id ) );
  }

  public synchronized AdminView create( Request r ) {
    requireAdmin( "create cloud connections" );
    List<CloudConnection> all = store.get();
    CloudConnection c = new CloudConnection();
    c.setId( UUID.randomUUID().toString() );
    apply( c, r, all, true );
    String now = Instant.now().toString();
    c.setCreatedBy( currentUser.get() );
    c.setCreated( now );
    c.setChangedBy( currentUser.get() );
    c.setChanged( now );
    all.add( c );
    store.set( all );
    audit( "create", c, "type=" + c.getType() + " root=" + root( c ) + shares( c ) );
    AdminView v = new AdminView( c );
    v.warnings = unknownShares( c );
    return v;
  }

  /** Changes a connection; a rename is refused while datasets read from it (they name it). */
  public synchronized AdminView update( String id, Request r ) {
    requireAdmin( "change cloud connections" );
    List<CloudConnection> all = store.get();
    CloudConnection current = all.stream().filter( x -> x.getId().equals( id ) ).findFirst()
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No cloud connection " + id ) );
    CloudConnection before = current.copy();
    apply( current, r, all, false );
    if ( !before.getName().equals( current.getName() ) ) {
      List<Use> used = usage( before.getName() );
      if ( !used.isEmpty() ) {
        throw inUse( "renamed", before.getName(), used );
      }
    }
    current.setChangedBy( currentUser.get() );
    current.setChanged( Instant.now().toString() );
    store.set( all );
    audit( "change", current, changes( before, current ) );
    AdminView v = new AdminView( current );
    v.warnings = unknownShares( current );
    return v;
  }

  /** Deletes a connection; while datasets read from it, only with {@code confirm} (they then fail to fetch). */
  public synchronized void delete( String id, boolean confirm ) {
    requireAdmin( "delete cloud connections" );
    List<CloudConnection> all = store.get();
    CloudConnection c = all.stream().filter( x -> x.getId().equals( id ) ).findFirst()
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No cloud connection " + id ) );
    List<Use> used = usage( c.getName() );
    if ( !used.isEmpty() && !confirm ) {
      throw inUse( "deleted", c.getName(), used );
    }
    all.remove( c );
    store.set( all );
    audit( "delete", c, used.isEmpty() ? "" : "datasets=" + used.stream().map( u -> u.id ).collect( Collectors.joining( "," ) ) );
  }

  /** The datasets that read from the named connection. */
  public List<Use> usage( String name ) {
    requireAdmin( "see which datasets use a cloud connection" );
    List<Use> out = new ArrayList<>();
    for ( StoredDataset s : datasets.get() ) {
      DatasetDefinition d = s.getDefinition();
      DatasetDefinition.RemoteSource r = d == null || d.getSource() == null || d.getSource().getFile() == null ? null
        : d.getSource().getFile().getRemote();
      if ( r != null && name.equals( r.getConnection() ) ) {
        out.add( new Use( d.getId(), d.getName(), d.getOwner() ) );
      }
    }
    return out;
  }

  /**
   * Tests a connection as sent (with {@code id}, the saved one's secrets fill those left out) by listing its root.
   * Nothing is saved. Answers null when it works, otherwise why not, with no secret in it.
   */
  public String test( String id, Request r ) {
    requireAdmin( "test cloud connections" );
    List<CloudConnection> all = store.get();
    CloudConnection c = id == null ? new CloudConnection() : all.stream().filter( x -> x.getId().equals( id ) ).findFirst()
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No cloud connection " + id ) ).copy();
    if ( c.getId() == null ) {
      c.setId( "test-" + UUID.randomUUID() );
    }
    if ( r != null ) {
      List<CloudConnection> others = new ArrayList<>( all );
      others.removeIf( x -> x.getId().equals( id ) );
      apply( c, r, others, id == null );
    }
    c.setChanged( "test " + UUID.randomUUID() ); // never a file system PDI cached for another version
    CloudFiles.Opened opened = opened( c );
    String result;
    try {
      files.test( opened );
      result = null;
    } catch ( IOException | RuntimeException e ) {
      result = reason( e, opened );
    }
    audit( "test", c, result == null ? "ok" : "failed" );
    return result;
  }

  private DatasetApiException inUse( String what, String name, List<Use> used ) {
    List<DatasetProblem> problems = used.stream().map( u -> new DatasetProblem( "datasets." + u.id, u.name + " (" + u.owner + ")" ) )
      .collect( Collectors.toList() );
    return new DatasetApiException( Code.IN_USE, "", used.size() + " dataset" + ( used.size() == 1 ? " reads" : "s read" ) + " from "
      + name + "; it can't be " + what + ( "deleted".equals( what ) ? " without confirming (they will fail to fetch)" : " while they do" ),
      problems, null );
  }

  /** Copies a request onto a connection, checking it; secrets are encrypted here, kept when left out. */
  private void apply( CloudConnection c, Request r, List<CloudConnection> all, boolean creating ) {
    if ( r == null ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Send the connection as JSON" );
    }
    String name = r.name == null ? c.getName() : r.name.trim();
    if ( name == null || !name.matches( NAME_RULE ) ) {
      throw invalid( "name", "is letters, digits, spaces, _ . or - (at most 64), starting with a letter or digit" );
    }
    for ( CloudConnection o : all ) {
      if ( o != c && !o.getId().equals( c.getId() ) && o.getName().equalsIgnoreCase( name ) ) {
        throw invalid( "name", "is already another cloud connection's" );
      }
    }
    if ( pdiConnectionNames.get().stream().anyMatch( n -> n.equalsIgnoreCase( name ) ) ) {
      throw invalid( "name", "is already a PDI file connection's" );
    }
    String typeKey = r.type == null ? c.getType() : r.type.trim().toLowerCase( Locale.ROOT );
    CloudTypes.Type t = CloudTypes.of( typeKey ).orElseThrow( () -> invalid( "type", "must be one of s3, azure or gcs" ) );
    boolean typeChanged = c.getType() != null && !t.key.equals( c.getType() );

    Map<String, String> settings = new LinkedHashMap<>( typeChanged ? Map.of() : c.getSettings() );
    if ( r.settings != null ) {
      for ( Map.Entry<String, String> e : r.settings.entrySet() ) {
        CloudTypes.Field f = t.field( e.getKey() ).filter( x -> !x.secret )
          .orElseThrow( () -> invalid( "settings." + e.getKey(), "isn't a setting of a " + t.label + " connection" ) );
        String v = e.getValue() == null ? null : e.getValue().trim();
        if ( v == null || v.isEmpty() ) {
          settings.remove( f.name );
        } else {
          if ( f.choices != null && !f.choices.contains( v ) ) {
            throw invalid( "settings." + f.name, "must be one of " + String.join( ", ", f.choices ) );
          }
          if ( v.length() > 2048 ) {
            throw invalid( "settings." + f.name, "is too long" );
          }
          settings.put( f.name, v );
        }
      }
    }
    String method = settings.getOrDefault( "auth", t.auth.get( 0 ) );
    if ( !t.auth.contains( method ) ) {
      throw invalid( "settings.auth", "must be one of " + String.join( ", ", t.auth ) );
    }
    String endpoint = settings.get( "endpoint" );
    if ( endpoint != null ) {
      try {
        URI u = URI.create( endpoint );
        if ( !( "https".equalsIgnoreCase( u.getScheme() ) || "http".equalsIgnoreCase( u.getScheme() ) ) || u.getHost() == null
          || u.getUserInfo() != null ) {
          throw new IllegalArgumentException();
        }
      } catch ( IllegalArgumentException e ) {
        throw invalid( "settings.endpoint", "must be an http(s) address such as https://s3.example.com, without a user name" );
      }
    }

    Map<String, String> stored = new LinkedHashMap<>( typeChanged ? Map.of() : c.getSecrets() );
    if ( r.secrets != null ) {
      for ( Map.Entry<String, String> e : r.secrets.entrySet() ) {
        CloudTypes.Field f = t.field( e.getKey() ).filter( x -> x.secret )
          .orElseThrow( () -> invalid( "secrets." + e.getKey(), "isn't a secret of a " + t.label + " connection" ) );
        if ( e.getValue() == null ) {
          continue; // left as saved
        }
        if ( e.getValue().isEmpty() ) {
          stored.remove( f.name );
        } else {
          if ( e.getValue().length() > 65536 ) {
            throw invalid( "secrets." + f.name, "is too long" );
          }
          stored.put( f.name, secrets.seal( e.getValue(), context( c, f.name ) ) );
        }
      }
    }
    // Only the chosen method's fields are kept: a secret of another method isn't stored to no purpose.
    settings.keySet().removeIf( k -> t.field( k ).map( f -> !f.appliesTo( method ) ).orElse( true ) );
    stored.keySet().removeIf( k -> t.field( k ).map( f -> !f.appliesTo( method ) ).orElse( true ) );
    for ( CloudTypes.Field f : t.fields ) {
      if ( f.required && f.appliesTo( method ) && !"auth".equals( f.name ) ) {
        String v = f.secret ? stored.get( f.name ) : settings.get( f.name );
        if ( v == null || v.isEmpty() ) {
          throw invalid( ( f.secret ? "secrets." : "settings." ) + f.name, "is required" );
        }
      }
    }

    String bucket = r.bucket == null ? c.getBucket() : r.bucket.trim();
    String bucketProblem = CloudPaths.nameProblem( bucket );
    if ( bucketProblem != null ) {
      throw invalid( "bucket", bucketProblem );
    }
    String prefix = r.prefix == null ? c.getPrefix() : r.prefix.trim();
    if ( prefix != null ) {
      prefix = prefix.replaceAll( "^/+", "" );
      String p = CloudPaths.problem( prefix );
      if ( p != null ) {
        throw invalid( "prefix", p );
      }
      prefix = CloudPaths.clean( prefix );
      if ( prefix.isEmpty() ) {
        prefix = null;
      }
    }

    List<String> roles = r.roles == null ? c.getRoles() : cleanNames( r.roles, "roles" );
    List<String> users = r.users == null ? c.getUsers() : cleanNames( r.users, "users" );

    c.setName( name );
    c.setType( t.key );
    c.setSettings( settings );
    c.setSecrets( stored );
    c.setBucket( bucket );
    c.setPrefix( prefix );
    c.setRoles( roles );
    c.setUsers( users );
    if ( r.allowOutput != null ) {
      c.setAllowOutput( r.allowOutput );
    }
  }

  private static List<String> cleanNames( List<String> names, String path ) {
    LinkedHashSet<String> out = new LinkedHashSet<>();
    for ( String n : names ) {
      if ( n != null && !n.isBlank() ) {
        String v = n.trim();
        if ( v.length() > 255 || v.chars().anyMatch( ch -> ch < 0x20 ) ) {
          throw invalid( path, "has a name that isn't valid" );
        }
        out.add( v );
      }
    }
    if ( out.size() > MAX_SHARES ) {
      throw invalid( path, "has more than " + MAX_SHARES + " entries" );
    }
    return new ArrayList<>( out );
  }

  private static DatasetApiException invalid( String path, String message ) {
    return new DatasetApiException( Code.VALIDATION_FAILED, path, "The cloud connection's " + path + " " + message,
      List.of( new DatasetProblem( path, message ) ), null );
  }

  private CloudConnection find( String id ) {
    return store.byId( id ).orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No cloud connection " + id ) );
  }

  // ------------------------------------------------------------------------------------------------
  // Using connections

  /** Whether the named connection is one of these (rather than one of PDI's). */
  public boolean isCloud( String name ) {
    return name != null && store.named( name ).isPresent();
  }

  /** Whether a user with these roles may use the connection: administrators, its users, members of its roles. */
  boolean mayUse( CloudConnection c, String user, List<String> roles, boolean admin ) {
    return admin || user != null && c.getUsers().contains( user ) || roles != null && roles.stream().anyMatch( c.getRoles()::contains );
  }

  private boolean callerMayUse( CloudConnection c ) {
    return mayUse( c, currentUser.get(), permissions.viewer().getRoles(), permissions.canAdminister() );
  }

  /** The connections the caller may use, by name and type only. */
  public List<RemoteFiles.Connection> usable() {
    return store.get().stream().filter( this::callerMayUse ).sorted( ( a, b ) -> a.getName().compareToIgnoreCase( b.getName() ) )
      .map( c -> new RemoteFiles.Connection( c.getName(), c.getType() ) ).collect( Collectors.toList() );
  }

  /**
   * The named connection, ready to read, when the caller may use it and, for a dataset ({@code owner} not null), when
   * its owner still may too: a dataset whose owner lost access fails rather than reading as someone else.
   */
  CloudFiles.Opened openFor( String name, String owner, String datasetName ) {
    CloudConnection c = store.named( name ).orElseThrow( () -> new DatasetApiException( Code.FORBIDDEN, "source.file.remote.connection",
      "There is no cloud connection named \"" + name + "\" any more; an administrator may have deleted it", null, null ) );
    if ( !callerMayUse( c ) ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.connection", "The cloud connection \"" + name
        + "\" isn't shared with you; an administrator shares it (Administration › Cloud connections)", null, null );
    }
    String caller = currentUser.get();
    if ( owner != null && !owner.isBlank() && !owner.equals( caller ) ) {
      List<String> ownerRoles;
      try {
        ownerRoles = rolesOf.apply( owner );
      } catch ( RuntimeException e ) {
        LOG.warn( "The roles of " + owner + " couldn't be read", e );
        ownerRoles = List.of();
      }
      boolean ownerAdmin = ownerRoles != null && ownerRoles.contains( adminRole );
      if ( !mayUse( c, owner, ownerRoles, ownerAdmin ) ) {
        throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.connection", "The dataset "
          + ( datasetName == null ? "" : "\"" + datasetName + "\" " ) + "can't be fetched: its owner, " + owner
          + ", may no longer use the cloud connection \"" + name + "\". An administrator can share it with them again, or give the "
          + "dataset to someone who may use it", null, null );
      }
    }
    return opened( c );
  }

  private CloudFiles.Opened opened( CloudConnection c ) {
    Map<String, String> clear = new LinkedHashMap<>();
    for ( Map.Entry<String, String> e : c.getSecrets().entrySet() ) {
      try {
        clear.put( e.getKey(), secrets.unseal( e.getValue(), context( c, e.getKey() ) ) );
      } catch ( CloudSecrets.Unreadable u ) {
        throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote.connection", "The cloud connection \"" + c.getName()
          + "\" can't be used: " + u.getMessage() + " (Administration › Cloud connections)", null, null );
      }
    }
    return new CloudFiles.Opened( c, clear );
  }

  /** Lists files under the root, after the access and path checks. */
  public List<RemoteFiles.Found> list( String name, String folder, String pattern, String owner, String datasetName ) {
    CloudFiles.Opened c = openFor( name, owner, datasetName );
    requireSafeFolder( folder );
    try {
      return files.list( c, folder == null ? "" : folder, pattern );
    } catch ( IOException | RuntimeException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", "The folder couldn't be read: " + reason( e, c ), null, null );
    }
  }

  public List<String> folders( String name, String folder ) {
    CloudFiles.Opened c = openFor( name, null, null );
    requireSafeFolder( folder );
    try {
      return files.folders( c, folder == null ? "" : folder );
    } catch ( IOException | RuntimeException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "source.file.remote", "The folder couldn't be read: " + reason( e, c ), null, null );
    }
  }

  public InputStream open( String name, String folder, String file, String owner, String datasetName ) throws IOException {
    CloudFiles.Opened c = openFor( name, owner, datasetName );
    requireSafeFolder( folder );
    try {
      return files.open( c, folder == null ? "" : folder, file );
    } catch ( IOException | RuntimeException e ) {
      throw new IOException( reason( e, c ) );
    }
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-377: scheduled output to a cloud connection

  /** Why output can't go to a folder of a connection for a user (the platform's ICloudOutputTarget.Check names). */
  public enum OutputCheck { OK, NO_CONNECTION, OUTPUT_NOT_ALLOWED, NOT_SHARED, BAD_PATH }

  /** A connection a user may send scheduled output to: what the schedule dialog shows (never a secret). */
  public static final class OutputTarget {
    public final String id;
    public final String name;
    public final String type;
    public final String bucket;
    public final String prefix;

    OutputTarget( CloudConnection c ) {
      id = c.getId();
      name = c.getName();
      type = c.getType();
      bucket = c.getBucket();
      prefix = c.getPrefix();
    }
  }

  private static final Log OUTPUT_AUDIT = LogFactory.getLog( "org.pentaho.platform.dataaccess.dataset.audit.CloudOutput" );

  /** The connections {@code owner} (the caller unless an administrator asks for someone else) may send output to. */
  public List<OutputTarget> outputTargets( String owner ) {
    String who = ownerFor( owner );
    List<String> roles = rolesOfUser( who );
    boolean admin = roles.contains( adminRole );
    return store.get().stream().filter( c -> c.isAllowOutput() && mayUse( c, who, roles, admin ) )
      .sorted( ( a, b ) -> a.getName().compareToIgnoreCase( b.getName() ) ).map( OutputTarget::new ).collect( Collectors.toList() );
  }

  /** The subfolders of a folder of an output target, for the schedule dialog; the same rights as {@link #outputTargets}. */
  public List<String> outputFolders( String id, String folder, String owner ) {
    String who = ownerFor( owner );
    String f = folder == null ? "" : folder;
    OutputCheck check = checkOutput( id, f, who );
    if ( check != OutputCheck.OK ) {
      throw outputRefused( check, id, who );
    }
    CloudFiles.Opened c = opened( store.byId( id ).orElseThrow() );
    try {
      return files.folders( c, f );
    } catch ( IOException | RuntimeException e ) {
      throw new DatasetApiException( Code.SOURCE_FAILED, "folder", "The folder couldn't be read: " + reason( e, c ), null, null );
    }
  }

  /**
   * Whether {@code user} may write output under {@code folder} of connection {@code id}: it exists, allows output, is
   * shared with them (their roles read now, not from a session), and the folder stays under the root.
   */
  public OutputCheck checkOutput( String id, String folder, String user ) {
    if ( folder == null || CloudPaths.problem( folder ) != null || folder.startsWith( "/" ) ) {
      return OutputCheck.BAD_PATH;
    }
    CloudConnection c = id == null ? null : store.byId( id ).orElse( null );
    if ( c == null ) {
      return OutputCheck.NO_CONNECTION;
    }
    if ( !c.isAllowOutput() ) {
      return OutputCheck.OUTPUT_NOT_ALLOWED;
    }
    List<String> roles = rolesOfUser( user );
    return mayUse( c, user, roles, roles.contains( adminRole ) ) ? OutputCheck.OK : OutputCheck.NOT_SHARED;
  }

  /** A check's reason in words, for the run's history and the schedule dialog. */
  public String outputMessage( OutputCheck check, String id, String user ) {
    String name = describeOutput( id );
    String which = name == null ? "The cloud connection" : "The cloud connection \"" + name + "\"";
    switch ( check ) {
      case NO_CONNECTION:
        return "There is no cloud connection " + ( id == null ? "" : id ) + " any more; an administrator may have deleted it";
      case OUTPUT_NOT_ALLOWED:
        return which + " doesn't allow scheduled output; an administrator allows it (Administration › Cloud connections)";
      case NOT_SHARED:
        return which + " isn't shared with " + user + "; an administrator shares it (Administration › Cloud connections)";
      case BAD_PATH:
        return "The output folder isn't under the connection's root folder";
      default:
        return "OK";
    }
  }

  /** A connection's name, or null; never a secret. */
  public String describeOutput( String id ) {
    return id == null ? null : store.byId( id ).map( CloudConnection::getName ).orElse( null );
  }

  /** Whether an output object is already there (for a no-overwrite run, before it renders). */
  public boolean outputExists( String id, String objectKey, String user ) throws IOException {
    String[] fn = splitKey( objectKey );
    CloudFiles.Opened c = checkedForOutput( id, fn[ 0 ], user );
    return files.list( c, fn[ 0 ], fn[ 1 ] ).stream().anyMatch( f -> f.name.equals( fn[ 1 ] ) );
  }

  /**
   * Writes a run's output (CWBA-377) as {@code <root>/<objectKey>} after checking again, as {@code user}; refuses to
   * replace an object unless {@code overwrite} ({@link CloudFiles.AlreadyExists}). Each write is audited.
   */
  public CloudFiles.Written writeOutput( String id, String objectKey, String user, String schedule, java.nio.file.Path file, boolean overwrite )
    throws IOException {
    String[] fn = splitKey( objectKey );
    CloudFiles.Opened c = checkedForOutput( id, fn[ 0 ], user );
    CloudFiles.Written w;
    try {
      w = files.write( c, fn[ 0 ], fn[ 1 ], file, contentType( fn[ 1 ] ), overwrite );
    } catch ( CloudFiles.AlreadyExists e ) {
      OUTPUT_AUDIT.info( "cloud-output refused by=" + user + " schedule=\"" + schedule + "\" id=" + id + " name=\"" + c.connection.getName()
        + "\" key=" + objectKey + " reason=exists" );
      throw e;
    } catch ( IOException | RuntimeException e ) {
      throw new IOException( "The output couldn't be written to the cloud connection \"" + c.connection.getName() + "\": " + reason( e, c ) );
    }
    OUTPUT_AUDIT.info( "cloud-output write by=" + user + " schedule=\"" + schedule + "\" id=" + id + " name=\"" + c.connection.getName()
      + "\" key=" + w.key + " size=" + w.size + ( overwrite ? " overwrite" : "" ) );
    return w;
  }

  private CloudFiles.Opened checkedForOutput( String id, String folder, String user ) throws IOException {
    OutputCheck check = checkOutput( id, folder, user );
    if ( check != OutputCheck.OK ) {
      throw new IOException( outputMessage( check, id, user ) );
    }
    return opened( store.byId( id ).orElseThrow() );
  }

  /** An object key relative to the root, as {folder, name}; refused when it could leave the root. */
  private static String[] splitKey( String objectKey ) throws IOException {
    String key = objectKey == null ? "" : objectKey;
    int slash = key.lastIndexOf( '/' );
    String folder = slash < 0 ? "" : key.substring( 0, slash );
    String name = key.substring( slash + 1 );
    if ( key.startsWith( "/" ) || CloudPaths.problem( folder ) != null || CloudPaths.nameProblem( name ) != null ) {
      throw new IOException( "The output's name or folder isn't under the connection's root folder" );
    }
    return new String[] { folder, name };
  }

  /** A content type from the extension (what reports produce); octet-stream otherwise. */
  static String contentType( String name ) {
    String ext = name.contains( "." ) ? name.substring( name.lastIndexOf( '.' ) + 1 ).toLowerCase( Locale.ROOT ) : "";
    switch ( ext ) {
      case "pdf":
        return "application/pdf";
      case "csv":
        return "text/csv";
      case "html":
      case "htm":
        return "text/html";
      case "txt":
        return "text/plain";
      case "xml":
        return "application/xml";
      case "json":
        return "application/json";
      case "xlsx":
        return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
      case "xls":
        return "application/vnd.ms-excel";
      case "rtf":
        return "application/rtf";
      case "zip":
        return "application/zip";
      case "png":
        return "image/png";
      default:
        return "application/octet-stream";
    }
  }

  /** The caller, or another user when an administrator schedules as them (CWBA-373). */
  private String ownerFor( String owner ) {
    String caller = currentUser.get();
    if ( owner == null || owner.isBlank() || owner.equals( caller ) ) {
      return caller;
    }
    requireAdmin( "choose output for another user" );
    return owner;
  }

  /** A user's roles read now (not a session's), so a revoked role counts at once; the caller's session ones too. */
  private List<String> rolesOfUser( String user ) {
    LinkedHashSet<String> roles = new LinkedHashSet<>();
    try {
      List<String> got = rolesOf.apply( user );
      if ( got != null ) {
        roles.addAll( got );
      }
    } catch ( RuntimeException e ) {
      LOG.warn( "The roles of " + user + " couldn't be read", e );
    }
    if ( roles.isEmpty() && user != null && user.equals( currentUser.get() ) ) {
      // a user the role list doesn't know (SSO), or the directory is down: say so, since the session's roles may be stale
      List<String> session = permissions.viewer().getRoles();
      if ( session != null && !session.isEmpty() ) {
        LOG.warn( "The platform's role list had no roles for " + user + "; their session's roles are used for cloud output: " + session );
        roles.addAll( session );
      }
    }
    return new ArrayList<>( roles );
  }

  private DatasetApiException outputRefused( OutputCheck check, String id, String user ) {
    Code code = check == OutputCheck.BAD_PATH ? Code.INVALID_REQUEST : check == OutputCheck.NO_CONNECTION ? Code.NOT_FOUND : Code.FORBIDDEN;
    return new DatasetApiException( code, check == OutputCheck.BAD_PATH ? "folder" : "id", outputMessage( check, id, user ), null, null );
  }

  static void requireSafeFolder( String folder ) {
    String p = CloudPaths.problem( folder );
    if ( p != null ) {
      throw new DatasetApiException( Code.FORBIDDEN, "source.file.remote.folder", "The folder " + p, null, null );
    }
  }

  // ------------------------------------------------------------------------------------------------

  private static String context( CloudConnection c, String field ) {
    return "cloud-connection/" + c.getId() + "/" + field;
  }

  private static String reason( Throwable e, CloudFiles.Opened c ) {
    StringBuilder b = new StringBuilder();
    for ( Throwable t = e; t != null && b.length() < 600; t = t.getCause() ) {
      if ( t.getMessage() != null && b.indexOf( t.getMessage() ) < 0 ) {
        b.append( b.length() == 0 ? "" : ": " ).append( t.getMessage() );
      }
    }
    String m = b.length() == 0 ? e.getClass().getSimpleName() : b.toString();
    for ( String v : c.secrets.values() ) {
      if ( v != null && v.length() >= 4 ) {
        m = m.replace( v, "****" );
      }
    }
    return m.length() > 600 ? m.substring( 0, 600 ) + "…" : m;
  }

  private static String root( CloudConnection c ) {
    return c.getBucket() + ( c.getPrefix() == null ? "" : "/" + c.getPrefix() );
  }

  private static String shares( CloudConnection c ) {
    return " roles=" + c.getRoles() + " users=" + c.getUsers();
  }

  private static String changes( CloudConnection a, CloudConnection b ) {
    List<String> out = new ArrayList<>();
    if ( !a.getName().equals( b.getName() ) ) {
      out.add( "renamed from=\"" + a.getName() + "\"" );
    }
    if ( !a.getType().equals( b.getType() ) ) {
      out.add( "type=" + b.getType() );
    }
    if ( !a.getSettings().equals( b.getSettings() ) ) {
      out.add( "settings=" + b.getSettings().keySet() );
    }
    if ( a.isAllowOutput() != b.isAllowOutput() ) {
      out.add( "allowOutput=" + b.isAllowOutput() );
    }
    LinkedHashSet<String> secretKeys = new LinkedHashSet<>( a.getSecrets().keySet() );
    secretKeys.addAll( b.getSecrets().keySet() );
    List<String> secretChanges = secretKeys.stream().filter( k -> !Optional.ofNullable( a.getSecrets().get( k ) )
      .equals( Optional.ofNullable( b.getSecrets().get( k ) ) ) ).collect( Collectors.toList() );
    if ( !secretChanges.isEmpty() ) {
      out.add( "secrets changed=" + secretChanges );
    }
    if ( !root( a ).equals( root( b ) ) ) {
      out.add( "root=" + root( b ) );
    }
    if ( !a.getRoles().equals( b.getRoles() ) || !a.getUsers().equals( b.getUsers() ) ) {
      out.add( "shared" + shares( b ) );
    }
    return out.isEmpty() ? "no change" : String.join( " ", out );
  }

  private void audit( String action, CloudConnection c, String detail ) {
    AUDIT.info( "cloud-connection " + action + " by=" + currentUser.get() + " id=" + c.getId() + " name=\"" + c.getName() + "\""
      + ( detail == null || detail.isEmpty() ? "" : " " + detail ) );
  }
}
