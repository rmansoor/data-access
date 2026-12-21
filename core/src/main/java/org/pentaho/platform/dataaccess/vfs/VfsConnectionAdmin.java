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
import io.github.rmansoor.vfs.Scrubber;
import io.github.rmansoor.vfs.VfsConnection;
import io.github.rmansoor.vfs.VfsException;
import io.github.rmansoor.vfs.VfsField;
import io.github.rmansoor.vfs.VfsPath;
import io.github.rmansoor.vfs.VfsPreset;
import io.github.rmansoor.vfs.VfsProvider;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.vfs.VfsAccess;
import org.pentaho.platform.api.vfs.VfsConnectionException;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetProblem;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException;
import org.pentaho.platform.dataaccess.dataset.service.DatasetApiException.Code;
import org.pentaho.platform.dataaccess.dataset.service.DatasetPermissions;
import org.pentaho.platform.dataaccess.dataset.service.StoredDataset;
import org.pentaho.platform.dataaccess.dataset.SecureFiles;
import org.pentaho.platform.dataaccess.dataset.source.cloud.CloudSecrets;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Administrators' VFS connections (CWBA-392; the cloud connections of CWBA-367 renamed): they make, change, test, share
 * and delete them in the console. Secrets are write-only: stored encrypted, never returned, kept when an edit leaves
 * them out. Everything here is for administrators; other users see only what {@link VfsConnectionServiceImpl} lets them
 * use. Every change is audited (who, which connection, what changed; never a secret).
 */
public class VfsConnectionAdmin {

  private static final Log LOG = LogFactory.getLog( VfsConnectionAdmin.class );

  /**
   * One lock for every change. Each request builds its own {@code VfsConnectionAdmin}, so a lock on the instance would
   * exclude nothing: two saves at the same moment would each read the same list and the later write would undo the
   * earlier one (a removed share could come back). This is held around the whole read, change and write.
   */
  private static final Object CHANGE_LOCK = new Object();
  static final String NAME_RULE = "[A-Za-z0-9][A-Za-z0-9 _.-]{0,63}";
  static final int MAX_SHARES = 200;
  /** What each S3 preset asks the administrator to fill in (the console's hint). */
  private static final Map<String, String> PRESET_HINTS = Map.of(
    "minio", "The MinIO server's address",
    "wasabi", "Your bucket's region, such as us-east-1",
    "r2", "Your Cloudflare account ID",
    "b2", "Your bucket's region, such as us-west-004",
    "ibm", "Your bucket's region, such as us-south",
    "oci", "Your tenancy's Object Storage namespace and region" );

  private final DatasetPermissions permissions;
  private final Supplier<String> currentUser;
  private final VfsConnectionStore store;
  private final CloudSecrets secrets;
  private final VfsConnectionServiceImpl service;
  private final Supplier<List<VfsProvider>> allProviders;
  private final Supplier<List<String>> pdiConnectionNames;
  private final Supplier<List<StoredDataset>> datasets;
  private final Consumer<String> audit;
  private Supplier<List<String>> allRoles = List::of;
  private Supplier<List<String>> allUsers = List::of;

  public VfsConnectionAdmin( DatasetPermissions permissions, Supplier<String> currentUser, VfsConnectionStore store, CloudSecrets secrets,
                             VfsConnectionServiceImpl service, Supplier<List<VfsProvider>> allProviders,
                             Supplier<List<String>> pdiConnectionNames, Supplier<List<StoredDataset>> datasets, Consumer<String> audit ) {
    this.permissions = permissions;
    this.currentUser = currentUser;
    this.store = store;
    this.secrets = secrets;
    this.service = service;
    this.allProviders = allProviders;
    this.pdiConnectionNames = pdiConnectionNames;
    this.datasets = datasets;
    this.audit = audit;
  }

  /** The platform's roles and users, for the "Shared with" lists and for warning about unknown names. */
  public VfsConnectionAdmin withPrincipals( Supplier<List<String>> roles, Supplier<List<String>> users ) {
    this.allRoles = roles;
    this.allUsers = users;
    return this;
  }

  // ------------------------------------------------------------------------------------------------
  // What callers send and see

  /** A share as an administrator sends and sees it. */
  @JsonIgnoreProperties( ignoreUnknown = true )
  public static class ShareView {
    public String kind;
    public String name;
    public Set<String> access = new TreeSet<>();

    public ShareView() {
    }

    ShareView( VfsConnectionRecord.Share s ) {
      kind = s.getKind();
      name = s.getName();
      access = new TreeSet<>( s.getAccess() );
    }
  }

