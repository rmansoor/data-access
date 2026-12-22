# VFS connections

VFS connections (CWBA-392) are the named, shared connections to file storage that Helix uses to read and write files: Amazon S3 and S3-compatible stores, Azure Blob Storage (and Data Lake Gen2 through its blob endpoint) and Google Cloud Storage. They were called **cloud connections** (CWBA-367) before Helix 1.1. Administration › Settings › **VFS connections** is the same screen under its new name. Other providers can be added as modules of the [vfs library](https://github.com/rmansoor/vfs).

[Deutsch](vfs-connections.de.md)

## For administrators

### Making a connection
Administration › Settings › VFS connections › **Add a VFS connection**. Choose the type, how to sign in, the bucket (S3, Google Cloud Storage) or container (Azure) and, optionally, a folder in it. The connection is limited to that folder: nobody who uses it can reach anything above it, however a path is written (`..`, absolute paths, `%2e%2e`, `${variables}` and backslashes are refused).

Use **Test connection** before saving: it lists the root with the credentials as entered.

Give each connection the narrowest credentials that do the job: read-only credentials for a connection nobody should write to. Each provider's README in the [vfs repository](https://github.com/rmansoor/vfs) lists the IAM or RBAC permissions needed for reading only and for reading and writing.

### Secrets
Secrets (secret keys, SAS tokens, client secrets, service account keys) are write-only. They are stored encrypted (AES-256-GCM, bound to the connection and the field) with a key that stays on the server, outside the repository (`system/data-access/secrets.key` in the solution folder, or the file named by the system property `pentaho.datasets.secretKeyFile`). A saved secret shows only as "saved"; leave it empty to keep it, or remove it. When you change the address a connection uses (the endpoint, the storage account, the sign-in tenant, or the bucket where it is part of the host name), enter its secrets again, for **Test connection** too. Another region of the same AWS partition needs no new secrets. No answer of the REST API, no log line and no error message holds one. A repository backup carries only ciphertext, so **back up the key file with the server**: without it the saved secrets can't be read and must be entered again.

### Sharing and permissions
A connection is shared with **roles** and **users**, and each share carries up to three separate permissions:

| Permission | Allows |
|---|---|
| **Read** | List, check for and read files |
| **Write** | Create, replace and delete files and folders (a person or a pipeline acting) |
| **Scheduled output** | Receive the output of scheduled reports. Nothing else: not reading, not writing |

None implies another. A user holds the union of the shares that name them and the shares that name any of their roles. Administrators can **read** every connection and manage them, but write or receive output only where they are shared with, like everyone else.

Permissions are checked on **every call**, as the acting user: the caller, or the owner of a schedule when it runs. Roles are read at that moment from the platform's user and role service, never from a session: a role that only the signed-in session carries counts for nothing. For the roles the platform holds, taking a role from a user, or a share from a connection, stops the very next call. For groups that come from single sign-on, a change counts from the user's next sign-in, and the other servers of a cluster reload them every 5 minutes. A dataset remembers the connection it was saved with, by its id: renaming the connection doesn't break it, and a different connection that later takes the name is not used in its place (the dataset says the connection is gone). A dataset saved before datasets kept the id still finds its connection by name: while one does, the connection can't be renamed, and the refusal names that dataset. Saving it once keeps the id. A PDI connection with the same name is never used instead either. A dataset whose owner lost access stops fetching; a schedule whose owner lost the permission fails its next run, with the reason in the run's history. Someone who may not use a connection gets the same answer whether it exists or not (the same words, error code and status), in datasets, the Pipelines file browser and scheduled output, so nobody learns which connections there are. Administrators find the reason in the audit log: `refused FORBIDDEN` for a connection that isn't shared, `refused NOT_FOUND` (or `reason=no-such-connection`) for one that doesn't exist.

### Who sees a difference after the upgrade
Before this version, a dataset read cloud files with the roles **of the signed-in session**, always (not only as a fallback), and scheduled output used the session's roles when the platform listed none for the user. Now both ask the platform's role service on every call, and nothing stands in for it. You will notice it for:

- **single sign-on users with `sso.user-store=none`** whom the configured user provider doesn't know: the platform lists no roles for them, so only shares that name the user directly apply;
- **single sign-on users whom LDAP also knows**: only their LDAP roles count, not the groups that came with the sign-in;
- **people who have Administer Security through a role other than Administrator**: they can manage connections, but they read every connection as an administrator only through the Administrator role. Share the connection with their role, or give them that role.

After upgrading, open a few connections as people of each kind and check that what they could use before still works.

### Using the IAM method
An S3 connection that signs in with **the server's IAM role** acts with the identity of the server process for everyone it is shared with. Share it only with people who may do that. Its endpoint is left empty, or is one of Amazon S3's own addresses over https, a private (VPC) endpoint for example; another S3-compatible store needs access keys. A connection that was saved otherwise stays, but can't be used until its endpoint or its authentication is changed.

### Audit
Every use of a connection's storage, allowed or refused, writes one line on the logger `org.pentaho.platform.vfs.audit` at INFO (set in the war's `log4j2.xml`):

