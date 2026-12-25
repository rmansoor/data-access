# Cloud storage (VFS connections): user guide

A **VFS connection** is a named, shared connection to a bucket or container in cloud storage. Helix offers connections to:

- Amazon S3, and S3-compatible stores such as MinIO, Wasabi, Cloudflare R2, Backblaze B2, IBM Cloud Object Storage
  and Oracle OCI Object Storage;
- Azure Blob Storage and Azure Data Lake Storage Gen2;
- Google Cloud Storage.

An administrator makes each connection once, with its sign-in details, and shares it. People it is shared with then
use it by name: datasets read files from it, pipelines read and write files in it, and scheduled reports save their
output to it. Nobody but the administrator ever sees a key, a password or a token.

[Deutsch](vfs-connections.de.md)

- [What you can do with a VFS connection](#what-you-can-do-with-a-vfs-connection)
- [Who can do what](#who-can-do-what)
- [For users](#for-users)
- [For administrators](#for-administrators)
- [What happens behind the scenes](#what-happens-behind-the-scenes)
- [Messages and what to do](#messages-and-what-to-do)
- [Limits](#limits)
- [Tips](#tips)
- [Troubleshooting and FAQ](#troubleshooting-and-faq)
- [For plugin authors and upgrades](#for-plugin-authors-and-upgrades)
- [Screenshots to add](#screenshots-to-add)

## What you can do with a VFS connection

| Where | What you do | Permission on the connection |
| --- | --- | --- |
| **Datasets** | Load the newest file in a folder (CSV, Excel, Parquet or JSON) into a dataset, and reload it on a schedule. | Read |
| **Studio Pipelines** | Browse the connection's folders and pick a file for a step. The step gets a `vfsc://` address. | Read |
| **Pipelines (transformations and jobs)** | Read files through `vfsc://` addresses. | Read |
| **Pipelines (transformations and jobs)** | Write files, make folders and delete files through `vfsc://` addresses. | Write |
| **Schedules** and **Run in background** | Save a report's or file's output in a folder of the connection, instead of a Helix folder. | Scheduled output |

Each connection is limited to one bucket (or Azure container), and optionally to one folder in it. Nothing outside that
folder can be reached through the connection.

VFS connections are different from PDI's own file connections (`pvfs://`). Those are set up for PDI and are offered to
datasets only when an administrator allows them on the **File connections for datasets** card. This guide is about
VFS connections only.

## Who can do what

| Task | Who can do it |
| --- | --- |
| Add, change, test, share and delete VFS connections | People with the **Administer Security** permission. By default that is the **Administrator** role. |
| See which connections are shared with them | Every signed-in user, on **Connections and models** › **Cloud storage**. |
| Read files in a connection (datasets, browsing, pipelines) | People the connection is shared with for **Read**, by user name or through one of their roles. Members of the Administrator role can always read every connection. |
| Write, make folders and delete in a connection (pipelines) | People it is shared with for **Write**. The Administrator role does *not* get this by itself: share the connection with the administrators too if they should write. |
| Send scheduled output to a connection | People it is shared with for **Scheduled output**, who also have the **Create Content** permission. Again, the Administrator role needs its own share. |
| Make a schedule that runs as someone else, and pick that person's connections | Administrators (Administer Security). |
| Use a connection from a pipeline that runs on a Tray or Carte worker | The person the run is for, with the same Read or Write share, when **Usable by workers** is on for the connection. |

Shares are checked every time a connection is used, with the person's roles as they are at that moment. Removing a
share stops the very next use, also in a run that is already going.

## For users

### See which connections are shared with you

Open **Connections and models** and choose the **Cloud storage** tab. It lists each VFS connection shared with you,
its type and what you may do with it: **Read (datasets)**, **Write** and **Scheduled output**.

You never see a connection's bucket, address or sign-in details here. If the list says **No cloud storage is shared
with you.**, ask an administrator to share a connection with you or with one of your roles.

Administrators also see **Manage in Administration** here, which opens the page where connections are made.

### Load a file from cloud storage into a dataset

1. In **Datasets**, choose **New dataset** (or edit a dataset).
2. In the **Source** step, choose **File**, then under **Where the file comes from** choose **Cloud storage**.
3. **Storage connection**: choose a connection. The list holds the VFS connections shared with you for Read, then
   any PDI file connections an administrator allowed for datasets.
4. **Folder**: a folder under the connection's root, such as `sales/daily`. Leave it empty for the root. You can also
   open folders in the **Folders** list below, and go back with **Up one folder**.
5. **File names**: which files to consider, such as `orders-*.csv`. `*` stands for any characters and `?` for one
   character. Names are matched exactly, including upper and lower case. Leave it empty for any file.
6. **Files found** shows the matching files, newest first. The dataset reads the newest one, for example
   "3 files match; the newest is read: orders-2026-12-23.csv".
7. Optional: turn on **Scheduled reloads load only when a newer file has arrived**. A scheduled reload then skips the
   load when no file is newer than the one it read last.
8. Choose **Preview data** and continue with the other steps as for any file dataset.

Each time the dataset is loaded, the file is read **as the dataset's owner**. If the owner can no longer read the
connection, the load fails with a message that names the owner. An administrator can share the connection with the
owner again, or give the dataset to someone who may read it.

A saved dataset remembers the connection itself, not only its name. If an administrator renames the connection, the
dataset keeps working.

### Pick a file in Studio Pipelines

In a step's file setting, choose **Browse**. Under **In cloud storage** you see every VFS connection shared with you
for Read. Open folders until you reach the file and choose **Choose**.

The step's setting becomes an address of the form:

```
vfsc://<connection>/<path inside the connection>
```

For example `vfsc://Sales/2026/q1/orders.csv` for the file `2026/q1/orders.csv` in the connection **Sales**. You can also
type such an address yourself. A few rules:

- The path is relative to the connection's root (its bucket and folder). It never starts with `/` and can't go above
  the root.
- Spaces and punctuation in a connection's name are written with `%` codes: the connection **Sales bucket** is
  `vfsc://Sales%20bucket/...`. Browse does this for you.
- Upper and lower case in the connection's name don't matter. In the path they do.
- The address holds only the connection's name. The `.ktr` or `.kjb` file never contains a key or a password.

### Read and write files from a pipeline

Any step that reads or writes files through PDI's file system can use a `vfsc://` address: Text file input and output,
CSV file input, JSON, Excel and the others. For example, Text file output with the file name
`vfsc://Sales/exports/2026/orders` and the extension `csv` writes `exports/2026/orders.csv` in the connection.

How the connection is found depends on where the pipeline runs:

| Where it runs | Which connection `vfsc://Sales/...` uses |
| --- | --- |
| On the Helix server (Run, Run in background, a schedule) | The server's VFS connection **Sales**, as the person the run is for: the signed-in user who started it, or the schedule's owner. |
| On a Tray or Carte worker, started from Helix | The server's connection **Sales**, through the run's grant, when **Usable by workers** is on for it. Every call still goes through the server, as the run's owner, with their own Read and Write. No secret reaches the worker. |
| In the PDI designer on your computer, Pan, Kitchen or a stand-alone Carte | A **Cloud storage (VFS)** connection named **Sales** in that PDI's own saved connections (see below). |

So you can build a pipeline in the PDI designer against a desktop connection called **Sales**, then run it on the
server against the server's connection with the same name.

Reading needs **Read**. Writing a file, making a folder and deleting need **Write**.

Things to know when writing:

- Object stores replace whole files. Appending to a file isn't supported: turn off **Append** in Text file output.
- Object stores have no real folders. A folder exists while something is in it. A folder a pipeline makes is kept in
  mind until something is written into it, for that run only. A folder that should stay empty can't be kept.

#### Cloud storage connections in the PDI designer

To use `vfsc://` on your own computer, the PDI designer needs the Helix cloud storage plugin (`helix-vfs`) in
`data-integration/plugins/`. Then make a new VFS connection (View tab › **VFS Connections**), choose
**Cloud storage (VFS)** as the connection type, and fill in **Storage**, **Bucket or container**,
**Folder inside it (optional)** and **Authentication**, with the fields for the method you pick. **Test** checks that
the bucket or container can be read.

Such a connection is saved in PDI's own saved connections on that computer (its metastore), as every other PDI
connection is. Protect that folder with file permissions, or use a sign-in method without a stored secret.

### Save scheduled output in cloud storage

You can save the output of a schedule or of **Run in background** in a VFS connection instead of a Helix folder.

1. Open the schedule (**New schedule** or **Edit**), or **Run in background**.
2. Under **Save output to**, choose **Cloud storage** (the other choice is **Helix folder**).
3. **VFS connection**: choose a connection. Only connections shared with the schedule's owner for Scheduled output are
   listed. If none is, the dialog says **No VFS connection is open to you for scheduled output. An administrator can
   allow one.**
4. **Folder**: a folder under the connection's root. Leave it empty for the root. Type a path, or open a folder in the
   list below it (**Up one folder** goes back). If you type a folder that isn't there yet, the dialog says
   **This folder isn't there yet: the first run creates it.**
5. Set the output file name and the other options as for a Helix folder: **Append a timestamp to the name** and
   **Overwrite files with the same name** in a schedule, **Add the date to the name** and **Replace a file with the same
   name** in Run in background. Then save, or choose **Run**.

What to expect:

- Formats: PDF, Excel and CSV. A report (`.prpt`) can also be saved as HTML: one page with its pictures inside it.
  Links in the report back to the server don't work from the stored file. Other files can't be saved as HTML in cloud
  storage.
- **Overwrite files with the same name** off: if a file of that name is already there, the run fails and nothing is
  replaced. (A Helix folder adds a number to the name instead.) Turn on **Append a timestamp to the name** to give each
  run its own file.
- The output is uploaded once the run has finished well. A run that fails halfway writes nothing, so it never replaces
  a good file with a broken one.
- Every run checks again that the schedule's owner may still send output to the connection. If the share was removed,
  the run fails and saves nothing anywhere else.
- Output saved in a VFS connection isn't attached to emails.
- An administrator who makes a schedule that runs as another user sees that user's connections, not their own.

If a stored schedule's connection is no longer open to its owner, the dialog shows
**This VFS connection isn't open to the schedule's owner for scheduled output any more. Choose another one to save.**

### Paths and names

These rules apply to folders, file names and paths everywhere a VFS connection is used:

- A path is relative to the connection's root. It doesn't start with `/`.
- Folder names are separated by `/`. A trailing `/` is ignored.
- Not allowed: `\ % ? # @ : $ * " < > |`, control characters, invisible formatting characters, an empty name (`//`),
  the names `.` and `..`, names that start with `~`, and names that start or end with a space.
- At most 1,024 characters.

Files in the store whose names break these rules can't be reached through a connection, and listings leave them out.

## For administrators

### Where the connections are managed

VFS connections are provided by the **Cloud storage** server plugin (`helix-cloud-storage`), together with data access.
If the plugin isn't installed, there are no VFS connections, and the console says
**This server has no storage providers installed.** on the card.

Open **Administration** › **Data & pipelines** › **Connections**. The **VFS connections** card lists every connection
with its type, its bucket and folder, and who it is shared with (**Administrators only** when it isn't shared).
**See them as users do** at the top opens the **Cloud storage** tab of **Connections and models**.

Messages elsewhere in Helix say "Administration › VFS connections": that is this card.

### Add a connection

1. Choose **Add a VFS connection**.
2. **Name**: what people see and what `vfsc://` addresses use, such as `Sales bucket`.
3. **Type**: **Amazon S3 and S3-compatible**, **Azure Blob Storage / Data Lake Gen2** or **Google Cloud Storage**.
   Changing the type clears the type's settings and secrets you entered.
4. For S3: choose the **Store** (see [S3-compatible stores](#s3-compatible-stores)).
5. **Sign in with**: the authentication method (not shown for Google Cloud Storage, which has one). The fields below
   change with the method.
6. Fill in the fields for the type (see the tables below).
7. **Bucket** (Amazon S3, Google Cloud Storage) or **Container** (Azure): the one bucket or container the connection
   reaches. Required.
8. **Folder in the bucket**: optional. Users can't browse above it. For example `exports/daily`.
9. Share it (see [Share a connection](#share-a-connection)).
10. Choose **Test connection**, then **Save**.

After a save the console says **<name> saved**. If you shared it with a name the server doesn't list, a second notice
says so (see [Names the server doesn't list](#names-the-server-doesnt-list)).

#### Name rules

- 1 to 64 characters: letters, digits, spaces, `_`, `.` and `-`, starting with a letter or a digit.
- Unique among VFS connections, ignoring upper and lower case.
- Not the name of a PDI file connection on the server, ignoring case. (A connection that got its name before such a PDI
  connection was made keeps it, and the card warns about it.)

#### Amazon S3 and S3-compatible

| Field | Used with | Default | What to enter |
| --- | --- | --- | --- |
| **Store** | | **Amazon S3** | **Amazon S3**, or a preset for an S3-compatible store. A preset fills in **Endpoint**, **Region** and **Path-style access**. |
| **Sign in with** | | **Access key** | **Access key**, or **The server's IAM role**. |
| **Access key ID** | Access key | | The access key ID. Required. Not secret: it stays visible. |
| **Secret access key** | Access key | | The secret access key. Required. Secret. |
| **Session token** | Access key | | Only for temporary credentials. Secret. |
| **Region** | both | `us-east-1` | The bucket's region, such as `eu-west-1`. Letters, digits and `-`, at most 40. Stores that ignore it accept any value; Cloudflare R2 uses `auto`. |
| **Endpoint (S3-compatible stores)** | both | empty | Empty for Amazon S3. For another store, its `http://` or `https://` address, such as `https://s3.us-east-1.wasabisys.com`. No user name or password in it. |
| **Path-style access** | both | **Default** | `true` or `false`. **Default** means `true` with an endpoint and `false` without. Amazon S3 and some stores need `false`. |

**The server's IAM role** signs in with the server's own AWS identity (its environment, its profile, or the role of the
machine or container it runs on). The editor warns: **Uses this server's own AWS identity: everyone this connection is
shared with acts on the bucket as the server.** Use it only when the server's role is limited to what the connection
needs. With this method the **Endpoint** must be empty or an Amazon S3 address over `https`; any other store needs
access keys.

##### S3-compatible stores

Choosing a **Store** fills in an endpoint with placeholders in braces. Replace them before you test or save, or the
editor says **Fill in the endpoint's placeholders (the parts in braces) first.**

| Store | Endpoint filled in | Region | Path-style | Fill in |
| --- | --- | --- | --- | --- |
| MinIO | `http://{host}:9000` | `us-east-1` | `true` | The MinIO server's address |
| Wasabi | `https://s3.{region}.wasabisys.com` | `us-east-1` | `false` | Your bucket's region, such as us-east-1 |
| Cloudflare R2 | `https://{account}.r2.cloudflarestorage.com` | `auto` | `true` | Your Cloudflare account ID |
| Backblaze B2 | `https://s3.{region}.backblazeb2.com` | `us-west-004` | `false` | Your bucket's region, such as us-west-004 |
| IBM Cloud Object Storage | `https://s3.{region}.cloud-object-storage.appdomain.cloud` | `us-south` | `false` | Your bucket's region, such as us-south |
| Oracle OCI Object Storage | `https://{namespace}.compat.objectstorage.{region}.oraclecloud.com` | `us-ashburn-1` | `true` | Your tenancy's Object Storage namespace and region |

MinIO on HTTPS: change `http://` to `https://` and the port as your server needs. For a store that isn't listed,
choose **Amazon S3**, then enter its **Endpoint**, **Region** and **Path-style access** yourself.

#### Azure Blob Storage / Data Lake Gen2

| Field | Used with | Default | What to enter |
| --- | --- | --- | --- |
| **Sign in with** | | **Account key** | **Account key**, **SAS token** or **Service principal**. |
| **Storage account** | all | | The storage account name: 3 to 24 lower-case letters and digits. Required. |
| **Account key** | Account key | | One of the account's access keys. Required. Secret. |
| **SAS token** | SAS token | | The query string of a shared access signature, with or without the leading `?`. Required. Secret. |
| **Tenant ID** | Service principal | | The Microsoft Entra ID tenant. Required. |
| **Client ID** | Service principal | | The application (client) ID. Required. |
| **Client secret** | Service principal | | The application's client secret. Required. Secret. |
| **Endpoint (S3-compatible stores)** | all | `https://<account>.blob.core.windows.net` | Only for a sovereign cloud, a private endpoint or the Azurite emulator. No user name, password or query in it. With **Service principal** it must be `https`. |

An account key gives every right in the whole account. Prefer a SAS token or a service principal limited to the
container. A SAS token stops working when it expires: enter a new one then.

Data Lake Storage Gen2 accounts (with a hierarchical namespace) are reached through the blob endpoint. On such an
account, a folder made by another tool may show up both as a folder and as an empty file with the same name.

#### Google Cloud Storage

| Field | Default | What to enter |
| --- | --- | --- |
| **Service account key (JSON)** | | The whole JSON key file of a service account, as Google Cloud's console downloads it. Required. Secret. Only service account keys are accepted. |
| **Endpoint (S3-compatible stores)** | Google's | Only for a private endpoint or an emulator, such as `https://storage.example.internal`. No user name, password or query in it. |

Google Cloud Storage has one sign-in method, so **Sign in with** isn't shown.

#### Secrets in the editor

Secret fields are write-only:

- Once saved, a secret is never shown again. Its field shows **Saved; type to replace**.
- Leave it empty to keep the saved value. Type a new value to replace it. Choose **Remove** next to its label to delete
  it.
- When you change where the connection points (the endpoint; for S3 with **Path-style access** `false` also the bucket;
  for Azure the storage account or the tenant), every saved secret must be typed again. The editor says which one,
  for example "... must be entered again, because the connection's address changes".
- Only the fields of the chosen sign-in method are kept. Switching from **Account key** to **SAS token** drops the saved
  account key when you save.

### Test connection

**Test connection** tries the connection as it is on the form, without saving it. For a saved connection, the secrets
you left empty are taken from the saved ones. The test lists the root folder (the bucket and the folder in it):

- **It works: the root folder can be listed.**
- **It doesn't work: <reason>**, with the store's reason, never a secret.

Any change on the form clears the result, so test again after a change. Every test is written to the audit log.

### Share a connection

A new connection is shared with nobody: only members of the Administrator role can read it.

- **Shared with roles** and **Shared with users**: start typing to find a role or user on the server (up to 50
  matches; **More match; keep typing to narrow the list.** when there are more). Press Enter or choose
  **Add "<name>" (not found on this server)** to add a name the server doesn't list. Remove a name with its **×**.
- **What each may do**: one line per role or user, with three check boxes:

| Permission | Allows |
| --- | --- |
| **Read** | List folders and read files: datasets, browsing in Studio Pipelines, reading in pipelines. |
| **Write** | Create, replace and delete files and make folders: writing in pipelines. |
| **Scheduled output** | Receive the output of schedules and of Run in background. |

Each permission is separate: **Write** doesn't include **Read**, and **Scheduled output** doesn't include either. A
new role or user gets **Read**. Each line keeps at least one permission; to take everything away, remove the name.

Rights add up: a user gets every permission of their own share and of the shares of all their roles.

#### Names the server doesn't list

Users and groups from LDAP, Active Directory or single sign-on often appear on the server only after they first sign
in. You can share with such a name anyway. The editor marks it **not found on this server**, and after saving the
console says, for example, "The role "Finance" isn't known on this server; it applies once a user with it signs in".
Check the spelling: a misspelled name never matches anyone.

### Usable by workers

**Usable by workers** (on by default) lets pipelines that Helix sends to Tray and Carte workers use this connection.
The worker never gets the connection's secrets. Each call goes back to the server, which does the storage call as the
person the run is for, with their own Read and Write.

Turn it off to keep the connection on the server only. A worker run that names it then fails with "the VFS
connection <name> is kept on the server".

### Edit, rename and delete

- **Edit** opens the same editor. Fields you don't touch keep their values.
- **Rename**: datasets saved with the connection follow it. A dataset saved before connections were remembered by
  id finds the connection by name, so a rename is refused while such datasets read from it:
  "1 dataset reads from <name> by its name; it can't be renamed until that dataset is saved again, which keeps the
  connection itself rather than its name". Open and save each listed dataset, then rename. Pipelines and schedules
  name the connection: update `vfsc://` addresses after a rename.
- **Delete** asks **Delete <name>?** (**Datasets can't fetch files through it after this.**). If datasets read from
  the connection, the dialog lists them ("2 datasets read from it and will fail to fetch:") and the button becomes
  **Delete anyway**.

### Give the cloud identity only what it needs

Give the access key, SAS token, service principal or service account only the rights the connection needs, on the
bucket or container, not on the whole account or project. Helix never creates buckets or containers, changes
policies or lists buckets.

| Store | Read only (Read, Test connection) | Read and write (Write, Scheduled output) |
| --- | --- | --- |
| Amazon S3 (IAM policy) | `s3:ListBucket` on the bucket (limited to the folder with an `s3:prefix` condition) and `s3:GetObject` on the folder's objects | Also `s3:PutObject` and `s3:DeleteObject` on the folder's objects |
| Azure (role on the container) | **Storage Blob Data Reader** | **Storage Blob Data Contributor** |
| Azure (SAS token) | `r` (read) and `l` (list) | `r`, `l`, `a` (add), `c` (create), `w` (write) and `d` (delete) |
| Google Cloud Storage (role on the bucket) | **Storage Object Viewer** | **Storage Object User**, or a custom role with `storage.objects.get`, `list`, `create` and `delete` |

Without list rights (`s3:ListBucket`, SAS `l`, `storage.objects.list`), **Test connection**, browsing and datasets fail,
because they all list folders. On Google Cloud Storage, replacing a file also needs `storage.objects.delete`.

### Settings

| Setting | Where | Default | What it does |
| --- | --- | --- | --- |
| The key for stored secrets | `pentaho-solutions/system/helix-data/secrets.key` | made at the first save of a secret | Encrypts the secrets of every VFS connection. **Back it up with the server.** Without it, saved secrets can't be read and must be typed again. |
| `pentaho.datasets.secretKeyFile` | Java system property of the server (`-D...` in the start script) | not set | Keeps the key in another file instead. That file alone is then the key. |
| `scheduler.cloud-html-max-mb` | `pentaho-solutions/system/pentaho.xml`, as an element of that name | `50` | The largest HTML page, with its pictures, that a schedule saves to cloud storage, in MB. |
| `org.pentaho.platform.vfs.audit` | logger in `WEB-INF/classes/log4j2.xml` | `INFO` | The audit log of every use of a VFS connection. |
| Administrator role | `singleTenantAdminAuthorityName` in `pentaho-solutions/system/repository.spring.properties` | `Administrator` | The role whose members can read every connection. |

Servers from before the key moved kept it in `system/data-access/secrets.key`. At start it is copied to
`system/helix-data/` and never deleted. If the two places hold different keys, stored secrets stay locked and the
server log names both files. The right key is the one the saved connections open with: keep that one in
`system/helix-data` and remove the other.

### Where the connections are kept

- The connections are in the repository at `/etc/datasets/secure/vfs-connections.json`. Only the Administrator role
  may read that file, and nothing is inherited.
- Their secrets in that file are encrypted (AES-256-GCM) with the key above. The key is on the server's disk, never
  in the repository.
- If the file's permissions were changed, Helix doesn't use the connections in it and refuses to save over it. Put its
  permissions back (only the Administrator role, nothing inherited) or restore the file from a backup.

To back up the connections, back up the repository and the key file together. One without the other can't be used.

### Audit log

Each use of a connection writes one line to the logger `org.pentaho.platform.vfs.audit`: who, which connection, the
operation (list, read, write, test, output, create, change, delete ...), the path and the result (`ok`, or why it was
refused or failed). Lines never hold a secret or file content.

When a user is told only "There is no connection ... that you may use", the audit line has the real reason: the
connection doesn't exist, or it isn't shared with them.

### For scripts: the REST API

All addresses are under `/pentaho/plugin/helix-cloud-storage/api/v1/`. Secrets are sent in `secrets` and never
returned.

| Request | What it does | Who |
| --- | --- | --- |
| `GET connections` | Every connection, with its settings and which secrets are saved | Administer Security |
| `GET connections/types` | The connection types, their fields and the S3 presets | Administer Security |
| `POST connections`, `PUT connections/{id}` | Create or change a connection | Administer Security |
| `DELETE connections/{id}[?confirm=true]` | Delete; `409` with the datasets that read from it unless `confirm=true` | Administer Security |
| `GET connections/{id}/usage` | The datasets that read from it | Administer Security |
| `POST connections/test[?id=]` | Test without saving; answers `{"ok": true}` or `{"ok": false, "error": ...}` | Administer Security |
| `GET connections/principals?kind=roles\|users&q=&limit=` | Find roles or users for sharing | Administer Security |
| `GET shared` | The connections shared with the caller: `[{id, name, type, access}]` | Any signed-in user |
| `GET output/targets[?owner=]` | The connections open to the owner for scheduled output | Any user for themselves; another owner only for administrators |
| `GET output/targets/{id}/folders?folder=` | Subfolders of a folder; `404` when it isn't there yet | As above |

Errors answer `{code, message, path?, problems?}`. The former data-access addresses still answer with a redirect (see
[For plugin authors and upgrades](#for-plugin-authors-and-upgrades)).

## What happens behind the scenes

- **No caching of rights.** The connections file and each person's roles are read again on every use. A new share, a
  removed share or a changed setting counts from the next call, without a restart.
- **Short lists in the console.** The schedule dialog keeps its list of connections for a minute and folder lists for
  30 seconds. Reopen the dialog to see a change at once.
- **Datasets read as their owner**, browsing reads as you, and schedules run as their owner. Pipelines on the server
  run as the person who started them, or the schedule's owner.
- **Writes are all or nothing.** A file appears whole or not at all. A new file is created only if no file of that name
  appeared meanwhile, unless overwriting is on.
- **Time limits.** Amazon S3: 15 s to connect, 2 minutes without data, 30 minutes for one call. Azure: 15 s to
  connect, 2 minutes to read or write, three tries over a few seconds, 60 s for a service principal's sign-in. Google
  Cloud Storage: 15 s to connect, 2 minutes to read. A store that can't be reached fails in seconds, not minutes.
- **Large uploads** of unknown size are first written to the server's temporary folder, which needs room for them.
- **Secrets never leave the server.** They are decrypted only for the call that needs them, and removed from every
  message and log line.

## Messages and what to do

### In the VFS connections editor

| Message | What it means | What to do |
| --- | --- | --- |
| The VFS connection's name is letters, digits, spaces, _ . or - (at most 64), starting with a letter or digit | The name breaks the name rules. | Change the name. |
| The VFS connection's name is already another VFS connection's | Another connection has this name (ignoring case). | Choose another name. |
| The VFS connection's name is already a PDI file connection's | A PDI file connection has this name. | Choose another name. |
| The VFS connection's container is required | **Bucket** or **Container** is empty. | Fill it in. |
| The VFS connection's container is a name, so it can't contain / | The bucket holds a folder. | Put the folder in **Folder in the bucket**. |
| The VFS connection's prefix ... | **Folder in the bucket** breaks a [path rule](#paths-and-names). | Fix the folder. |
| The VFS connection's "<field>" is required | A required field of the chosen sign-in method is empty. | Fill it in. |
| The VFS connection's "<field>" must be entered again, because the connection's address changes | You changed the endpoint, account, tenant or (path-style off) the bucket. | Type the secret again. |
| The VFS connection's "Region" must be letters, digits and -, such as us-east-1 | The region has other characters. | Fix the region. |
| The VFS connection's "Endpoint" must be an http(s) address such as https://s3.example.com, without a user name | The endpoint isn't a web address, or carries a user name. | Enter only the address. Credentials go in the secret fields. |
| The VFS connection's "Endpoint" must be an Amazon S3 address over https when the connection signs in with this server's identity; another store needs access keys | **The server's IAM role** with a non-Amazon endpoint. | Use **Access key**, or clear the endpoint. |
| Fill in the endpoint's placeholders (the parts in braces) first. | A preset's endpoint still has `{host}`, `{region}` and so on. | Replace them. |
| The VFS connection isn't valid: 'endpoint' still has a placeholder such as {host}; fill in the preset's endpoint. | As above, from the server. | As above. |
| The VFS connection isn't valid: 'accountName' must be 3 to 24 lower case letters and digits. | The Azure storage account name is wrong. | Use the account name, not its address. |
| The VFS connection isn't valid: 'endpoint' must not carry a user name, a password or a query (a SAS token belongs with the secrets). | A SAS token was pasted into the endpoint. | Put it in **SAS token**. |
| The VFS connection isn't valid: 'endpoint' must be an https address: a service principal's token is never sent over http. | Service principal with an `http://` endpoint. | Use `https://`. |
| The VFS connection isn't valid: The service account key isn't a Google service account key (JSON). | The text isn't a service account key file. | Paste the whole JSON key file of a service account. |
| The VFS connection's secrets can't be read with this server's key; enter them again | The saved secrets were made with another key. | Type the secrets again, or restore the right key file. |
| The secrets can't be saved: an administrator must resolve the server's secret key for stored secrets first (see the documentation); entering the secrets again won't help | The server has two different key files. | See [Settings](#settings): keep the right key, remove the other. |
| 1 dataset reads from <name> by its name; it can't be renamed until that dataset is saved again ... | Rename blocked. | Save the listed datasets, then rename. |
| Only administrators may create VFS connections (also see, change, delete, test, share) | You lack Administer Security. | Ask an administrator. |
| Cloud storage isn't running: another VFS connections service is registered (an older data-access). See the server log. | An older data access still provides connections. | Upgrade data access, or remove the Cloud storage plugin. |
| Cloud storage has no settings file: data-access isn't installed, or is older than the release that grants it | Data access is missing or too old. | Install or upgrade data access. |
| The file that holds the VFS connections (/etc/datasets/secure/vfs-connections.json) isn't administrator-only any more, so it is not used and can't be changed from here. ... | The file's permissions changed. | Restore its permissions (only the Administrator role, nothing inherited) or the file from a backup. Don't save before that. |
| A PDI file connection is also called "<name>". Datasets that name it read this VFS connection; rename one of them to tell them apart | A warning on the card. | Rename one of the two. |
| The role "<name>" isn't known on this server; it applies once a user with it signs in | A warning after saving. | Nothing, if the name is right. |
| Couldn't delete: <reason> | The delete failed. | Read the reason; try again. |

### Test connection

**It doesn't work:** is followed by the store's reason. The common ones:

| Reason | What to do |
| --- | --- |
| The bucket does not exist. / The container does not exist. | Check the name and, for S3, the region and endpoint. Helix never creates buckets. |
| Access denied, invalid key, signature or token messages | Check the keys, the SAS token's expiry and rights (it needs list), or the role assignment. |
| Unable to load credentials | **The server's IAM role** on a server without an AWS identity. Use **Access key**. |
| No token from Microsoft Entra ID within 60 seconds. | The server can't reach Microsoft Entra ID. Check the tenant ID and the server's network. |
| Connection or timeout messages | The endpoint is wrong or not reachable from the server. Check the address, port, proxy and firewall. |

### Datasets

| Message | What it means | What to do |
| --- | --- | --- |
| No VFS connection is shared with you yet. Ask an administrator to share one. | No connection is shared with you for Read. | Ask an administrator. |
| There is no connection named "<name>" that you may use; an administrator can create or share one (Administration › VFS connections) | The connection doesn't exist, or isn't shared with you for Read. Both get the same answer. | Ask an administrator to share it with you. |
| The dataset "<name>" can't be fetched: its owner, <user>, may no longer use the VFS connection "<connection>". ... | The owner lost Read. | Share the connection with the owner again, or give the dataset to someone who may read it. |
| VFS connections aren't available on this server: the cloud storage plugin (helix-cloud-storage) isn't installed or isn't running | No Cloud storage plugin. | An administrator installs or starts it. |
| The folder couldn't be read: <reason> / The file couldn't be read: <reason> | The store refused or failed. | See the reason; an administrator can test the connection. |
| The folder contains '<character>', which isn't allowed in a path (and other "The folder ..." messages) | The folder breaks a [path rule](#paths-and-names). | Fix the folder. |
| No file in this folder matches. | Nothing matches **File names** in **Folder**. | Check the folder and the pattern, including upper and lower case. |
| ... has more than 10 wildcards / matches file names, without folders | The pattern is too complex, or has a `/`. | Use at most 10 `*` and `?`; put folders in **Folder**. |

### Browsing in Studio Pipelines

Each message ends with an error id, such as "(error 1a2b3c4d)". Give that id to an administrator: the server log has
the details under it.

| Message | What to do |
| --- | --- |
| That folder isn't there any more. / There is no such file in the connection. | Go up a folder and look again. |
| That path can't be used in this connection. | The path breaks a [path rule](#paths-and-names). |
| The storage refused the connection's own credentials. An administrator can check the connection. | An administrator tests and fixes the connection. |
| The storage can't be reached right now. Try again in a moment. | Try again; if it lasts, an administrator checks the endpoint. |
| The server can't read this connection's stored secrets. An administrator has to enter them again. | An administrator types the secrets again. |
| The VFS connection "<name>" has a % (or /, \) in its name, which a pipeline address can't hold. ... | An administrator renames the connection. |

### Pipelines

| Message | What it means | What to do |
| --- | --- | --- |
| There is no cloud storage connection with this name that you may use. | On the server: the connection doesn't exist or isn't shared with the run's user. | Check the name in the `vfsc://` address; ask for a share. |
| The VFS connection "<name>" isn't shared with you for write; an administrator shares it (Administration › VFS connections) | The user has Read but not Write. | Ask for Write. |
| Cloud storage connections on this server need a signed-in user, or a schedule's owner; this run has none. | The run has no user. | Run it from the console or a schedule. |
| the VFS connection <name> is kept on the server | **Usable by workers** is off. | Run on the server, or ask an administrator to turn it on. |
| the run's owner has no VFS connection named <name> | On a worker: no such connection for the run's owner. | Check the name; ask for a share. |
| the run's owner may not write to (read from) the VFS connection <name> | On a worker: the owner lacks Write (Read). | Ask for the permission. |
| This run's grant for VFS connections is no longer valid (the run ended, or the server restarted); run it again. | The worker run's permission to use the server's connections ended. | Run it again. |
| There is no cloud storage connection with this name. | In the PDI designer, Pan, Kitchen or a stand-alone Carte: no **Cloud storage (VFS)** connection of that name. | Make one in that PDI. |
| A file this large cannot be written ... | Over the store's [size limit](#limits). | Split the output. |

### Schedules and Run in background

| Message | What it means | What to do |
| --- | --- | --- |
| No VFS connection is open to you (to <owner>) for scheduled output. An administrator can allow one. | No connection is shared with the owner for Scheduled output. | Ask an administrator. |
| Couldn't list the VFS connections: <reason> / Couldn't list the folders: <reason> | The list failed. | Try again; see the reason. |
| A folder can't start with / or contain .. , \ or % | The typed folder breaks a rule. | Fix the folder. |
| This folder isn't there yet: the first run creates it. | Information only. | Nothing. |
| This VFS connection isn't open to the schedule's owner for scheduled output any more. ... | The share was removed, or the owner changed. | Choose another connection, or ask for the share again. |
| That cloud connection doesn't exist or isn't shared with you (<owner>). | Checked when saving the schedule. | Choose another connection. |
| "<name>" doesn't allow scheduled output: an administrator can allow it. | The owner has a share, but without Scheduled output. | Ask for Scheduled output. |
| The folder <folder> isn't under the root of "<name>". | The folder breaks a path rule. | Fix the folder. |
| You aren't (<owner> isn't) allowed to create content, so the schedule couldn't save its output. | The owner lacks Create Content. | An administrator grants it. |
| HTML output can be saved to a cloud connection only for a report (.prpt): choose PDF, Excel or CSV for this file. | HTML for a file that isn't a report. | Choose another format. |
| Cloud output isn't available on this server. | The Cloud storage plugin isn't running. | An administrator installs or starts it. |

A run that fails writes its reason in the run's history and the server log. The usual ones:

| Message | What to do |
| --- | --- |
| A file named <name> is already there; it isn't replaced unless overwriting is on | Turn on **Overwrite files with the same name**, or **Append a timestamp to the name**. |
| "<name>" doesn't exist or isn't shared with <owner>, so nothing was saved. | Share the connection with the owner again, or change the schedule. |
| "<name>" doesn't allow scheduled output any more, so nothing was saved. | Give the owner Scheduled output again. |
| <owner> isn't allowed to create content, so nothing was saved to "<name>". | Grant Create Content. |
| The HTML page would be larger than the limit of 50 MB, so nothing was saved. Choose PDF, or show fewer rows or pictures. | Choose PDF, or raise `scheduler.cloud-html-max-mb`. |
| The output couldn't be written to the VFS connection "<name>": <reason> | See the reason; an administrator can test the connection. |
| This server can't confirm uploads to cloud connections, so nothing was saved. | The server can't run cloud output: an administrator checks the server log. |

## Limits

| What | Limit |
| --- | --- |
| Connection name | 64 characters |
| Path | 1,024 characters |
| A setting's value | 2,048 characters |
| A secret's value | 65,536 characters |
| Roles and users one connection is shared with | 200 |
| Matches shown when searching for a role or user | 50 (the API gives up to 100) |
| Files a dataset considers in one folder | 10,000 (the first ones listed) |
| Folders the schedule dialog lists in one folder | 10,000 |
| Wildcards in a dataset's **File names** | 10 |
| Largest file, Amazon S3 and S3-compatible | 5 GiB (one request, no multipart upload) |
| Largest file, Azure | about 4.8 TiB |
| Largest file, Google Cloud Storage | 5 TiB |
| HTML page saved by a schedule | 50 MB (setting) |

Also:

- One connection reaches one bucket or container.
- No appending to files, no server-side copy, no versions, no bucket or container creation.
- Folders exist only while they hold a file.
- Azure Data Lake Storage Gen2 works through the blob endpoint; folders made by other tools may also show as empty
  files.
- Of the S3-compatible presets, MinIO is the one tested with Helix. The others use the endpoints each vendor documents.
- Google Cloud Storage takes only service account keys, not the server's own Google identity.

## Tips

- Make one connection per purpose and folder, for example **Sales exports** on `exports/sales`, rather than one for the
  whole bucket. Users can't see above the folder.
- Share with roles rather than users, so that a new team member gets access with their role.
- Give the cloud identity read-only rights on a connection that only datasets use.
- Name the PDI designer's connection the same as the server's, so the same pipeline runs in both places.
- Turn on **Append a timestamp to the name** for scheduled output, so runs never collide.
- Before deleting a connection, check the datasets the delete dialog lists, and search pipelines and schedules for its
  name.

## Troubleshooting and FAQ

**A user doesn't see a connection.** Check that it is shared with the user or one of their roles, with Read. For a
role from LDAP, Active Directory or single sign-on, the user must have signed in with it. **See them as users do**
shows what users see.

**An administrator can browse a connection but can't write to it or send schedules to it.** Members of the
Administrator role get Read only. Share the connection with them for Write or Scheduled output.

**The test works, but a dataset says the folder couldn't be read.** The test lists the root. The dataset lists its own
folder, as its owner. Check the folder name, its upper and lower case, and the identity's rights on that folder.

**A file I can see in the store isn't listed.** Its name breaks a [path rule](#paths-and-names) (for example it holds
`:` or `%`), or it is outside the connection's folder, or the folder holds more than 10,000 files.

**A scheduled run failed with "A file named ... is already there".** Overwriting is off and the name repeats. Turn on
**Overwrite files with the same name** or **Append a timestamp to the name**.

**A pipeline works in the PDI designer but fails on the server.** On the server it uses the server's connection with
the same name, as the run's user. That user needs a share with Read (and Write to write).

**A pipeline on a Tray worker can't use a connection.** Check **Usable by workers** on the connection, the run owner's
share, and that the worker has the `helix-vfs` plugin.

**After a server move, every connection says its secrets can't be read.** The key file didn't come along. Restore
`system/helix-data/secrets.key` from the old server's backup, or type every secret again.

**Can I see a saved secret?** No. Secrets are write-only. Type a new one to replace it.

**Can I turn off a connection without deleting it?** Remove all its shares. Members of the Administrator role can still
read it; everyone else loses access at once.

**What does "Administration › VFS connections" in a message mean?** The **VFS connections** card on
**Administration** › **Connections**.

## For plugin authors and upgrades

This part is for developers and for servers upgraded from earlier Helix releases.

VFS connections (called **cloud connections** before Helix 1.1) moved out of data access into the **helix-cloud-storage**
plugin. Its README (`pentaho-platform` repository, `helix-cloud-storage-plugin/README.md`) describes the plugin's
build and services. The storage library and its providers are in the `rmansoor/vfs` repository, and the PDI side
(`vfsc://`) in `pentaho-kettle`, `plugins/helix-vfs`.

What stays with data access:

- **Datasets** read files from the VFS connections shared with their owner, through the plugin's service. Without the
  plugin no VFS connection is offered, and a dataset that reads from one fails with a message that says so. PDI file
  connections work as before.
- **The connections file and its key.** The connections stay in `/etc/datasets/secure/vfs-connections.json`, with
  their secrets encrypted by data access's key (`system/helix-data/secrets.key`, or the file named by
  `pentaho.datasets.secretKeyFile`). The plugin reaches that one file through the secure settings handle data access
  grants it, and never sees the key.
- **The upgrade from cloud connections.** When data access starts and `vfs-connections.json` isn't there yet, the
  connections of the former file (`cloud-connections.json`) are written to it once: ids, settings, folders and
  secrets kept. Everyone a connection was shared with can still read it. If scheduled output was allowed, each of those
  shares also gets Scheduled output, and the Administrator role gets a Scheduled output share. Nobody gets Write,
  which is new. The former file and the key are never changed.
- **Removing the former file (CWBA-542).** The upgrade leaves `cloud-connections.json`, so that the previous version
  can be put back, and it still holds the encrypted secrets of connections deleted since. Once the upgrade is
  confirmed, an administrator can remove it under **Administration › Data & pipelines › Connections**: the card *Former cloud
  connections file* shows when it last changed and what it holds (each connection's name and type, and whether it is
  still a VFS connection; never a secret). **Remove the former file…** asks first, then deletes it permanently, not to
  the trash. Going back to the previous version then no longer brings those connections back. Data access writes the
  file without versions, so no earlier version stays. Removal is refused while the connections haven't been copied to
  `vfs-connections.json` yet, or when either file can't be read or trusted. REST: `GET` and `DELETE`
  `/plugin/data-access/api/v2/settings/former-cloud-connections` (administrators only; `409` with the reason when
  refused). Each removal writes an audit line (`org.pentaho.platform.datasets.audit`) with the user and how many
  connections the file held.
- **Old addresses.** `/plugin/data-access/api/v2/settings/vfs-connections[/...]` and
  `/settings/cloud-connections[/...]` answer `308` with `/plugin/helix-cloud-storage/api/v1/connections[/...]`.
  `/plugin/data-access/api/v2/cloud-output/targets[/...]` answers `308` with
  `/plugin/helix-cloud-storage/api/v1/output/targets[/...]` (method, body and query kept).
- **Names.** A VFS connection can't take the name of a PDI file connection (compared ignoring case). Data access tells
  the plugin those names. Connections that already share a name with one are kept.

Other server plugins use connections through the platform's `IVfsConnectionService` (`org.pentaho.platform.api.vfs`),
always on behalf of a named user. The service checks that user's shares on every call, opens the connection, and
writes the audit line. A plugin never holds a secret.

## Screenshots to add

None of these exist yet. Take them on a test server with sample data and no real credentials, and save them under
`docs/images/`.

| File | Screen | State |
| --- | --- | --- |
| `docs/images/vfs-connections-card.png` | Administration › Connections, **VFS connections** card | Two or three connections of different types, one shared with roles, one **Administrators only** |
| `docs/images/vfs-connection-new-s3.png` | **New VFS connection**, type **Amazon S3 and S3-compatible** | **Store**: Amazon S3, **Sign in with**: Access key, fields filled with placeholders, bucket and folder set |
| `docs/images/vfs-connection-minio-preset.png` | The same editor | **Store**: MinIO chosen, the endpoint still showing `{host}` and the preset hint under it |
| `docs/images/vfs-connection-iam-warning.png` | The same editor | **Sign in with**: The server's IAM role, the red warning shown |
| `docs/images/vfs-connection-azure.png` | Editor, type **Azure Blob Storage / Data Lake Gen2** | **Sign in with**: SAS token, the SAS token field showing **Saved; type to replace** and **Remove** |
| `docs/images/vfs-connection-gcs.png` | Editor, type **Google Cloud Storage** | The multi-line **Service account key (JSON)** field |
| `docs/images/vfs-connection-sharing.png` | Editor, sharing part | One role and one user chosen, one name marked **not found on this server**, the **What each may do** table with mixed permissions, **Usable by workers** on |
| `docs/images/vfs-connection-test-ok.png` | Editor, after **Test connection** | **It works: the root folder can be listed.** |
| `docs/images/vfs-connection-test-failed.png` | Editor, after **Test connection** | **It doesn't work:** with a "bucket does not exist" reason |
| `docs/images/vfs-connection-delete-in-use.png` | **Delete <name>?** dialog | Datasets listed, **Delete anyway** button |
| `docs/images/cloud-storage-shared-tab.png` | Connections and models › **Cloud storage** | As a non-administrator: two shared connections with their permissions |
| `docs/images/dataset-source-cloud.png` | New dataset, **Source** step | **Cloud storage** chosen, connection, folder and `*.csv` pattern filled in, **Files found** with the newest named |
| `docs/images/pipelines-browse-cloud.png` | Studio Pipelines, a step's **Browse** dialog | **In cloud storage** open on a connection's folder |
| `docs/images/schedule-output-cloud.png` | Schedule dialog | **Save output to**: Cloud storage, a connection and folder chosen, the subfolder list shown |
| `docs/images/schedule-output-new-folder.png` | Schedule dialog | A typed folder that isn't there yet, with **This folder isn't there yet: the first run creates it.** |