  /** A connection as an administrator sends it. A secret left out, or null, keeps the saved value while the address stays the same ({@link VfsAddress}); "" removes it. */
  @JsonIgnoreProperties( ignoreUnknown = true )
  public static class Request {
    public String name;
    public String type;
    public Map<String, String> settings = new LinkedHashMap<>();
    public Map<String, String> secrets = new LinkedHashMap<>();
    public String container;
    public String prefix;
    /** Null keeps the saved shares. */
    public List<ShareView> shares;
    /** The old API's names (CWBA-367), still read: {@code bucket} is {@code container}. */
    public String bucket;
    /** The old API: roles that may read; with {@link #allowOutput}, also send scheduled output. */
    public List<String> roles;
    /** The old API: users that may read. */
    public List<String> users;
    /** The old API: whether the shares in {@link #roles} and {@link #users} may also send scheduled output. */
    public Boolean allowOutput;

    /**
     * The request in the new shape: the old names mapped, the new ones winning when both are sent.
     *
     * @param saved the connection's saved shares: the old fields are changes to them, as they were to the old fields
     */
    Request normalized( List<VfsConnectionRecord.Share> saved ) {
      if ( container == null && bucket != null ) {
        container = bucket;
      }
      if ( shares == null && ( roles != null || users != null || allowOutput != null ) ) {
        shares = fromOldFields( saved == null ? List.of() : saved );
      }
      return this;
    }

    /**
     * The saved shares with the old API's fields applied, each as it was: {@code roles} and {@code users} each replace the
     * names that may read (left out, they keep them); {@code allowOutput} sets whether those may also send scheduled
     * output (left out, it keeps what each share has, and a name that is new gets it when one that may read has it). What the old
     * fields can't say stays: a WRITE permission, and a share that only sends output (the Administrator role's, after an
     * upgrade) unless {@code allowOutput} is false.
     */
    private List<ShareView> fromOldFields( List<VfsConnectionRecord.Share> saved ) {
      boolean savedOutput = saved.stream().anyMatch( s -> s.getAccess().contains( VfsMigration.READ )
        && s.getAccess().contains( VfsMigration.OUTPUT ) );
      Set<String> wantRoles = names( roles );
      Set<String> wantUsers = names( users );
      List<ShareView> out = new ArrayList<>();
      Set<String> seen = new java.util.HashSet<>();
      for ( VfsConnectionRecord.Share s : saved ) {
        Set<String> want = VfsConnectionRecord.Share.ROLE.equals( s.getKind() ) ? wantRoles : wantUsers;
        boolean reader = s.getAccess().contains( VfsMigration.READ );
        boolean listed = want != null && want.contains( s.getName() );
        if ( reader && want != null && !listed ) {
          continue;                                     // no longer named: not shared with any more
        }
        Set<String> access = new TreeSet<>( s.getAccess() );
        if ( listed ) {
          access.add( VfsMigration.READ );
        }
        if ( allowOutput != null ) {
          if ( allowOutput ) {
            if ( access.contains( VfsMigration.READ ) ) {
              access.add( VfsMigration.OUTPUT );
            }
          } else {
            access.remove( VfsMigration.OUTPUT );
          }
        }
        if ( !access.isEmpty() ) {
          out.add( view( s.getKind(), s.getName(), access ) );
          seen.add( s.getKind() + "\n" + s.getName() );
        }
      }
      boolean newOnes = allowOutput != null ? allowOutput : savedOutput;
      for ( String role : wantRoles == null ? Set.<String>of() : wantRoles ) {
        if ( seen.add( VfsConnectionRecord.Share.ROLE + "\n" + role ) ) {
          out.add( view( VfsConnectionRecord.Share.ROLE, role, newShare( newOnes ) ) );
        }
      }
      for ( String user : wantUsers == null ? Set.<String>of() : wantUsers ) {
        if ( seen.add( VfsConnectionRecord.Share.USER + "\n" + user ) ) {
          out.add( view( VfsConnectionRecord.Share.USER, user, newShare( newOnes ) ) );
        }
      }
      if ( Boolean.TRUE.equals( allowOutput ) && out.stream().noneMatch( v -> v.access.contains( VfsMigration.OUTPUT ) ) ) {
        throw new DatasetApiException( Code.INVALID_REQUEST, "allowOutput",
          "allowOutput has nobody to apply to: the connection isn't shared with anyone who may read it. Send roles or users too", null, null );
      }
      return out;
    }

    private static Set<String> names( List<String> given ) {
      if ( given == null ) {
        return null;
      }
      Set<String> out = new java.util.LinkedHashSet<>();
      for ( String n : given ) {
        if ( n != null && !n.isBlank() ) {
          out.add( n.trim() );
        }
      }
      return out;
    }