```
vfs list by="suzy" id="6d1c…" name="Sales bucket" path="sales" result=ok
vfs delete by="suzy" id="6d1c…" name="Sales bucket" path="sales/q1.csv" result=refused FORBIDDEN
vfs output-write by="olga" id="6d1c…" name="Sales bucket" path="reports/q1.pdf" schedule="Nightly sales" result=ok
```

A refusal that datasets or scheduled output decide before they reach the storage writes the same line: a dataset's under `list` or `read`, with the dataset's owner in `by` when it is the owner who may not read it, and scheduled output's under `output-check` when a schedule is saved or runs, or `output-folders` in the schedule dialog.

Changes to the connections themselves are on the same logger: `vfs-connection create|change|delete|test by=… id=… name=… …` (which settings and which secrets changed, never their values, and the shares with their permissions). The lines never hold a secret or file content. To send them to a file of their own, add an appender for that logger in `log4j2.xml`.

### Upgrading from cloud connections
The first time the server reads the connections after the upgrade, it moves the connections of the former store (`/etc/datasets/secure/cloud-connections.json`) to `/etc/datasets/secure/vfs-connections.json`, once:

- ids, names, settings, roots, and the created and changed stamps are kept;
- the encrypted secrets are kept byte for byte (they stay bound to the same id and field, so the same key decrypts them: nothing is entered again);
- sharing keeps its meaning. Everyone a connection was shared with can still read. Where scheduled output was allowed, those shares also get **Scheduled output**, and so does the Administrator role (administrators could send output before). Nobody gets **Write**, which is new;
- the former file is left as it was, so putting the previous version back still finds its connections. Changes made after the upgrade are in the new file only. Putting the previous version back therefore also brings back connections and shares that were removed since the upgrade, and the former file still holds the encrypted secrets of connections deleted since. Once you no longer need to go back, delete the former file.

### The REST API
`/plugin/data-access/api/v2/settings/vfs-connections` (see the OpenAPI document of the Datasets API). The former `/settings/cloud-connections` answers **308 Permanent Redirect** to the same path and query, for every method, so a client that follows redirects keeps working. The old request fields still read: `bucket` for `container`, and `roles`, `users` and `allowOutput` for `shares`. Answers are in the new shape: `container`, and `shares: [{kind, name, access}]` in place of `bucket`, `roles`, `users` and `allowOutput`.

## For plugin authors

Get the service from the platform and call it with the acting user:

```java
IVfsConnectionService vfs = PentahoSystem.get( IVfsConnectionService.class );
VfsConnectionSummary sales = vfs.find( user, "Sales bucket" ).orElseThrow();
try ( InputStream in = vfs.read( user, sales.id(), "2026/q1.csv" ) ) { ... }
```

`IVfsConnectionService` (platform API, `org.pentaho.platform.api.vfs`) has no dependency on the vfs library: a plugin needs no provider jar and never sees a secret or a storage client. Every method takes the acting user first and decides on that user alone. Pass a name from the authenticated session or a stored owner (a schedule's owner), never a request parameter. Failures are `VfsConnectionException`s whose `Kind` says how to answer (404 not found, 403 forbidden, 409 already exists, 400 invalid path, 502 storage refused or unavailable). Close the stream `read` returns: that releases the storage client.

The storage providers (the `vfs-s3`, `vfs-azure` and `vfs-gcs` jars) are in the data-access plugin's `lib` and are loaded once, by the service, with `ServiceLoader`. Another provider is another jar in that folder.