    private static Set<String> newShare( boolean output ) {
      Set<String> a = new TreeSet<>( Set.of( VfsMigration.READ ) );
      if ( output ) {
        a.add( VfsMigration.OUTPUT );
      }
      return a;
    }

    private static ShareView view( String kind, String name, Set<String> access ) {
      ShareView v = new ShareView();
      v.kind = kind;
      v.name = name;
      v.access = access;
      return v;
    }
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
    public final String container;
    public final String prefix;
    public final List<ShareView> shares;
    public final String createdBy;
    public final String created;
    public final String changedBy;
    public final String changed;
    /** After a save: names shared with that this server doesn't list (kept; see unknownShares). */
    public List<String> warnings;

    AdminView( VfsConnectionRecord c, Optional<VfsProvider> provider ) {
      id = c.getId();
      name = c.getName();
      type = c.getType();
      settings = new LinkedHashMap<>( c.getSettings() );
      secrets = new LinkedHashMap<>();
      provider.ifPresent( p -> p.fields().stream().filter( VfsField::secret )
        .forEach( f -> secrets.put( f.name(), c.getSecrets().get( f.name() ) != null && !c.getSecrets().get( f.name() ).isEmpty() ) ) );
      container = c.getContainer();
      prefix = c.getPrefix();
      shares = c.getShares().stream().map( ShareView::new ).collect( Collectors.toList() );
      createdBy = c.getCreatedBy();
      created = c.getCreated();
      changedBy = c.getChangedBy();
      changed = c.getChanged();
    }
  }

  /** A dataset that reads from a connection: what deleting or renaming it would break. */
  public static final class Use {
    public final String id;
    public final String name;
    public final String owner;
    /** Whether the dataset keeps the connection's id (CWBA-393): then a rename doesn't break it. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public final boolean byId;

    Use( String id, String name, String owner, boolean byId ) {
      this.id = id;
      this.name = name;
      this.owner = owner;
      this.byId = byId;
    }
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

  /** One field of a connection type, as the console shows it. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class FieldView {
    public final String name;
    public final String label;
    public final boolean secret;
    public final List<String> auth;
    public final boolean required;
    public final List<String> choices;
    public final String type;
    public final String help;

    FieldView( String name, String label, boolean secret, List<String> auth, boolean required, List<String> choices, String type, String help ) {
      this.name = name;
      this.label = label;
      this.secret = secret;
      this.auth = auth;
      this.required = required;
      this.choices = choices;
      this.type = type;
      this.help = help;
    }
  }

  /** An S3-compatible store: its endpoint as a template, the region to start with and whether it needs path-style addresses. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class PresetView {
    public final String key;
    public final String label;
    public final String endpoint;
    public final String region;
    public final boolean pathStyle;
    public final String hint;

    PresetView( VfsPreset p ) {
      key = p.key();
      label = p.label();
      endpoint = p.settings().get( "endpoint" );
      region = p.settings().get( "region" );
      pathStyle = "true".equals( p.settings().get( "pathStyleAccess" ) );
      hint = PRESET_HINTS.get( p.key() );
    }
  }

  /** A connection type: its key, authentication methods, fields and presets. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  public static final class TypeView {
    public final String key;
    public final String label;
    public final List<String> auth;
    public final List<FieldView> fields;
    public final List<PresetView> presets;
    public final List<String> capabilities;

    TypeView( VfsProvider p ) {
      key = p.type();
      label = p.label();
      auth = p.authMethods();
      List<FieldView> f = new ArrayList<>();
      f.add( new FieldView( "auth", "Authentication", false, null, true, p.authMethods(), "CHOICE", null ) );
      if ( !p.presets().isEmpty() ) {
        f.add( new FieldView( "preset", "Store", false, null, false, p.presets().stream().map( VfsPreset::key ).collect( Collectors.toList() ),
          "CHOICE", null ) );
      }
      for ( VfsField v : p.fields() ) {
        f.add( new FieldView( v.name(), v.label(), v.secret(), v.authMethods().isEmpty() ? null : new ArrayList<>( new TreeSet<>( v.authMethods() ) ),
          v.required(), v.choices().isEmpty() ? null : v.choices(), v.type().name(), v.help() ) );
      }
      fields = f;
      presets = p.presets().isEmpty() ? null : p.presets().stream().map( PresetView::new ).collect( Collectors.toList() );
      capabilities = p.capabilities().stream().map( Enum::name ).sorted().collect( Collectors.toList() );
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Administrators

  private void requireAdmin( String action ) {
    if ( !permissions.canAdminister() ) {
      audit.accept( "vfs-connection " + action + " by=" + VfsConnectionServiceImpl.quote( currentUser.get() ) + " result=refused" );
      throw new DatasetApiException( Code.FORBIDDEN, "Only administrators may " + action + " VFS connections" );
    }
  }

  private Optional<VfsProvider> provider( String type ) {
    return allProviders.get().stream().filter( p -> p.type().equals( type ) ).findFirst();
  }

  /** The connection types this server can make: every provider on it. */
  public List<TypeView> types() {
    requireAdmin( "manage" );
    return allProviders.get().stream().sorted( ( a, b ) -> a.label().compareToIgnoreCase( b.label() ) ).map( TypeView::new )
      .collect( Collectors.toList() );
  }

  public List<AdminView> list() {
    requireAdmin( "see" );
    return store.get().stream().sorted( ( a, b ) -> a.getName().compareToIgnoreCase( b.getName() ) )
      .map( c -> new AdminView( c, provider( c.getType() ) ) ).collect( Collectors.toList() );
  }

  public AdminView get( String id ) {
    requireAdmin( "see" );
    return new AdminView( find( id ), provider( find( id ).getType() ) );
  }

  public AdminView create( Request r ) {
    requireAdmin( "create" );
    synchronized ( CHANGE_LOCK ) {
      return doCreate( r );
    }
  }

  private AdminView doCreate( Request r ) {
    List<VfsConnectionRecord> all = forChange();
    VfsConnectionRecord c = new VfsConnectionRecord();
    c.setId( UUID.randomUUID().toString() );
    apply( c, r, all );
    String now = Instant.now().toString();
    c.setCreatedBy( currentUser.get() );
    c.setCreated( now );
    c.setChangedBy( currentUser.get() );
    c.setChanged( now );
    all.add( c );
    store.set( all );
    log( "create", c, "type=" + c.getType() + " root=" + root( c ) + shares( c ) );
    return view( c );
  }

  /** Changes a connection; a rename is refused while datasets read from it (they name it). */
  public AdminView update( String id, Request r ) {
    requireAdmin( "change" );
    synchronized ( CHANGE_LOCK ) {
      return doUpdate( id, r );
    }
  }

  private AdminView doUpdate( String id, Request r ) {
    List<VfsConnectionRecord> all = forChange();
    VfsConnectionRecord current = all.stream().filter( x -> x.getId().equals( id ) ).findFirst()
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No VFS connection " + id ) );
    VfsConnectionRecord before = current.copy();
    apply( current, r, all );
    if ( !before.getName().equals( current.getName() ) ) {
      // A dataset that keeps the connection's id follows it through a rename. One saved before ids were kept finds it by
      // name, and would lose it (or, after a swap, read another connection): the rename waits until it is saved again.
      List<Use> byName = uses( before ).stream().filter( u -> !u.byId ).collect( Collectors.toList() );
      if ( !byName.isEmpty() ) {
        throw inUse( "renamed", before.getName(), byName );
      }
    }
    current.setChangedBy( currentUser.get() );
    current.setChanged( Instant.now().toString() );
    store.set( all );
    log( "change", current, changes( before, current ) );
    return view( current );
  }

  /** Deletes a connection; while datasets read from it, only with {@code confirm} (they then fail to fetch). */
  public void delete( String id, boolean confirm ) {
    requireAdmin( "delete" );
    synchronized ( CHANGE_LOCK ) {
      doDelete( id, confirm );
    }
  }

  private void doDelete( String id, boolean confirm ) {
    List<VfsConnectionRecord> all = forChange();
    VfsConnectionRecord c = all.stream().filter( x -> x.getId().equals( id ) ).findFirst()
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No VFS connection " + id ) );
    List<Use> used = uses( c );
    if ( !used.isEmpty() && !confirm ) {
      throw inUse( "deleted", c.getName(), used );
    }
    all.remove( c );
    store.set( all );
    log( "delete", c, used.isEmpty() ? "" : "datasets=" + used.stream().map( u -> u.id ).collect( Collectors.joining( "," ) ) );
  }

  /** The saved connections, to change and save back; refused with a clear message when the file can't be trusted. */
  private List<VfsConnectionRecord> forChange() {
    try {
      return store.getForChange();
    } catch ( VfsConnectionStore.Untrusted e ) {
      throw new DatasetApiException( Code.CONFLICT, e.getMessage() + ", so it is not used and can't be changed from here. "
        + "Restore its permissions (only the role " + SecureFiles.adminRole() + ", nothing inherited) or restore the file from a backup; "
        + "saving now would lose the connections in it" );
    }
  }

  /** The datasets that read from the named connection (see {@link #uses}); none when there is no such connection. */
  public List<Use> usage( String name ) {
    requireAdmin( "see which datasets use" );
    return name == null ? List.of() : store.named( name ).map( this::uses ).orElse( List.of() );
  }

  /**
   * The datasets that read from a connection: those that keep its id, and those saved before ids were kept (no id, not
   * a PDI connection) that name it, ignoring case, as they are resolved. A dataset that keeps another connection's id
   * doesn't read from this one, whatever name it shows.
   */
  private List<Use> uses( VfsConnectionRecord c ) {
    List<Use> out = new ArrayList<>();
    for ( StoredDataset s : datasets.get() ) {
      DatasetDefinition d = s.getDefinition();
      DatasetDefinition.RemoteSource r = d == null || d.getSource() == null || d.getSource().getFile() == null ? null
        : d.getSource().getFile().getRemote();
      if ( r == null || r.getConnection() == null || r.getConnection().isBlank()
        || DatasetDefinition.RemoteSource.KIND_PDI.equals( r.getConnectionKind() ) ) {
        continue;
      }
      boolean hasId = r.getConnectionId() != null && !r.getConnectionId().isBlank();
      if ( hasId ? r.getConnectionId().equals( c.getId() ) : r.getConnection().trim().equalsIgnoreCase( c.getName() ) ) {
        out.add( new Use( d.getId(), d.getName(), d.getOwner(), hasId ) );
      }
    }
    return out;
  }

  /**
   * Tests a connection as sent (with {@code id}, the saved one's secrets fill those left out) by listing its root.
   * Nothing is saved. Answers null when it works, otherwise why not, with no secret in it.
   */
  public String test( String id, Request r ) {
    requireAdmin( "test" );
    List<VfsConnectionRecord> all = store.get();
    VfsConnectionRecord c = id == null ? new VfsConnectionRecord() : all.stream().filter( x -> x.getId().equals( id ) ).findFirst()
      .orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No VFS connection " + id ) ).copy();
    if ( c.getId() == null ) {
      c.setId( "test-" + UUID.randomUUID() );
    }
    if ( r != null ) {
      List<VfsConnectionRecord> others = new ArrayList<>( all );
      others.removeIf( x -> x.getId().equals( id ) );
      apply( c, r, others );
    }
    String result;
    VfsConnectionServiceImpl.Opened opened = null;
    Scrubber scrubber = Scrubber.NONE;
    try {
      opened = service.open( c );
      scrubber = opened.scrubber;
      opened.client.probe();
      result = null;
    } catch ( VfsConnectionException e ) {
      result = e.getMessage();
    } catch ( VfsException e ) {
      result = VfsConnectionServiceImpl.map( e, scrubber ).getMessage();
    } catch ( RuntimeException e ) {
      result = scrubber.describe( e );
    } finally {
      if ( opened != null ) {
        opened.close();
      }
    }
    log( "test", c, result == null ? "ok" : "failed" );
    return result;
  }

  /** Roles or users whose names contain {@code q} (ignoring case), searched on the server. */
  public Principals principals( String kind, String q, Integer limit ) {
    requireAdmin( "share" );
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
  List<String> unknownShares( VfsConnectionRecord c ) {
    List<String> out = new ArrayList<>();
    try {
      List<String> roles = allRoles.get();
      List<String> users = allUsers.get();
      for ( VfsConnectionRecord.Share s : c.getShares() ) {
        boolean role = VfsConnectionRecord.Share.ROLE.equals( s.getKind() );
        List<String> known = role ? roles : users;
        if ( !known.isEmpty() && !known.contains( s.getName() ) ) {
          out.add( "The " + ( role ? "role" : "user" ) + " \"" + s.getName() + "\" isn't known on this server; it applies once "
            + ( role ? "a user with it signs in" : "they sign in" ) );
        }
      }
    } catch ( RuntimeException e ) {
      LOG.warn( "The platform's roles and users couldn't be listed", e );
    }
    return out.isEmpty() ? null : out;
  }

  private AdminView view( VfsConnectionRecord c ) {
    AdminView v = new AdminView( c, provider( c.getType() ) );
    v.warnings = unknownShares( c );
    return v;
  }

  private DatasetApiException inUse( String what, String name, List<Use> used ) {
    List<DatasetProblem> problems = used.stream().map( u -> new DatasetProblem( "datasets." + u.id, u.name + " (" + u.owner + ")" ) )
      .collect( Collectors.toList() );
    return new DatasetApiException( Code.IN_USE, "", used.size() + " dataset" + ( used.size() == 1 ? " reads" : "s read" ) + " from "
      + name + ( "deleted".equals( what ) ? "; it can't be deleted without confirming (they will fail to fetch)"
      : " by its name; it can't be renamed until " + ( used.size() == 1 ? "that dataset is" : "they are" ) + " saved again, which keeps the "
      + "connection itself rather than its name" ),
      problems, null );
  }

  private VfsConnectionRecord find( String id ) {
    return store.byId( id ).orElseThrow( () -> new DatasetApiException( Code.NOT_FOUND, "No VFS connection " + id ) );
  }

  /** Copies a request onto a connection, checking it; secrets are encrypted here, kept when left out. */
  void apply( VfsConnectionRecord c, Request r, List<VfsConnectionRecord> all ) {
    if ( r == null ) {
      throw new DatasetApiException( Code.INVALID_REQUEST, "Send the connection as JSON" );
    }
    r.normalized( c.getShares() );
    String name = r.name == null ? c.getName() : r.name.trim();
    if ( name == null || !name.matches( NAME_RULE ) ) {
      throw invalid( "name", "is letters, digits, spaces, _ . or - (at most 64), starting with a letter or digit" );
    }
    for ( VfsConnectionRecord o : all ) {
      if ( o != c && !o.getId().equals( c.getId() ) && o.getName().equalsIgnoreCase( name ) ) {
        throw invalid( "name", "is already another VFS connection's" );
      }
    }
    if ( pdiConnectionNames.get().stream().anyMatch( n -> n.equalsIgnoreCase( name ) ) ) {
      throw invalid( "name", "is already a PDI file connection's" );
    }
    String typeKey = r.type == null ? c.getType() : r.type.trim().toLowerCase( Locale.ROOT );
    VfsProvider t = provider( typeKey ).orElseThrow( () -> invalid( "type", "must be one of "
      + allProviders.get().stream().map( VfsProvider::type ).sorted().collect( Collectors.joining( ", " ) ) ) );
    boolean typeChanged = c.getType() != null && !t.type().equals( c.getType() );
    Map<String, VfsField> fields = new LinkedHashMap<>();
    t.fields().forEach( f -> fields.put( f.name(), f ) );

    Map<String, String> settings = new LinkedHashMap<>( typeChanged ? Map.of() : c.getSettings() );
    if ( r.settings != null ) {
      for ( Map.Entry<String, String> e : r.settings.entrySet() ) {
        String key = e.getKey();
        String v = e.getValue() == null ? null : e.getValue().trim();
        List<String> choices;
        if ( "auth".equals( key ) ) {
          choices = t.authMethods();
        } else if ( "preset".equals( key ) && !t.presets().isEmpty() ) {
          choices = t.presets().stream().map( VfsPreset::key ).collect( Collectors.toList() );
        } else {
          VfsField f = fields.get( key );
          if ( f == null || f.secret() ) {
            throw invalid( t, "settings." + key, "isn't a setting of a " + t.label() + " connection" );
          }
          choices = f.choices().isEmpty() ? null : f.choices();
        }
        if ( v == null || v.isEmpty() ) {
          settings.remove( key );
        } else {
          if ( choices != null && !choices.contains( v ) ) {
            throw invalid( t, "settings." + key, "must be one of " + String.join( ", ", choices ) );
          }
          if ( v.length() > 2048 ) {
            throw invalid( t, "settings." + key, "is too long" );
          }
          settings.put( key, v );
        }
      }
    }
    String method = settings.getOrDefault( "auth", t.authMethods().get( 0 ) );
    if ( !t.authMethods().contains( method ) ) {
      throw invalid( t, "settings.auth", "must be one of " + String.join( ", ", t.authMethods() ) );
    }
    String region = settings.get( "region" );
    if ( region != null && !region.matches( VfsAddress.REGION_RULE ) ) {
      throw invalid( t, "settings.region", "must be letters, digits and -, such as us-east-1" );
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
        throw invalid( t, "settings.endpoint", "must be an http(s) address such as https://s3.example.com, without a user name" );
      }
      String identityProblem = VfsAddress.serverIdentityProblem( t, settings );
      if ( identityProblem != null ) {
        throw invalid( t, "settings.endpoint", identityProblem );
      }
    }

    Map<String, String> stored = new LinkedHashMap<>( typeChanged ? Map.of() : c.getSecrets() );
    if ( r.secrets != null ) {
      for ( Map.Entry<String, String> e : r.secrets.entrySet() ) {
        VfsField f = fields.get( e.getKey() );
        if ( f == null || !f.secret() ) {
          throw invalid( t, "secrets." + e.getKey(), "isn't a secret of a " + t.label() + " connection" );
        }
        if ( e.getValue() == null ) {
          continue; // left as saved
        }
        if ( e.getValue().isEmpty() ) {
          stored.remove( f.name() );
        } else {
          if ( e.getValue().length() > 65536 ) {
            throw invalid( t, "secrets." + f.name(), "is too long" );
          }
          stored.put( f.name(), secrets.seal( e.getValue(), VfsConnectionServiceImpl.context( c.getId(), f.name() ) ) );
        }
      }
    }
    // Only the chosen method's fields are kept: a secret of another method isn't stored to no purpose.
    settings.keySet().removeIf( k -> !"auth".equals( k ) && !"preset".equals( k ) && ( !fields.containsKey( k ) || !fields.get( k ).appliesTo( method ) ) );
    stored.keySet().removeIf( k -> !fields.containsKey( k ) || !fields.get( k ).appliesTo( method ) );
    for ( VfsField f : t.fields() ) {
      if ( f.required() && f.appliesTo( method ) ) {
        String v = f.secret() ? stored.get( f.name() ) : settings.get( f.name() );
        if ( v == null || v.isEmpty() ) {
          throw invalid( t, ( f.secret() ? "secrets." : "settings." ) + f.name(), "is required" );
        }
      }
    }

    String container = r.container == null ? c.getContainer() : r.container.trim();
    String containerProblem = container == null || container.isEmpty() ? "is required" : VfsPath.nameProblem( container );
    if ( containerProblem != null ) {
      throw invalid( "container", containerProblem );
    }
    if ( !typeChanged && !VfsAddress.of( c.getType(), c.getSettings(), c.getContainer() ).equals( VfsAddress.of( t.type(), settings, container ) ) ) {
      requireSecretsAgain( t, stored, r.secrets );
    }
    String prefix = r.prefix == null ? c.getPrefix() : r.prefix.trim();
    if ( prefix != null ) {
      prefix = prefix.replaceAll( "^/+", "" );
      String p = VfsPath.problem( prefix );
      if ( p != null ) {
        throw invalid( "prefix", p );
      }
      prefix = prefix.endsWith( "/" ) ? prefix.substring( 0, prefix.length() - 1 ) : prefix;
      if ( prefix.isEmpty() ) {
        prefix = null;
      }
    }
    List<VfsConnectionRecord.Share> shares = r.shares == null ? c.getShares() : cleanShares( r.shares );

    // The provider's own checks, on the secrets as they will be used (decrypted here only to check, never kept).
    VfsConnectionRecord candidate = new VfsConnectionRecord();
    candidate.setId( c.getId() );
    candidate.setName( name );
    candidate.setType( t.type() );
    candidate.setSettings( settings );
    candidate.setSecrets( stored );
    candidate.setContainer( container );
    candidate.setPrefix( prefix );
    try {
      Map<String, String> clear = service.unsealAll( candidate );
      List<String> problems = t.problems( VfsConnectionServiceImpl.toVfs( candidate ), clear );
      if ( !problems.isEmpty() ) {
        Scrubber scrub = Scrubber.of( clear );
        throw new DatasetApiException( Code.VALIDATION_FAILED, "settings", "The VFS connection isn't valid: " + scrub.scrub( problems.get( 0 ) ),
          problems.stream().map( p -> new DatasetProblem( "settings", scrub.scrub( p ) ) ).collect( Collectors.toList() ), null );
      }
    } catch ( VfsConnectionException e ) {
      throw invalid( "secrets", "can't be read with this server's key; enter them again" );
    } catch ( VfsException.InvalidPath e ) {
      throw invalid( "prefix", e.getMessage() );
    }

    c.setName( name );
    c.setType( t.type() );
    c.setSettings( settings );
    c.setSecrets( stored );
    c.setContainer( container );
    c.setPrefix( prefix );
    c.setShares( shares );
  }

  /** The connection's address changes: each secret it would keep must be in this request. */
  private static void requireSecretsAgain( VfsProvider t, Map<String, String> stored, Map<String, String> sent ) {
    List<DatasetProblem> missing = new ArrayList<>();
    for ( VfsField f : t.fields() ) {
      String kept = stored.get( f.name() );
      String given = sent == null ? null : sent.get( f.name() );
      if ( f.secret() && kept != null && !kept.isEmpty() && ( given == null || given.isEmpty() ) ) {
        missing.add( new DatasetProblem( "secrets." + f.name(), "must be entered again, because the connection's address changes" ) );
      }
    }
    if ( !missing.isEmpty() ) {
      DatasetProblem first = missing.get( 0 );
      throw new DatasetApiException( Code.VALIDATION_FAILED, first.getPath(), "The VFS connection's " + label( t, first.getPath() ) + " " + first.getMessage(),
        missing, null );
    }
  }

  static List<VfsConnectionRecord.Share> cleanShares( List<ShareView> given ) {
    Map<String, VfsConnectionRecord.Share> out = new LinkedHashMap<>();
    for ( ShareView s : given ) {
      if ( s == null || s.name == null || s.name.isBlank() ) {
        continue;
      }
      String name = s.name.trim();
      String kind = s.kind == null ? "" : s.kind.trim().toLowerCase( Locale.ROOT );
      if ( !VfsConnectionRecord.Share.ROLE.equals( kind ) && !VfsConnectionRecord.Share.USER.equals( kind ) ) {
        throw invalid( "shares", "has a share that is neither a role nor a user" );
      }
      if ( name.length() > 255 || name.chars().anyMatch( ch -> ch < 0x20 ) ) {
        throw invalid( "shares", "has a name that isn't valid" );
      }
      Set<String> access = new TreeSet<>();
      for ( String a : s.access == null ? Set.<String>of() : s.access ) {
        try {
          access.add( VfsAccess.valueOf( a == null ? "" : a.trim().toUpperCase( Locale.ROOT ) ).name() );
        } catch ( IllegalArgumentException e ) {
          throw invalid( "shares", "has a permission that is not READ, WRITE or SCHEDULED_OUTPUT" );
        }
      }
      if ( access.isEmpty() ) {
        throw invalid( "shares", "has a share of " + name + " that grants nothing" );
      }
      VfsConnectionRecord.Share merged = out.computeIfAbsent( kind + "\n" + name, k -> new VfsConnectionRecord.Share( kind, name, Set.of() ) );
      merged.getAccess().addAll( access );
    }
    if ( out.size() > MAX_SHARES ) {
      throw invalid( "shares", "has more than " + MAX_SHARES + " entries" );
    }
    return new ArrayList<>( out.values() );
  }

  private static DatasetApiException invalid( String path, String message ) {
    return invalid( null, path, message );
  }

  private static DatasetApiException invalid( VfsProvider t, String path, String message ) {
    return new DatasetApiException( Code.VALIDATION_FAILED, path, "The VFS connection's " + label( t, path ) + " " + message,
      List.of( new DatasetProblem( path, message ) ), null );
  }

  /** What a message calls the field at {@code path}: its label on the form, in quotes, or the path when it has none. */
  private static String label( VfsProvider t, String path ) {
    if ( t == null ) {
      return path;
    }
    return new TypeView( t ).fields.stream().filter( f -> path.equals( ( f.secret ? "secrets." : "settings." ) + f.name ) )
      .map( f -> "\"" + f.label + "\"" ).findFirst().orElse( path );
  }

  private static String root( VfsConnectionRecord c ) {
    return c.getContainer() + ( c.getPrefix() == null ? "" : "/" + c.getPrefix() );
  }

  private static String shares( VfsConnectionRecord c ) {
    return " shares=" + describeShares( c );
  }

  private static String describeShares( VfsConnectionRecord c ) {
    return c.getShares().stream().map( s -> s.getKind() + ":" + s.getName() + "=" + String.join( "+", new TreeSet<>( s.getAccess() ) ) )
      .collect( Collectors.toList() ).toString();
  }

  private static String changes( VfsConnectionRecord a, VfsConnectionRecord b ) {
    List<String> out = new ArrayList<>();
    if ( !a.getName().equals( b.getName() ) ) {
      out.add( "renamed from=" + VfsConnectionServiceImpl.quote( a.getName() ) );
    }
    if ( !a.getType().equals( b.getType() ) ) {
      out.add( "type=" + b.getType() );
    }
    if ( !a.getSettings().equals( b.getSettings() ) ) {
      out.add( "settings=" + b.getSettings().keySet() );
    }
    Set<String> secretKeys = new TreeSet<>( a.getSecrets().keySet() );
    secretKeys.addAll( b.getSecrets().keySet() );
    List<String> secretChanges = secretKeys.stream().filter( k -> !Optional.ofNullable( a.getSecrets().get( k ) )
      .equals( Optional.ofNullable( b.getSecrets().get( k ) ) ) ).collect( Collectors.toList() );
    if ( !secretChanges.isEmpty() ) {
      out.add( "secrets changed=" + secretChanges );
    }
    if ( !root( a ).equals( root( b ) ) ) {
      out.add( "root=" + root( b ) );
    }
    if ( !describeShares( a ).equals( describeShares( b ) ) ) {
      out.add( "shared" + shares( b ) );
    }
    return out.isEmpty() ? "no change" : String.join( " ", out );
  }

  private void log( String action, VfsConnectionRecord c, String detail ) {
    audit.accept( "vfs-connection " + action + " by=" + VfsConnectionServiceImpl.quote( currentUser.get() ) + " id="
      + VfsConnectionServiceImpl.quote( c.getId() ) + " name=" + VfsConnectionServiceImpl.quote( c.getName() )
      + ( detail == null || detail.isEmpty() ? "" : " " + detail ) );
  }
}
