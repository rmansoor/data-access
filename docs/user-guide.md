# Data access: user guide

Data access is where data gets ready for reporting. You connect Helix to databases and other sources, turn files,
queries and tables into **datasets**, and publish them. A published dataset becomes a reporting model for Studio
Reports and, when it has measures, a cube for Studio Analysis and Studio Dashboards.

This guide covers two areas of the Helix console: **Connections and models** and **Datasets**. It also covers the
connector plugins that add more kinds of databases, and the administrator settings behind both areas. The other Studio
tools have their own guides:

| Tool | What it's for | Guide |
| --- | --- | --- |
| Data access | Connections, connector plugins and datasets | this page |
| Studio Analysis | Charts and pivot tables on a cube (`.xview`) | `pentaho-analytics-studio/docs/user-guide.md` |
| Studio Report | Table reports on a reporting model (`.xtable`) | `pentaho-studio-reporting/docs/user-guide.md` |
| Studio Dashboard | Dashboards built from analyses and reports (`.xboard`) | `pentaho-studio-dashboards/docs/user-guide.md` |
| VFS connections | Amazon S3, Azure and Google Cloud Storage connections | `helix-cloud-storage-plugin/README.md` in `pentaho-platform`, and [VFS connections](vfs-connections.md) |
| Sample datasets | The sample datasets a demo server installs | [Sample datasets](sample-datasets.md) |

**Contents**

1. [Who can do what](#who-can-do-what)
2. [Getting around](#getting-around)
3. [The Connections and models page](#the-connections-and-models-page)
4. [Database connections](#database-connections)
5. [Connector plugins](#connector-plugins)
6. [Connector connections](#connector-connections)
7. [Datasets](#datasets)
8. [Creating a dataset](#creating-a-dataset)
9. [Working with a dataset](#working-with-a-dataset)
10. [Datasets from the Data Source Wizard](#datasets-from-the-data-source-wizard)
11. [Limits and what happens behind the scenes](#limits-and-what-happens-behind-the-scenes)
12. [Messages and what they mean](#messages-and-what-they-mean)
13. [For administrators](#for-administrators)
14. [Tips, known limits and troubleshooting](#tips-known-limits-and-troubleshooting)

## Who can do what

What you see in these areas depends on the permissions of your roles. An administrator gives permissions to roles in
**Administration › People & access › Permissions**. Changes apply the next time a user signs in.

| Permission (as the Permissions page names it) | What it allows here |
| --- | --- |
| **Manage Data Sources** | Shows **Datasets** and **Connections and models** in the menu. Together with **Create Content**, it lets you create, change and delete datasets, database connections and connector connections, test connections, and import datasets. |
| **Create Content** | Needed together with Manage Data Sources for everything above. Manage Data Sources alone isn't enough. |
| **Publish Content** | Also needed, with Read Content and Create Content, to save a database connection. |
| **Certify Datasets** | Certify a dataset (mark it as trusted) and withdraw a certification. |
| **Administer Security** | Full administration. Administrators can see, change, share and hand over every dataset, and they alone manage VFS connections, API connections, transformations behind datasets, where uploaded files are loaded and the modeling assistant. |
| **Manage Plugins** | Install, upgrade and remove connector plugins, and upload the drivers that Helix doesn't ship. |
| **Use Shared Connections** | Lets PDI clients (the PDI designer) receive the passwords of the server's shared database connections. It isn't needed to use a connection in a report. |
| **Write Report Queries** | Write SQL or MDX queries in reports, on approved connections. See the Studio Report guide. |

The table below says which permissions each task needs.

| Task | Needs |
| --- | --- |
| See **Datasets** and **Connections and models** in the menu | Manage Data Sources |
| Create, change, preview, profile, import or delete a dataset | Manage Data Sources and Create Content, and for an existing dataset: you own it, it is shared with you with **Can change**, or you are an administrator |
| Share a dataset, or hand it to a new owner | You own it, or you are an administrator |
| Certify a dataset or withdraw its certification | Certify Datasets |
| Add, change or delete a database connection | Manage Data Sources, Create Content, Read Content and Publish Content |
| Test a database connection | Manage Data Sources and Create Content |
| Add, change, test, share or delete a connector connection | Manage Data Sources and Create Content |
| Read from a connector connection in a dataset | The connection is shared with the dataset's owner for **Read** |
| Write a dataset's rows to a connector connection | The connection is shared with the dataset's owner for **Write** |
| Read files from a VFS connection in a dataset | The connection is shared with you for **Read** (an administrator shares it) |
| Choose a transformation as a dataset's source | Administrator |
| Use a published dataset in a report or analysis | Read access to its published model, which follows who the dataset is shared with |
| Edit an analysis or metadata model | The Studio Models plugin, and the right to change that model |
| Upload a connector driver | Manage Plugins |

Two of these come from the data-access plugin's settings as well: anyone in a role listed in `data-access-roles`, or a
user listed in `data-access-users`, also counts as holding Manage Data Sources. See
[For administrators](#for-administrators).

## Getting around

Sign in to the Helix server, then open the console at `/pentaho/console`. The menu on the left holds **Home**,
**Files**, **Schedules**, **Datasets**, **Connections and models** and **Administration**. You see only the areas your
permissions allow: Datasets and Connections and models need Manage Data Sources.

![The console home page](images/console-home.png)

The **New** button creates folders, uploads files and starts new documents. Its **Data** group has **Dataset** and
**Database connection**, for people with both Manage Data Sources and Create Content.

![The New menu](images/console-new-menu.png)

## The Connections and models page

**Connections and models** (called **Data sources** before Helix 1.1) lists what reports and datasets read from. It has
three tabs:

| Tab | What it lists |
| --- | --- |
| **Databases and models** | Database connections, analysis models, metadata models and Data Source Wizard sources, then the **Connector connections** card. |
| **Cloud storage** | The VFS connections (Amazon S3, Azure, Google Cloud Storage) an administrator shared with you, with what each lets you do: **Read (datasets)**, **Write**, **Scheduled output**. |
| **APIs** | The names of the REST API connections that datasets can read from. Their addresses and sign-in details stay on the server. |

The **Cloud storage** and **APIs** tabs only show what exists. Administrators see **Manage in Administration**, which
opens Administration › Data & pipelines › Connections, where these are made and shared.

![The Cloud storage tab](images/connections-cloud.png)

![The Connections and models page, with the Connector connections card](images/data-sources.png)

### Databases and models

At the top, **Search data sources** finds an item by name or by its details. The chips filter by kind and show how
many of each there are:

| Chip | What it is |
| --- | --- |
| **All** | Everything. |
| **Database connection** | A connection to a database (JDBC), used by reports, models, schedules and datasets. Only people who may manage data sources see connections in this list. |
| **Analysis** | An analysis model (a Mondrian schema, also called a catalog or cube). |
| **Metadata** | A metadata model (a domain), which reports read. |
| **Data source wizard** | A source made with the old Data Source Wizard. See [Datasets from the Data Source Wizard](#datasets-from-the-data-source-wizard). |

The refresh button reads the list again. Each row shows the item's name and kind, and for a connection its database type
and address. Each row has some of these buttons:

| Button | Shown for | What it does |
| --- | --- | --- |
| **Export** | Analysis, metadata and Data Source Wizard items | Downloads the model: a Mondrian schema, a metadata domain (`.xmi`), or the wizard source's files. |
| **Edit model** | Analysis and metadata models you may change, when the Studio Models plugin is installed and you may design models | Opens the model in Studio Models in a console tab. |
| **Edit** | Database connections | Opens the connection. See [Database connections](#database-connections). |
| **Delete** | Everything | Asks first, then deletes. |

Above the list, **New database connection** adds a connection. When Studio Models is installed and you may design
models, **New model** opens the model designer, where you design cubes, dimensions and measures.

Deleting asks:

- for a connection: "Reports, models and schedules that use this connection will stop working."
- for a model: "Reports and analyses built on it will stop working. Export it first if you may need it again."

Analysis and metadata models have permissions of their own. You can delete or replace a model only when you may change
and delete it. Otherwise the delete fails with "Couldn't delete: Delete failed (403)".

To load an analysis model from a file, use Studio Models, or import a zip with an export manifest in **Files**.
Importing a single schema file in Files only stores that file.

## Database connections

A database connection tells Helix how to reach one database. Reports, models, analyses, schedules and datasets use it
by its name. Connections are server-wide: every report and dataset on the server can name any connection. They aren't
shared with particular users. Who may add, change and delete them is decided by permissions (see
[Who can do what](#who-can-do-what)).

### Add a connection

1. Open **Connections and models** and choose **New database connection**, or choose **New › Database connection**.
2. Fill in the form. It says: "Reports, models and analyses use this to reach the database."

   | Field | What to enter | Default and rules |
   | --- | --- | --- |
   | **Connection name** | The name everything uses. | Required. It can't contain `/`, `\` or `:`. It can't be changed later. |
   | **Database type** | The kind of database. The built-in types come first. Types from connector plugins are under **Connector plugins**. Each database is listed once: where a connector and a built-in driver both serve it (PostgreSQL, Snowflake), it is offered with the connector, and **Use the server's built-in driver** switches to the built-in type (for a JNDI data source or a driver in the server's library folder). AlloyDB and CockroachDB have entries of their own. A type marked "(driver needed)" waits for a driver an administrator installs. | The first type in the list. Choosing a type fills in its default port. Connections made with the built-in driver open with the box ticked. |
   | **Connect using** | **Native (JDBC)**: Helix opens the connection itself. **JNDI**: the application server holds the connection, and Helix uses it by name. | Native (JDBC). Some types offer only one. |
   | **Server (host name)** | The database server's host name or address. | `localhost`. Required for Native (JDBC). |
   | **Port** | The database's port. | The type's default port. |
   | **Database name** | The database to open. | Required for Native (JDBC). |
   | **User name** and **Password** | The database account Helix signs in with. | Optional. Use an account that may read only what reports need. |
   | **JNDI name** | For JNDI only: the name of a data source defined in the application server. | Required for JNDI. |

   A type from a connector plugin shows the connector's own form instead. See
   [Connector plugins](#connector-plugins).
3. Choose **Test connection**. See [Test a connection](#test-a-connection).
4. Choose **Create connection**. A message confirms: "Created connection "Sales"".

![A new PostgreSQL connection after a failed test](images/connection-new.png)

If something required is missing, Test connection and Create connection don't run. The form marks the field, says
what is missing under it and moves to it, for example "Give the connection a name" or "Enter the database server".

### Test a connection

**Test connection** opens a connection with the values as typed, closes it again and runs no SQL. It saves nothing.
On a saved connection whose address and options you haven't changed, the password field is empty but the test uses the
saved password. The answer is one of these:

| Message | What it means and what to do |
| --- | --- |
| Connected to "sales". | It works. |
| Couldn't connect: the database refused the user name or password. | Check the user name and password, and that the account may sign in from the Helix server. |
| Couldn't connect: the server has no database named "sales". | The server answered, but the database name is wrong. |
| Couldn't connect: no database answers at db.example.com:5432. Check the server and port. | Nothing listens there, or a firewall blocks the Helix server. |
| Couldn't connect: the database at db.example.com:5432 didn't answer in time. Check the server and port. | No answer within 15 seconds. Often a firewall that drops traffic, or the wrong port. |
| Couldn't connect: the Helix server has no driver for this type of database. | The driver isn't installed. For a connector type, see [Drivers that Helix doesn't ship](#drivers-that-helix-doesnt-ship); for a built-in type, ask an administrator. |
| Couldn't connect. Check the server, port, database name and sign-in details. | Any other failure. The reason is short on purpose, so that no password or address leaks into a message. |
| Type the password to test this. The saved password is only used for the saved address and options. | You changed where an existing connection goes. Type the password again. |
| Other connection tests are still running. Try again in a moment. | The server runs at most four tests at once, two per user. Wait a moment. |
| You don't have permission to test database connections. | You need Manage Data Sources and Create Content. |
| The test couldn't run. Try again, or save the connection without testing it. | The server failed to run the test. |

The server writes one line to its log for each test: who ran it, which database type, and the outcome. It never logs
the address, the user name or the password.

**For scripts (CWBA-1441).** Test a connection without saving it with `POST /plugin/data-access/api/v2/connections/test`
and the connection's JSON, as the form sends it. Test a saved connection as it is stored, with its stored password, with
`POST /plugin/data-access/api/v2/connections/<name>/test` (no body). Both answer `{"connected": true}` or
`{"connected": false, "reason": "..."}` and save nothing. `PUT /plugin/data-access/api/datasource/jdbc/connection/<name>`
is not a test: it **saves** the connection `<name>`, and it refuses (400) a body whose `name` is another connection's.

### Edit a connection

Choose **Edit** on the connection's row. The name can't be changed. Everything else can.

- The password field stays empty. **Leave blank to keep the saved password.**
- The saved password is only used for the saved address. If you change the server, port, database, user name or
  options, type the password again, both to test and to save. Otherwise saving fails with "Couldn't save: The
  connection was not saved (422)."
- Save with **Save**. A message confirms: "Saved connection "Sales"". Saving with no change says "Nothing changed."

Changing a connection affects every report, model, schedule and dataset that uses it, from their next query.

### Delete a connection

Choose **Delete** on the row and confirm. Reports, models and schedules that use the connection stop working. Datasets
that read from it can't be previewed, loaded or published until you make a connection of the same name again.

### Connections and PDI

The PDI designer and the Tray and Carte workers can use the server's connections too. The PDI designer receives a
shared connection's password only for users with **Use Shared Connections**. Connections from connector plugins have
their own switch, **Usable by workers**; see [Connector plugins](#connector-plugins).

## Connector plugins

A **connector** lets Helix reach one kind of data source. Connectors come in plugins (`.hpk` packages) that an
administrator installs in **Administration › Plugins**. Each connector loads its driver on its own, so drivers never
clash with the server's libraries.

There are two kinds:

- **Database connectors** reach a database through its JDBC driver. Their types appear in **New database connection**
  under **Connector plugins**. A connection made with one is an ordinary database connection: reports, models,
  datasets, analyses and dashboards use it like any other.
- **Native connectors** reach a source that has no good JDBC driver, such as MongoDB, or BigQuery through its own API.
  Their connections are made in the **Connector connections** card. Datasets read from them and write to them; see
  [Connector connections](#connector-connections).

### The connectors

These connectors are available as plugins. "Driver" says whether the plugin brings the driver or you install it.

| Connector | Kind | Package | Driver | What it reaches |
| --- | --- | --- | --- | --- |
| PostgreSQL | Database | connector-postgresql | Included | PostgreSQL 12 and later, including Amazon RDS and Aurora, Azure Database for PostgreSQL and Cloud SQL |
| CockroachDB | Database | connector-postgresql | Included | CockroachDB, through its PostgreSQL protocol |
| AlloyDB for PostgreSQL | Database | connector-postgresql | Included | Google AlloyDB and AlloyDB Omni |
| Greenplum | Database | connector-postgresql | Included | Greenplum 6 and later |
| MySQL | Database | connector-mysql | **You install it** (MySQL Connector/J, 8.0.33 and later) | MySQL 8.0 and later, including Amazon RDS and Aurora MySQL, Azure Database for MySQL and Cloud SQL |
| MariaDB | Database | connector-mysql | **You install it** (MariaDB Connector/J 3.x or 4.x) | MariaDB 10.6 and later, including Amazon RDS for MariaDB and SkySQL |
| SingleStore | Database | connector-mysql | **You install it** (SingleStore JDBC driver 1.x) | SingleStore, self-managed or Helios |
| SQL Server | Database | connector-sqlserver | Included | Microsoft SQL Server 2016 and later, including Amazon RDS for SQL Server |
| Azure SQL Database | Database | connector-sqlserver | Included | Azure SQL Database and Azure SQL Managed Instance, with a SQL sign-in |
| Azure Synapse (dedicated SQL pool) | Database | connector-sqlserver | Included | Azure Synapse dedicated and serverless SQL pools, with a SQL sign-in |
| ClickHouse | Database | connector-clickhouse | Included | ClickHouse and ClickHouse Cloud, over HTTP(S) |
| Snowflake | Database | connector-snowflake | Included | Snowflake accounts, with a password or a key pair |
| Trino | Database | connector-trino | Included | Trino and Starburst clusters, with a password or an access token |
| Databricks | Database | connector-databricks | Included | Databricks SQL warehouses and clusters, with a personal access token or a service principal |
| Amazon Redshift | Database | connector-redshift | Included | Redshift provisioned clusters and Redshift Serverless, with a database user and password |
| Google BigQuery (JDBC) | Database | connector-bigquery-jdbc | Included | BigQuery through Google's open-source JDBC driver, with a service account key or an access token |
| Google Cloud Spanner | Database | connector-spanner | Included | Spanner (GoogleSQL dialect), with a service account key or an access token |
| DuckDB | Database | connector-duckdb | Included | DuckDB database files, and the Parquet, CSV and JSON files beside them, inside a folder the administrator sets |
| OpenSearch | Database | connector-opensearch | Included | OpenSearch indexes as read-only tables, through OpenSearch's SQL plugin |
| Google BigQuery | Native | connector-bigquery | Included | The datasets and tables of one Google Cloud project, with a service account key |
| MongoDB | Native | connector-mongodb | Included | MongoDB collections as tables: nested fields become columns (`address.city`), arrays become JSON text |

Other drivers whose licence keeps them out of Helix (Oracle, SAP HANA, DB2, Teradata and others) work the same way as
MySQL when a connector for them is installed: you supply the driver.

### What a connector can do

The connector's form starts with its description and a line **Can: …** that lists what it can do:

| Word in "Can:" | Meaning |
| --- | --- |
| read | Read tables into reports and datasets. |
| write | Write rows into tables. |
| replace tables | Replace a table's rows in one transaction. |
| update or insert | Update rows by key, and insert the others. |
| bulk load | Load many rows at once. |
| run filters in the source | Filters run in the database, not in Helix. |
| browse | List schemas and tables. |
| SQL | Run SQL queries. |
| test the connection | Test before saving. |
| transactions | Group changes in transactions. |

Helix offers only what the connector says it can do. For example, a dataset can write to OpenSearch only if it can
write, which it can't.

### Make a connection with a database connector

1. Choose **New database connection**, then the connector's type under **Connector plugins**.
2. Fill in the form. It is built from the connector:
   - its basic settings first (such as **Host**, **Port** and **Database**);
   - then **Sign-in**: the user, password, token or key. Some connectors offer several sign-in methods, such as
     Snowflake's **Sign-in** choice of `snowflake` (user and password) or `snowflake_jwt` (key pair);
   - the switch **Usable by workers**;
   - then **Advanced settings**, folded away: TLS, timeouts, application name and the like.

   A setting marked `*` is required. A setting that depends on another appears only when it applies, for example
   **CA certificate** appears only when **TLS** is `verify-ca` or `verify-full`. Defaults are filled in, so what you see
   is what is saved. A list setting that isn't required can be left at **Not set**.
3. **Test connection**, then **Create connection**.

Secret settings (passwords, tokens, private keys, key files) are stored encrypted on the server and never shown again.
When you edit the connection, a secret field says **Saved. Leave blank to keep it.** If you change where the connection
goes (host, account, endpoint or user), type the secret again: a saved secret is never sent to another place. Secrets
reach the driver as connection properties, never inside the address, so they can't appear in a logged URL.

**Usable by workers** is on by default. With it on, Tray and Carte workers and the PDI designer may use this connection
for pipelines run by people who can use it. Turn it off to keep the connection on the server only. Pipelines run by
workers can change data with it: for real read-only access, use a read-only database account.

### Settings of each connector

The settings below are those of the current connector versions. Settings not listed under "Advanced" are on the main
form. Each connector's own document in the `helix-connectors` repository (`docs/<connector>.md`) has more detail.

**PostgreSQL, CockroachDB, AlloyDB and Greenplum**

- **Host**, **Port** (5432; CockroachDB 26257), **Database**, **User**, **Password**.
- Advanced: **TLS** (`disable`, `prefer`, `require`, `verify-ca`, `verify-full`; default `require`). `verify-full`
  checks the server's certificate and name: use it for databases outside your own network. **CA certificate** (for
  `verify-ca` and `verify-full`), **Connect timeout** (10 s), **Sign-in timeout** (10 s), **Default schema**,
  **Application name** (`Helix`, shown to the database administrator in `pg_stat_activity`).

**MySQL, MariaDB and SingleStore**

- **Host**, **Port** (3306), **Database**, **User**, **Password**.
- Advanced: **TLS**. MySQL: `DISABLED`, `PREFERRED`, `REQUIRED` (default: encrypts but doesn't check the certificate),
  `VERIFY_CA`, `VERIFY_IDENTITY` (checks the certificate and name; use it for databases outside your own network).
  MariaDB and SingleStore: `disable`, `trust`, `verify-ca`, `verify-full` (default). **Connect timeout** (10,000 ms),
  **Batch inserts** (on: much faster writes). MySQL also has **Allow public key retrieval** (needed only to sign in
  without TLS to an account using `caching_sha2_password`; leave it off with TLS) and **Server time zone**.
- Only these settings reach the driver. A connection can't turn on other driver options.

**SQL Server, Azure SQL Database and Azure Synapse**

- **Host**, **Port** (1433), **Database**, **User**, **Password** (a SQL sign-in).
- Advanced: **Encryption** (`true`: TLS with the certificate checked, the default; `strict`: TDS 8.0 TLS; `false`:
  only the sign-in is encrypted), **Trust the server's certificate without checking** (only for test servers with a
  self-signed certificate), **Host name in the certificate**, **Sign-in timeout** (10 s), **Application name**.

**ClickHouse**

- **Host**, **Port** (8123; 8443 with TLS and for ClickHouse Cloud), **Database** (`default`), **User** (`default`),
  **Password**.
- Advanced: **Use TLS** (off; turn it on for ClickHouse Cloud and port 8443), **Certificate check** (`strict` or
  `none`, only for test servers), **CA certificate**, **Connect timeout** (10,000 ms), **Read timeout** (15,000 ms; a
  long query stays alive, because the server reports progress every 5 seconds), **Application name**.

**Snowflake**

- **Account host** (for example `myorg-myaccount.snowflakecomputing.com`), **Port** (443), **Database**,
  **Warehouse** (empty: the user's default), **Schema**, **Role** (empty: the user's default role).
- Sign-in: **User**, then **Sign-in** `snowflake` with **Password**, or `snowflake_jwt` with **Private key (PEM or
  Base64)** and **Private key passphrase**.
- Advanced: **Sign-in timeout** (30 s), **Network timeout** (0: as long as a query runs), **Result format** (`JSON`,
  or `ARROW`, faster for large results but it needs a Java option on the server; ask your administrator).

**Trino**

- **Host** (the coordinator), **Port** (443, or 8443 on many self-run clusters), **Catalog** (such as `hive`,
  `iceberg` or `postgresql`), **Schema**, **TLS** (on; Trino accepts a password or token only over TLS).
- Sign-in: **User**, and a **Password** or an **Access token**.
- Advanced: **CA certificate (PEM)** for a private authority, **Certificate check** (`FULL` checks the host name too,
  `CA` only the issuer), **Source name** (`helix`, how queries show in Trino's UI and resource groups), **Connect
  timeout** (`15s`).

**Databricks**

- **Workspace host**, **Port** (443), **HTTP path** (the SQL warehouse's or cluster's, such as
  `/sql/1.0/warehouses/abc123def456`), **Catalog** (Unity Catalog; empty: the workspace default), **Schema**
  (`default`).
- Sign-in: **User** `token` with a **Personal access token**, or a **Service principal client id** and **Service
  principal secret**.
- Advanced: **Socket timeout** (900 s).

**Amazon Redshift**

- **Host**, **Port** (5439), **Database**, **User**, **Password**. IAM sign-in isn't offered in this version.
- Advanced: **Use TLS** (on), **TLS check** (empty: checks the certificate, `verify-ca`; `verify-full` also checks the
  name), **Sign-in timeout** (10 s), **Read timeout** (0: as long as a query runs), **Application name**.

**Google BigQuery (JDBC)**

- **Project ID** (the project that runs and pays for the queries), **Default dataset**.
- Sign-in: **Service account key (JSON)** (a service account with BigQuery Data Viewer and Job User, and Data Editor
  to write) or an **Access token**.
- Advanced: **Endpoint host** and **Port** (Google's, `bigquery.googleapis.com:443`), **Other projects to browse**,
  **Location** (such as `EU`), **Most bytes a query may bill** (a query that would bill more fails instead of running;
  empty: no limit), **Network timeout** (30 s), **TLS**.

**Google Cloud Spanner**

- **Project ID**, **Instance**, **Database**.
- Sign-in: **Service account key (JSON)** (Cloud Spanner Database Reader, and Database User to write) or an **Access
  token**.
- Advanced: **Database role** (for fine-grained access control), **Endpoint host** and **Port**, **Connect timeout**
  (15 s), **TLS**.

**DuckDB**

- **Database file**: a path inside the DuckDB folder the administrator set, such as `sales/sales.duckdb`. The file is
  made when it isn't there. **Files folder**: a folder inside the DuckDB folder whose Parquet, CSV and JSON files the
  connection may read and write with SQL; empty means only the database file.
- Advanced: **Access** (`automatic`, or `read_only`: the connection can't change the database file), **Memory limit**
  (`1GB`; larger queries spill to disk next to the database file), **Threads** (4).

**OpenSearch** (read only)

- **Host**, **Port** (9200), **User** (with read access to the indexes and the SQL plugin's permission), **Password**.
- Advanced: **TLS (https)** (on), **CA certificate (PEM)**, **Path** (only behind a proxy that serves OpenSearch under a
  path), **Connect timeout** (15 s).

**Google BigQuery** (native connector connection)

- **Project ID**, **Dataset** (empty: every dataset the key may see), **Service account key (JSON)**.
- Advanced: **Location**, **Most bytes a query may bill**, **Emulator address (tests only)**.

**MongoDB** (native connector connection)

- **Hosts** (one host, or replica set members separated by commas; with DNS seed list on, the cluster's name),
  **Port** (27017), **Database** (empty: every database the user may read), **User**, **Password**, **Authentication
  database** (`admin`).
- Advanced: **DNS seed list (mongodb+srv)** (on for MongoDB Atlas; turns TLS on), **TLS** (on), **Replica set**,
  **Read from** (`primary`, `primaryPreferred`, `secondary`, `secondaryPreferred`, `nearest`; writes always go to the
  primary), **Documents sampled for columns** (1,000; used when a collection has no `$jsonSchema` validator).

### When a connector is missing or waits for its driver

- **Not installed.** If the plugin of a connection's connector is turned off or removed, the connection stays with all
  its settings. Its form says "This connection's connector isn't installed on the server. Install its plugin to test,
  change or use it." Nothing can test, change or use it until the plugin is back.
- **Driver needed.** A connector whose driver you supply is listed as "MySQL (driver needed)" and can't be chosen. Under
  the list, "Needs a driver that an administrator installs first: MySQL", with a link **Get MySQL Connector/J** to the
  vendor's page. A saved connection of that type says "MySQL needs a driver that an administrator installs (MySQL
  Connector/J). The connection's settings are kept; it works again once the driver is installed and the server
  restarted."

### Drivers that Helix doesn't ship

Some drivers can't be shipped with Helix because of their licence, for example MySQL Connector/J (GPL) and MariaDB
Connector/J (LGPL). Their connectors say that the customer supplies the driver. The server never downloads a driver by
itself. An administrator with **Manage Plugins** installs it:

1. Download the driver from the vendor's page.

   | Connector | File | Accepted builds | Vendor page |
   | --- | --- | --- | --- |
   | MySQL | `mysql-connector-j-*.jar` | 8.0.33 and later, before 27 | https://dev.mysql.com/downloads/connector/j/ |
   | MariaDB | `mariadb-java-client-*.jar` | 3.x and 4.x | https://mariadb.com/downloads/connectors/ |
   | SingleStore | `singlestore-jdbc-client-*.jar` | 1.x | https://github.com/memsql/S2-JDBC-Connector/releases |

   MonetDB's driver (`monetdb-jdbc-*.jar`, https://www.monetdb.org/downloads/Java/) is customer-installed too: Helix
   1.0 shipped it in the server, Helix 1.1 doesn't. There is no MonetDB connector yet, so it can't be uploaded here
   until one exists. A saved MonetDB connection is kept with its settings and says "The connection [ <name> ] needs the
   JDBC driver nl.cwi.monetdb.jdbc.MonetDriver, which isn't installed on this server".

2. Open **Administration › Plugins › Connector drivers**. Each connector that needs a driver is listed with
   **Expects:** (the file names), **Accepts versions …** or **Accepts … known builds**, and **Vendor download page**. Its
   state is **Waiting for its driver** or **In use**.
3. Choose **Upload driver** and pick the jar. The server checks it before it keeps it: the name must match one it
   expects, the build must be one the connector accepts (by its checksum or by the version in its manifest), it may be
   up to 256 MB, and no file of that name may be there already. The check only reads the jar; none of its code runs.
   - Kept: "Added mysql-connector-j-9.1.0.jar. It is used from the next start of the server."
   - Refused: "mysql-connector-j-5.1.49.jar wasn't kept: …", with the reason, such as a version the connector doesn't
     accept.
4. Restart the server. The connector loads, and its type can be chosen.

Other ways to install a driver:

- **Command line:** `helix-plugins --server pentaho-solutions/system driver add mysql mysql-connector-j-9.1.0.jar`.
  `driver list`, `replace`, `rollback` and `remove` change it later.
- **By hand:** copy the jar into `pentaho-solutions/system/connector-drivers/<connector id>/`, such as
  `connector-drivers/mysql/`. The same check runs at every start; a jar that fails it isn't used.

A driver stays outside the connector package, so it survives an upgrade of the connector and of Helix, as long as the
new version still accepts it. Tray and Carte workers get a driver from the Helix server they are registered with, for
connections that are usable by workers; check that the vendor's licence covers the machines you run it on. The
Plugin Manager's guides (`helix-plugin-core`, `docs/connector-admin-guide.md` and `docs/admin-guide.md`) describe
installing, upgrading and removing connector plugins.

## Connector connections

The **Connector connections** card is at the bottom of the **Databases and models** tab. It holds the connections of
native connectors: "Connections to sources that connector plugins reach without a database driver, such as web APIs and
file stores. Datasets read from them and write to them as those they're shared with."

You see the card when you have Manage Data Sources and Create Content, and the server has a native connector or a
connection already. If no native connector is installed, it says "No connector plugin of this kind is installed.
Install one in Administration › Plugins."

### Add or change a connector connection

1. Choose **New connector connection**, or **Edit** on a connection.
2. Fill in:
   - **Name**: up to 64 letters, digits, spaces, `_`, `.` or `-`, starting with a letter or digit. It must be unique
     (ignoring case). A connection can't be renamed while datasets read from it.
   - **Connector**: the native connector. The form below it comes from the connector, as for
     [database connectors](#make-a-connection-with-a-database-connector).
   - Secrets: "Secrets are stored encrypted and never shown again: a set one shows as Set." A saved secret shows **Set.
     Leave blank to keep it.** **Remove** takes it away when you save ("Removed when you save"). If you change where the
     connection goes, the server asks for the secrets again: "must be entered again, because the connection's settings
     change".
   - **Usable by workers**: on by default. Tray and Carte workers and the PDI designer may use this connection in
     Connector input and Connector output steps of pipelines run by people it is shared with. Turn it off to keep the
     connection on the server only.
   - **Shared with**: add a role or a user with **Add a role or user**, and tick **Read** and **Write** for each.
     "Read lets datasets load from it; Write lets datasets write their rows to it. Only those you list can use it." With
     no one listed: "Not shared: only you can manage it, and no dataset can use it." Up to 200 shares.
3. **Test** tries the settings as typed (with a 15-second limit) and saves nothing: "Connected." or "Couldn't connect:
   …" with a short reason that holds no secret.
4. **Save**. "Saved connector connection "Orders store"".

![Editing a connector connection](images/connector-connection.png)

The card lists each connection with its connector and "Shared with role Analysts (Read, Write); …", or **Not shared**.
A connection whose connector is gone is marked **not installed**: "This connection's connector isn't installed. Install
its plugin to test, change or use it."

### Delete a connector connection

**Delete** asks "Delete "Orders store"?": "Datasets that read from it or write to it will stop loading." If datasets
read from it, the dialog lists them under **Used by** and asks again: "2 datasets read from it. Delete it anyway?"
Choose **Delete anyway** to go on.

### How datasets use it

A dataset reads from a connector connection (see [File sources](#file-sources)) and can write its rows to one after
each load (see [Write the rows to a connector table](#write-the-rows-to-a-connector-table)). The check is made against
the dataset's **owner**, with the owner's roles at the time of each load. If the owner loses the share, loads fail with
"The dataset "Orders" can't be loaded: its owner, alice, may no longer use the connector connection "Orders store". An
administrator can share it with them again, …".

## Datasets

**Datasets** lists every dataset you can see: yours, those shared with you, and, for administrators, all of them.
Certified datasets come first, then the others by name. The list reads itself again every 30 seconds.

![The Datasets page](images/datasets.png)

At the top:

- **Search by name, description or owner.**
- Filters: **Source** (**File**, **SQL query**, **Database tables**), **Owner**, and **Status** (**Published**, **Not
  published**, **Certified**, **Refresh failed**).
- **Import** loads a dataset that was exported. See [Export and import](#export-and-import).
- **New dataset** starts the editor.

Each dataset shows its name and badges, its description, and its source, owner and when it changed:

| Badge | Meaning |
| --- | --- |
| **Published** | Reports and analyses can use it. The tooltip names the model it was published as. |
| **Not published** | A draft: saved, but no report can use it yet. |
| **Certified** | Someone with Certify Datasets marked it as trusted. The tooltip says who, when, and their note. |
| **Independent model** | Its published model was made independent in Studio Models: publishing no longer replaces it. See [Lineage](#lineage). |
| **Upgraded** | It was upgraded from a Data Source Wizard source. |
| **Refresh failed** | The last load failed, so reports show older data. The line under it says when and why: "The scheduled refresh failed on …, so reports show older data: …". It stays until a load succeeds. |

Each row has **Edit** and **Share**, and a **More actions** menu (**…**) with:

- **Versions**, **Lineage**, and for file datasets **Refresh data…**;
- **Change owner…** and **Certify…**;
- **Export definition**, and for upgraded datasets **Download the wizard source**;
- **Delete…**.

![The More actions menu of a dataset](images/dataset-menu.png)
## Creating a dataset

**New dataset** walks through four steps: **Source**, **Columns**, **Model** and **Publish**. **Next** and **Back** move
between them. The dataset is saved as a draft as soon as its source is previewed, so you can leave and come back.

![Step 1 of a new dataset: choosing the source](images/dataset-new.png)

### Step 1: Source

1. **Name**: required, up to 200 characters. The dataset's id is made from it (letters, digits and dashes, up to 60
   characters) and never changes. A name already used by another dataset is refused: "A dataset named "Orders" already
   exists. Give this one another name." If you have a draft of that name, the editor goes on with it instead: "Went on
   with your draft "Orders" instead of saving another with the same name."
2. **Description**: optional. People see it when they choose data for a report.
3. **Where does the data come from?**
   - **File**: a CSV, Excel, Parquet or JSON file, loaded into a table on the server. See [File sources](#file-sources).
   - **SQL query**: one SELECT query on a database connection. See [SQL query sources](#sql-query-sources).
   - **Database tables**: one or more tables or views on a database connection. See
     [Database table sources](#database-table-sources).
4. Choose **Preview data**. The server reads the source and shows its first rows on the Columns step. For a new dataset
   this saves the draft ("The dataset is saved as a draft as soon as its source is previewed").

#### File sources

**Where the file comes from** offers:

| Choice | What it does |
| --- | --- |
| **Upload a file** | A file from your computer. |
| **Cloud storage** | The newest matching file in a folder of a VFS connection shared with you. |
| **REST API** | What a REST API answers, through an API connection. Its format is JSON. |
| **Pipeline (transformation)** | The rows of one step of a PDI transformation in the repository. Administrators only. |
| **Connector connection** | A table of a connector connection shared with the dataset's owner for Read. Offered when one is. |

**Upload a file**

- **CSV, Excel, Parquet or JSON file**: `.csv` or `.txt` (CSV), `.xlsx` (Excel workbook), `.parquet` or `.json`. The
  format follows the file's extension. Old Excel files (`.xls`) aren't read: save them as an Excel Workbook (`.xlsx`).
  The largest file is 500 MB unless an administrator changes it.
- **The first row holds the column names**: on by default. Turn it off when the file has no header; the columns are
  then numbered. Parquet files name their columns themselves, so the box isn't shown for them.
- CSV only: **Separator** (**Detect**, **Comma (,)**, **Semicolon (;)**, **Tab**, **Pipe (|)**) and **Encoding**
  (**Detect**, UTF-8, ISO-8859-1, windows-1252, UTF-16). Detect is the default for both.
- Excel only: after the preview, **Sheet** chooses the sheet (the first one at first) and **Table starts at row** skips
  titles or notes above the table. **Preview again** applies them. Dates read as `yyyy-MM-dd` (with `HH:mm:ss` when they
  have a time), numbers without grouping, everything else as Excel shows it. Empty rows are skipped.
- JSON only: **Rows** says where the rows are. Empty means the whole document, an array of records or one record.
  `data.items[*]` takes each element of that array. `orders[*].lines[*]` makes a row per line, with its order's own
  fields as `orders.<field>` columns. Nested objects become `a.b` columns, arrays of values one comma-separated text,
  and arrays of records JSON text.
- When you edit a file dataset, the form says "Current file: orders.csv. Choose another file to replace it."

**Cloud storage**

- **Storage connection**: a VFS connection an administrator shared with you for Read. If none is: "No VFS connection is
  shared with you yet. Ask an administrator to share one."
- **Folder**: a folder under the connection's root, such as `sales/daily`; empty for the root. **Folders** lets you
  browse (**Up one folder**, **Root**). You can't go above the connection's root, and `..` isn't allowed.
- **File names**: which files to consider, such as `orders-*.csv`, with up to 10 wildcards (`*` and `?`). Empty means
  any file. The newest match is read. **Files found** lists the matches: "3 files match; the newest is read:
  orders-2026-12-01.csv".
- **Scheduled reloads load only when a newer file has arrived**: when on, a scheduled reload skips the load if no newer
  file came.

**REST API**

- **API connection**: one an administrator added. If there is none: "No API connections yet: an administrator adds
  them in Administration › Settings." (They are now under Administration › Data & pipelines › Connections.)
- **Path**: the path and query under the connection's address, such as `/v1/orders?status=open`. The connection's
  address and sign-in headers stay on the server; a dataset only names the path.
- **Rows**: where the rows are in the answer, as for JSON files.
- The server waits up to 2 minutes for the answer, follows no redirects, and accepts an answer up to the upload limit.

**Pipeline (transformation)** (administrators only)

Running a transformation runs code on the server, so only administrators choose a dataset's transformation, its step
and its parameters.

- **Transformation**: its path in the repository, such as `/public/etl/orders.ktr`. It must be in the folder an
  administrator set for datasets' transformations (by default `/public/datasets/transformations`).
- **Step**: the step whose output rows become the dataset's rows.
- **Parameters**: a value for each of the transformation's parameters.
- **How reports read it**:
  - **Run on each load** (the default): each load runs the transformation and copies its rows into a staging table;
    reports read that copy.
  - **Live, through a data service**: nothing is copied. Each report query runs the transformation through PDI Data
    Services and reads its current rows. It needs the PDI Data Services plugin on the server and a **Data Services
    connection** to this server. A live data service runs the transformation with its parameters' defaults, and a live
    dataset can't be reloaded on a schedule.
- The transformation runs as the version an administrator saved. If it changes later, loads stop until an
  administrator reviews it and saves the dataset again. Steps that run code (such as JavaScript or User Defined Java
  Class) are refused unless an administrator allowed them. The last runs' logs are kept: **Transformation run log** in
  the dataset's history opens one.

**Connector connection**

- **Connection**: a connector connection shared with the dataset's owner for Read. If none is: "No connector connection
  is shared with you for reading yet. Ask whoever manages data sources to share one."
- **Table**: the table, collection or index to read. The list shows up to 5,000, with their columns.
- The rows are copied into a staging table on each load, as for a file.

#### SQL query sources

- **Connection**: a database connection. If there is none: "No database connections yet. Add one under Data sources."
- **Query**: one read-only query. It runs with a 30-second limit.

The query must be exactly one `SELECT`, `WITH … SELECT` or `VALUES` statement. The server refuses anything else and
says why, for example:

- "The SQL must be a single statement; remove everything after the semicolon"
- "The SQL must be a query (SELECT, WITH or VALUES), not an INSERT statement"
- "The SQL can only read data; INTO is not allowed"
- "The SQL has a nested comment; databases read those differently"
- "The SQL has a backslash inside quotes; databases disagree on what it means, so write it another way"
- "The SQL has a MySQL executable comment (/*!); remove it"

The query also runs on a read-only connection, inside a transaction that is rolled back, with a time limit and a row
limit. A query that takes longer than 30 seconds is stopped: "The database took longer than 30 seconds and the query
was stopped".

#### Database table sources

- **Connection**: a database connection.
- **Tables**: choose one or more tables or views. **Filter tables** narrows the list by name. The list shows up to 5,000
  tables ("Only the first 5,000 tables are listed. Filter to find others among them."). If the server can't list them,
  type the names instead, separated by commas, with `schema.table` where needed.
- **Use a table again under another name**: for a table in several roles, such as a date table used for both the order
  date and the ship date. Each name joins and becomes a dimension of its own. Names use letters, digits and
  underscores and don't start with a digit. A word SQL reserves is refused: "SQL reserves this word; choose another
  name, such as ORDER_DATE rather than ORDER".

Datasets can't read the server's own databases (its repository, scheduler, audit or staging data), whatever
connection reaches them: "The connection "hibernate" reaches one of the server's own databases …, which datasets can't
read. Choose another connection."

### Step 2: Columns

![The Columns step, with the Profile column](images/dataset-columns.png)

"Choose the columns to keep, and how they are labelled and typed." **First rows** shows the source's first rows ("The
source has more rows than shown." when there are more). For several tables, each table has its own grid.

For each column:

| Field | What it does |
| --- | --- |
| **Keep** | Untick to leave the column out of the dataset. Left-out columns are remembered, so they stay out when the source changes, and aren't offered as new. At least one column must be kept: "Keep at least one column." |
| **Column** | The source's name for it. |
| **Label** | The name report authors see. Empty: the column's name. |
| **Type** | **Text**, **Whole number**, **Decimal**, **Yes/no**, **Date** or **Date and time**. The server guesses from the first 100 rows of a file, or from the database's own types. A year-and-month column (such as `2026-01`) is kept as text, which sorts in date order. |
| **Hidden** | Hide the column from report authors. It stays in the dataset, for joins, calculations and row security. |
| **Describe** | A **Description**, **Other names** (synonyms people use, comma separated) and a **Format**. |
| **Profile** | What the values look like. See below. |

**Profile.** For each column the server reads up to 100,000 rows of a file (a sample of up to 1,000 rows for SQL and
tables) and shows:

- the share of empty values ("12% empty"), the number of distinct values ("1,204 distinct", or "10,000+ distinct" when
  there are more than it counts), the range ("1 to 980") or text lengths ("3–40 characters"), and a small histogram;
- what to check, if anything:

  | Problem | Shown when |
  | --- | --- |
  | Every value is empty | No value at all. |
  | Mostly empty: 63% of values | More than half the values are empty. |
  | 4% of values don't read as Whole number, such as "n/a" (line 214) | Some values don't fit the column's type. File examples give their line number, header included. |
  | Mostly numbers, but 2% aren't, such as "—" | A text column whose values are 80% or more numbers: often numbers stored as text. |
  | Every value is "EUR" | A mostly filled column with one value only. |

If profiling fails, the cell says "Couldn't profile".

**Calculated columns** are worked out on each row from the columns of one table. **Add a calculated column**, then give
a name (letters, digits and underscores, not starting with a digit), a label, an expression and a type. Column names go
in square brackets and text in single quotes, for example `[Price] * [Quantity]` or `IF([Country] = 'US', 'Domestic',
'Abroad')`. You can use `+ - * /`, `= <> < > <= >=`, `AND`, `OR`, `NOT`, `IF(condition, then, else)` and
`COALESCE(a, b)`. Dividing by zero gives an empty value.

**When the source changed.** If you edit a dataset and its source no longer has columns the dataset uses, **The source
changed** lists them, each with what uses it ("Used by dimension "Region"", or "Not used in the model"). For each,
choose the column it became, so that its label, format and place in the model carry over, or **Remove from the
dataset**. Likely renames are suggested ("REGION_NAME (looks renamed)"); **Use the suggested renames** takes them all.
Renames are never applied for you. Until each is decided, "Choose what became of each column that is no longer in the
source." New columns are marked **New**, renamed ones "Was …" and retyped ones "Was Whole number".

### Step 3: Model

![The Model step: measures, row rules and What reports will see](images/dataset-model.png)

"Choose what people slice by (dimensions) and total (measures) in analyses. Reports offer every kept column either
way."

- **Start from the suggestion** fills in dimensions and measures the server suggests.
- **Dimensions**: what results are broken down by. Each has a name and **Levels**: several levels make a drill path, top
  level first, such as Year then Month. Levels come from one table, or from tables joined one after another. **Time**
  marks a time dimension: time functions in analyses work when the levels' columns are named after years, quarters,
  months, weeks or days, or the last level is a date. Otherwise it is published as a plain dimension, with a note.
- **Measures**: numbers that are totalled, counted or averaged. Each has a name, a **Column**, a **Total** (**Sum**,
  **Count**, **Count distinct**, **Average**, **Minimum**, **Maximum**) and a **Format**. Only numbers can be summed or
  averaged, and measures come from the fact table. **Add a calculated measure** works out a measure from the others'
  totals, such as `[Profit] / [Sales]`.
- With no measures: "No measures: the dataset can be used in reports, but there's nothing to analyse."

**Joins** (for several tables) say how the tables fit together. The **Fact table** holds what is totalled. Every other
table is looked up from it, or from a table that is (a snowflake). For each table choose the table it is looked up
from, its column, the column it matches, and **Keep rows without a match** (an outer join) or not (matching rows only).
The **Join diagram** shows the same joins; choose a table there to edit its join. **Suggest joins** proposes joins from
the database's foreign keys, or from columns named like another table's key; **Use** takes one. Suggestions need the
dataset to be saved first. The editor checks that each table is joined once, that every table is reached from the fact
table, and that no tables join in a circle.

**Modeling assistant.** When an administrator turned it on, **Suggest** proposes column types, measures, dimensions,
descriptions and joins. Each suggestion shows what it is (**Type**, **Measure**, **Dimension**, **Description**,
**Join**); **Accept**, **Dismiss** or **Accept all** them. Nothing is applied without you. The panel says where
suggestions come from: from rules on the server only ("Nothing is sent anywhere"), or from a language model, in which
case "column names, types, simple statistics and up to three values you may see are sent" to the named service. Until
a file is loaded, example values come from its first 1,000 rows.

The service is the one AI provider an administrator sets under **Administration › AI providers**, the same one Studio
Pipelines and Studio Dashboards use; Datasets has no provider setting of its own, only its on/off switch. Without an AI
provider the panel says "Using the built-in rules" and that descriptions from an AI model are off; an administrator gets
a **Set up an AI provider** link, anyone else is told an administrator can turn them on. When the rules find nothing,
the panel says what they look for (field types the values contradict, measures for numbers that aren't IDs, time and
place dimensions from columns named for them, categories to slice by, joins between tables) and that they don't change
what the model already has.

**What reports will see** previews the model as you change it, from the draft: the kept columns as reports list them,
and the measures as reports and analyses total them, by a level you choose (**By**) or as an **Overall total**. It
shows up to the first 100 rows ("The first 100 rows; there are more."), and says "Updated in 240 ms". For a file not
loaded yet, it reads the file's first 1,000 rows ("From the file's first 1,000 rows; save to see all."). It waits while
something above needs fixing: "Fix the joins above to see what reports will show." With row security rules,
administrators can choose **Preview as role** to see the rows a member of that role would see.

### Step 4: Publish

![The Publish step](images/dataset-publish.png)

**Who sees which rows** sets row-level security. "For reports: each person sees only the rows a rule grants them;
anyone no rule names sees none." With no rules, everyone who can use the dataset sees every row. **Add a rule**, then:

- **Who**: a **Role**, a **User**, or **Everyone, by their attribute**.
- **Which rows**: **Rows where** a column has one of the listed values (comma separated), **Rows matching their
  attribute** (a session attribute such as `region`), or **All rows**.

A dataset with rules isn't offered to analyses: its model is published for reports only, because a cube would show
every row. A rule on a user attribute needs that attribute in every user's session; without it a user sees no rows.

The summary shows the columns kept ("12 columns kept of 15") and the model ("2 dimensions, 3 measures"). Then:

- **Publish** saves the dataset and makes it a data source for analyses and reports. Publishing again replaces it;
  reports built on it keep working. Each publish is kept as a version, with the optional note **What changed**.
- **Save as draft** keeps your changes without publishing them: reports go on using the last published version, if
  any. For a file dataset, it loads the file too.

When it is published: "Published as "Orders"", then "Choose it as a data source in analyses and reports." (or, without
measures, "Choose it as a data source in reports. Add a measure to explore it in an analysis."). Notes, if any, are
listed under **Published with notes**.

If the change removes fields or measures that saved reports use, a dialog says "Publishing this breaks 2 reports",
lists them with what each loses, and offers **Publish anyway** or going back.

### Loading a file

A file dataset is loaded into a table on the staging database when you save it ("This can take a while for large
files."). While it loads: "Checked 120,000 rows, loaded 118,000…". **Stop loading** stops it: "Loading stopped. The
columns are saved; the file wasn't loaded." When it is done: "Loaded 250,000 rows. Ready for reports."

A load writes into a new table and switches to it only when the load succeeds, so reports never see a half-loaded
table. A load can finish **Loaded with notes**, for example:

- Column "amount" has 12 value(s) that aren't numbers (first: line 3,021, "n/a"); they were loaded as empty
- Column "zip" was detected as INTEGER but line 4,410 has "02134-1"; it was loaded as text
- 3 line(s) had more values than the 8 columns detected; the extra values were left out

Up to 20 notes are listed.

## Working with a dataset

### Edit

**Edit** (or a click on the name) opens the dataset in the editor, at its current state. Editing a published dataset
keeps your model work when the source changes: renamed columns, formats and calculations are carried over wherever the
columns still exist. Changes reach reports when you publish again.

![Editing a dataset whose source is a SQL query](images/dataset-edit.png)

If someone else saved the dataset after you opened it, saving fails with "Someone else changed this dataset. Reload it
and try again." Reload and make your change again.

### Share

![Sharing a dataset](images/dataset-share.png)

**Share** says who can use the dataset. "The owner and administrators can always see and change it."

- **Everyone who can use datasets** (the default).
- **Only the users and roles listed**: add each user or role with **Can use** or **Can change**. Up to 500 entries.

**Can use** lets people see the dataset and build reports on it. **Can change** also lets people with Manage Data
Sources and Create Content edit, load and publish it. Only the owner or an administrator can change the sharing.

Reports follow the sharing: the published model is published again with the new access. If that fails, the sharing
goes back to what it was: "The sharing was not changed: the published dataset could not be updated to match (…)".

### Owner and certification

![Certifying a dataset](images/dataset-certify.png)

**Change owner…** shows the owner. "The owner can change and share the dataset. The owner or an administrator can hand
it to someone else." Type the **New owner** and choose **Hand over**: ""Orders" now belongs to bob". The owner matters
for sources that are shared with people, such as connector connections and VFS connections: loads run with the owner's
access.

**Certify…** marks the dataset as trusted, with a **Note** (what was checked, and against what; up to 500 characters).
**Certify again** renews it, **Withdraw certification** removes it. Only people with Certify Datasets can do this;
others see "Only people with the Certify Datasets permission can certify datasets." Certified datasets are listed first.

"Changing the dataset's source, columns, model or joins withdraws its certification." Row security changes withdraw it
too.

### Refresh data

![Refreshing a file dataset](images/dataset-refresh.png)

**Refresh data…** (file datasets) loads new data. "Reports read it as soon as a load finishes." The sheet shows which
files the dataset was loaded from.

- **New data**: choose a **File** and **How**:
  - **Add to the data**: loads the file after the files already loaded.
  - **Replace the data**: loads only this file; the files loaded before are discarded.

  "The file needs the dataset's columns, with values that fit their types. If one doesn't fit, nothing changes." A
  file that doesn't match is refused with what doesn't fit: "The file's columns don't match the dataset's: column
  "region" is missing". **Load file** loads it: "Loaded 1,200 rows into "Orders"".
- **Load the files again** reads the files already loaded again, as a schedule does. For cloud storage it fetches the
  newest file; for a REST API, the API's answer; for a transformation, a new run.
- A dataset must be loaded once from its editor before it can be refreshed: "Load the dataset once from its editor
  before refreshing it."

**Schedule** reloads the files on a schedule: daily at a time, weekly, monthly, or a cron expression, in a time zone.
**Schedule…** adds one, **Change schedule** changes it and **Stop scheduling** removes it. The schedule shows on the
**Schedules** page, where it can be paused ("Paused on the Schedules page."). The sheet shows "Scheduled: Every day at
06:00. Next …".

**History** lists the loads: when, how (**Loaded**, **Replaced**, **Added**, **Written to the connector table**), **by
user** or **on schedule**, the rows and the time taken, and whether reports were updated ("reports updated", or
"reports still read the previous data"). A failed load is marked **Failed**, with its reason, and the dataset gets the
**Refresh failed** badge.

### Write the rows to a connector table

A file dataset can also write its rows to a table through a connector connection shared with the owner for Write. In
the editor, under **Write the rows to a connector table**:

- **Connector connection**, **Schema** (empty for the connector's default), **Table** (an existing table, or a new one
  the connector creates).
- **How to write**: **Add the rows**, or **Replace the table's rows** in one transaction ("anyone reading the table sees
  the old rows or the new ones, never half"). Replace is offered only when the connector can do it.
- **Write after each load, scheduled loads included.**

**Refresh data…** then offers **Write to orders now**. Each write is listed in the history.

### Versions

![The versions of a dataset](images/dataset-versions.png)

**Versions** lists each publish: its number, who published it, when and why ("Published now" marks the current one).
**What changed** compares two versions, or one with **The dataset now**, by name, description, source, columns,
dimensions, measures, joins and row rules. **Restore** publishes an earlier version again, as a new version, with an
optional note: its fields, model, joins and row rules come back. Reports keep working, and a loaded file keeps its
current data.

### Lineage

![The lineage of a dataset](images/dataset-lineage.png)

**Lineage** shows "What feeds this dataset, and the reports that use what it published":

- **Feeds it**: the source, connection, tables or file, the staging table it was loaded into, the schedule, and what it
  was upgraded from. **Advanced: internal names** shows the published model names.
- **Published as**: the models it published.
- **Independent of it**: models made independent in Studio Models. "Publishing leaves them as they are, so changes made
  there last." **Give back to the dataset** undoes that: the next publish replaces them, and the changes made in Models
  are lost then.
- **Reports that use it**: the reports, analyses and dashboards that use the dataset, including those that show
  another report that uses it. Reports are scanned every night; **Scan now** scans at once. Reports you can't open are
  counted, not named.

### Export and import

**Export definition** downloads the dataset as `<id>-dataset.zip`, to review in Git or to move to another server:

| File | What it holds |
| --- | --- |
| `dataset.json` | The definition. Connections are named, never with their passwords. Nothing secret or local to one server. |
| `versions.json` | Its published versions. |
| `<domain>.xmi` | The generated metadata model, for reading and comparing. |
| `<catalog>.mondrian.xml` | The generated Mondrian schema, when there is one. |
| `README.md` | What the files are, and how to import them. |

**Import** at the top of the Datasets page loads an exported zip, or its `dataset.json`, from this server or another.
"Connections are matched by name." The server checks it first and shows:

- "Creates dataset orders." or "Updates dataset orders.", and for a new one "Its 4 published versions come with it.";
- the problems that stop the import, such as "there is no connection named "Sales" on this server; create it first
  (connections are exported by name, never with their passwords)", or ""orders.xmi" is another data source's on this
  server; importing would replace it";
- **What changes**, compared with the dataset on this server, or "Nothing changes: it is the same as here.";
- otherwise "No problems: it can be imported."

![Importing a dataset](images/dataset-import.png)

Tick **Publish it after importing** to publish it as the next version. Then **Import**. A new dataset belongs to you;
an updated one keeps its owner. A file dataset's data isn't exported: upload and load its file after importing. When
it updates a file dataset here, the data loaded here stays.

The package may be up to 64 MB.

### Delete

**Delete…** asks: "Reports and analyses built on this dataset will stop working. A loaded file's staging table is
dropped too." If reports use it, the dialog lists them ("2 reports use this dataset and stop working when it is
deleted.") and offers **Delete anyway**. While the reports are still being scanned, the server says so and asks you to
try again in a minute or confirm.

## Datasets from the Data Source Wizard

![Reviewing a Data Source Wizard source before upgrading it](images/wizard-upgrade.png)

Data sources made with the old Data Source Wizard (an uploaded CSV file, a SQL query, or joined database tables) are
listed under **From the Data Source Wizard** on the Datasets page. They keep working in reports. Each shows its state:
**Ready to upgrade**, **Not upgraded**, **Upgraded** or **Can't be read** (with the reason).

**Review** shows what upgrading does: the dataset it becomes (what it reads, its fields, the model for analyses, and
the names reports use), **What isn't carried over**, and what happens when you publish:

- **Saved reports keep working**: the domain, model and catalog keep their names, and every field and category its id.
- **Saved reports would change**: listed, when something can't be kept.
- **It can't be published yet**: the reason. You can still upgrade it.

**Upgrade to a dataset** makes a dataset you own, with the same names saved reports use. The wizard source is left as
it is: reports keep running on it until you publish the dataset. Publishing replaces the wizard source under the same
names, so saved reports open the dataset from then on. **Download the wizard source** (in the dataset's menu) keeps the
original files available.

## Limits and what happens behind the scenes

| What | Limit or behaviour |
| --- | --- |
| Dataset name | Up to 200 characters. The id is made from it, up to 60 characters, and never changes. |
| Uploaded file | Up to 500 MB (administrators can change it). CSV, `.txt`, `.xlsx`, `.parquet`, `.json`. |
| Rows loaded into one dataset | Up to 10,000,000, from one file or several together. |
| CSV line | Up to 8 MB. |
| Types | Guessed from the first 100 rows of a file. A later value that doesn't fit turns the column into text, with a note; a value that doesn't fit a type you chose is loaded as empty, with a note. |
| Source preview (Preview data) | 100 rows; at most 1,000. |
| SQL query | One read-only statement, 30 seconds, on a read-only connection whose transaction is rolled back. |
| Tables listed | The first 5,000 per connection. |
| Profile | The first 100,000 rows of a file (up to 1,000,000 through the API); a sample of up to 1,000 rows for SQL and tables. Distinct values counted up to 10,000. |
| What reports will see | Up to 100 rows by default (1,000 at most), 15 seconds, up to 20 levels and measures. For a file not yet loaded: its first 1,000 rows, kept up to 30 minutes after the last use. |
| Connection test | 15 seconds; four tests at once, two per user. |
| Connector connection test | 15 seconds. Other connector operations: 5 minutes. |
| REST API answer | 2 minutes; at most the upload limit. |
| Shares | 500 users and roles per dataset; 200 per connector connection. |
| Certification note | 500 characters. |
| Version note | Kept up to 1,000 characters. |
| Import package | 64 MB. |
| Transformation run logs | The last 20 runs per dataset. |
| Lists | The Datasets page reads itself again every 30 seconds. |

Behind the scenes:

- **Drafts.** A new dataset is saved as a draft at its first preview. Drafts aren't published; no report sees them.
- **Uploaded files** are kept on the server, one folder per dataset, so the dataset can be loaded again.
- **Loading** writes a new table and switches to it only when the load succeeds. A failed load changes nothing.
- **Publishing** generates a metadata model (for reports) and, when there are measures and no row rules, a Mondrian
  cube (for analyses), under names that stay the same from publish to publish.
- **Certification** is withdrawn by any change to the source, columns, model, joins or row security.
- **Sharing** is applied to the published model too, so reports follow it.

## Messages and what they mean

This section lists the messages you may see, grouped by where they come from. Text in quotes is what the console shows.
When the server refuses something, the console usually shows its sentence after "Couldn't save:", "Couldn't delete:",
"Couldn't import:" and so on. When there are several problems, it shows the first one and how many more, such as
"(+2)".

### Permissions

| Message | Meaning and what to do |
| --- | --- |
| You don't have permission to see datasets | You need Manage Data Sources (or the data-access view role). |
| You don't have permission to create or change datasets | You need both Manage Data Sources and Create Content. |
| This dataset is shared with you to use, not to change | Ask the owner for **Can change**, or for a copy. |
| Only the dataset's owner or an administrator can change who it is shared with | Ask the owner. |
| Only the owner or an administrator can hand a dataset to someone else | Ask the owner or an administrator. |
| You don't have permission to certify datasets | You need Certify Datasets. |
| This dataset has row security: its source rows are for those who may change it. The preview shows the rows the rules grant you | Raw rows of a secured dataset are for those who can change it. Use **What reports will see**. |
| Only administrators may preview as a role | **Preview as role** is for administrators. |
| Only administrators may choose the transformation a dataset runs, its step or its parameters: running one runs code on the server | Ask an administrator to set up the transformation. |
| Only users who may manage data sources and create content can see (or create, change, delete) connector connections | You need Manage Data Sources and Create Content. |
| There is no connector connection by that name shared with you | The connection doesn't exist, or isn't shared with you (the answer is the same, on purpose). |
| The dataset's owner, alice, may not use the connector connection "Orders store" | Share the connection with the owner, or hand the dataset to someone it is shared with. |
| Couldn't save: The connection was not saved (403). | You may not add or change database connections. See [Who can do what](#who-can-do-what). |
| Couldn't delete: Delete failed (403) | You may not delete that model or connection. |
| Only administrators may … (change the API connections, choose which file connections datasets may use, change where uploaded files are loaded, change the modeling assistant, create or delete file connections) | These are administrator settings. |

### Connections

| Message | Meaning and what to do |
| --- | --- |
| Give the connection a name / Names can't contain "/", "\" or ":" | Fix the name. |
| Enter the database server / Enter the database name / Enter the JNDI name | Fill in the field. |
| Enter Host (or another setting) | A connector setting marked `*` is empty. |
| Couldn't save: The connection was not saved (422). | You changed where the connection goes: type the password again. |
| Nothing changed. | Saving found nothing to change. |
| Couldn't delete: Nothing was removed | The connection was already gone, or you may not remove it. |
| The connector "mysql" of the connection "Shop" isn't installed | Install or turn on the connector's plugin, and restart. |
| The connection "Shop" failed: … | The connector couldn't do what was asked; the reason follows, without secrets. |
| The connection "Shop" can't be used: its secrets can't be read with this server's key | The server's secret key changed or is missing. An administrator restores the key file, or types the secrets again. |
| There is already a connector connection named "Shop" | Choose another name. |
| The connection "Shop" can't be renamed while datasets read from it: … | Keep the name, or change those datasets first. |
| Datasets read from "Shop": … | Deleting needs confirming. Choose **Delete anyway** to go on. |
| must be entered again, because the connection's settings change | Type the secrets again. |
| The connection's name must start with a letter or digit and have at most 64 letters, digits, spaces, _ . or - | Fix the connector connection's name. |
| A connection's name is letters, digits, spaces, _ . or - | The rule for VFS connection names (administrators). |

The connection test messages are in [Test a connection](#test-a-connection).

### Dataset sources

| Message | Meaning and what to do |
| --- | --- |
| Only CSV files (.csv or .txt), Excel workbooks (.xlsx), Parquet files (.parquet) and JSON files (.json) can be uploaded | Save the file in one of these formats. |
| "report.xls" is an old-style Excel file (.xls): save it as an Excel Workbook (.xlsx) and upload that | Save as `.xlsx`. |
| The file is empty | Choose another file. |
| The file isn't an Excel workbook (.xlsx) / The file isn't a Parquet file / The file isn't text, so it can't be read as CSV | The file's content doesn't match its extension. |
| The file is larger than 500 MB, the most this server accepts | Split the file, or ask an administrator to raise the limit. |
| The file has more than 10000000 rows, the most this server loads | Split the data, or aggregate it first. |
| The workbook has no sheet named "Sales" | The sheet was renamed or removed. Choose another sheet. |
| "data.rows" isn't a path such as data.items[*] or orders[*].lines[*] | Fix **Rows**. |
| The file could not be read: … | The file is damaged or in another format than its name says. |
| No file in sales/daily matches orders-*.csv | Check the folder and the file names. |
| The folder couldn't be read: … / The file couldn't be fetched: … | The storage answered with an error. Check the connection with an administrator. |
| Datasets may read only folders under … in "Archive", without .. | Choose a folder inside the allowed folder. |
| The dataset "Orders" can't be fetched: its owner, alice, may no longer use the VFS connection "Archive". … | The owner lost access. An administrator shares the connection with the owner again, or the dataset is handed to someone with access. |
| No API connection is named "crm" | The API connection was renamed or removed. |
| The transformation /public/etl/orders.ktr won't run: it isn't in /public/datasets/transformations, the folder datasets' transformations come from | Move the transformation into that folder (administrators). |
| The transformation … won't run: it changed since an administrator saved this dataset … | An administrator reviews it and saves the dataset again. |
| The transformation … won't run: its steps … run code, which administrators haven't allowed (Settings) | An administrator allows steps that run code, or the transformation is changed. |
| The transformation has no step named "Output" / … has no parameter "year" | Fix the step or the parameter. |
| The SQL … | The query was refused; the rest of the sentence says why. See [SQL query sources](#sql-query-sources). |
| The database took longer than 30 seconds and the query was stopped | Make the query faster, or use database tables and joins instead. |
| The database refused the request: … | The database's own error follows. |
| No connection named "Sales" | The connection was renamed or deleted. |
| The connection "hibernate" reaches one of the server's own databases … | Datasets can't read the server's own databases. Choose another connection. |
| "orders" is one of the server's own tables or another dataset's: it can't be kept | Choose another table. |
| Choose the table to read / Choose a connector connection | Fill in the connector source. |
| tables has more than 5000 … / "Orders" is listed twice | Fix the table list. |
| A newer preview replaced this one | You previewed again before the first preview finished. |
| The preview took longer than 15 seconds | Choose fewer levels or measures, or filter the data. |
| Couldn't list this connection's tables: … Type their names instead. | Type the table names. |

### Columns, model and publishing

| Message | Meaning and what to do |
| --- | --- |
| Give the dataset a name / A dataset needs a name | Enter a name. |
| A dataset named "Orders" already exists. Give this one another name. | Choose another name. |
| Keep at least one column. | Tick **Keep** on a column. |
| Choose what became of each column that is no longer in the source. | Decide each missing column. |
| Use letters, digits and underscores, not starting with a digit | Fix the name of a calculated column or table alias. |
| Write how it is worked out | A calculated column has no expression. |
| Give it a name / Another one has this name | Name each dimension and measure once. |
| Choose at least one column | A dimension has no level. |
| Only numbers can be summed or averaged | Choose Count or Count distinct, or a number column. |
| Measures come from the fact table | Choose a column of the fact table. |
| Choose levels from one table, or from tables joined one after another | Fix the dimension's levels. |
| Join each table once / Join every table, to the fact table or to a table joined to it | Fix the joins. |
| These tables join in a circle: … Look one of them up from the fact table instead | Break the circle. |
| Name the role or user / A rule for everyone matches a user attribute / Choose a column / Give at least one value / Name the session attribute, such as region | Complete the row rule. |
| The model can't be published: … names "region", which isn't a kept column of the dataset | Keep the column, or change the model. |
| Load the file before publishing / Load the file first | A file dataset must be loaded before it is published. |
| Not offered to Analyzer: the dataset's row security applies to reports, and Analyzer would show every row | A note: datasets with row rules are for reports only. |
| Everyone who uses this dataset needs the user attribute region in their session … | A note: users without the attribute see no rows. |
| Dimension "Date" was published as a plain dimension: name its levels' columns after years, quarters, months, weeks or days (or end with a date column) to make it a time dimension | A note: rename the level columns to get time functions. |
| Published, but this version could not be recorded | The dataset is published; only its version history missed this one. |
| Someone else changed this dataset. Reload it and try again. | Reload, then make your change again. |
| A dataset with id "orders" already exists | Import or create under another id. |

### Loading and refreshing

| Message | Meaning and what to do |
| --- | --- |
| Nothing was changed: … | The refresh failed and the data stayed as it was. The reason follows. |
| The file's columns don't match the dataset's: column "region" is missing (or isn't one of the dataset's, or holds … values) | Use a file with the dataset's columns. |
| 12 value(s) don't fit their column's type, so nothing was changed: … | Fix the values, or change the column's type in the editor. |
| The dataset hasn't been loaded yet: load it before appending to it | Load it from the editor first. |
| Load the dataset once from its editor before refreshing it. / Load the dataset once before scheduling it | Same. |
| A load of this dataset is already running | Wait for it to finish. |
| Only file datasets are loaded on a schedule | SQL and table datasets read the database at report time and need no reload. |
| can't be SCHEDULED for a live transformation: reports query it each time, nothing is reloaded | Live datasets need no reload. |
| cron must be a Quartz expression with six or seven fields, seconds first (e.g. "0 0 6 ? * 2-6") | Fix the cron expression. |
| unknown time zone … | Choose a time zone from the list. |
| The scheduler isn't running on this server | Ask an administrator. |
| Loaded, but reports still read the previous data: republishing failed (…) | The data loaded, but the model couldn't be updated. Publish the dataset again. |
| The staging database refused the load: … | The database that holds loaded files refused the rows. Ask an administrator. |
| No staging connection is configured … | An administrator sets where uploaded files are loaded. |
| The dataset has no loaded rows yet / This dataset isn't written anywhere | Load it first, or set up **Write the rows to a connector table**. |
| The connector Trino can't write / can't replace a table's rows in one transaction … / can't update rows by key | Choose another way to write, or another connector. |
| The dataset "Orders" can't be written: its owner, alice, may not write to the connector connection "Warehouse". … | Share the connection with the owner for Write. |

### Import and export

| Message | Meaning and what to do |
| --- | --- |
| Send an exported zip, or a dataset.json | Choose the zip from **Export definition**, or its `dataset.json`. |
| The zip has no dataset.json | The zip isn't a dataset export. |
| The zip can't be read: … / versions.json can't be read: … | The file is damaged. Export again. |
| dataset.json has no id: export the dataset again | Export again. |
| The package is too large | Up to 64 MB. |
| The dataset can't be imported: … | The first problem follows; fix it on this server (often a missing connection). |
| A file dataset's data isn't exported: upload and load its file here after importing | A note. |
| The dataset could not be exported | Try again; ask an administrator to check the server log. |

### Other

| Message | Meaning and what to do |
| --- | --- |
| No dataset with id "orders" | It was deleted, or you may not see it. |
| Dataset "orders" has no version 7 | That version doesn't exist. |
| Which reports use this dataset is still being worked out (… report files left to read). Try again in a minute, or confirm to delete it anyway. | Wait, or confirm. |
| The modeling assistant is turned off | An administrator turned it off. |
| Couldn't get suggestions: … | The assistant failed; the reason follows. |
| The repository could not complete the request / The server could not complete the request | A server error. Try again; the details are in the server log. |

## For administrators

### Permissions and roles

- Give **Manage Data Sources** and **Create Content** to the roles that build datasets and connections, and **Publish
  Content** to those that also save database connections. Give **Certify Datasets** to the data stewards who vouch for
  datasets. Administration › People & access › Permissions.
- The Administrator role has every permission and can't be changed. Test permissions with an ordinary user.

### Settings file

The data-access plugin reads `pentaho-solutions/system/data-access/settings.xml`. Restart the server after changing it.

| Setting | Default | What it does |
| --- | --- | --- |
| `data-access-roles` | `Administrator` | Roles that count as holding Manage Data Sources, besides the permission itself. Comma separated. |
| `data-access-users` | (none) | Users that count as holding Manage Data Sources. |
| `data-access-view-roles` | `Authenticated,Administrator` | Roles that may view data sources and use datasets. |
| `data-access-view-users` | (none) | Users that may view data sources. |
| `data-access-default-view-acls` | `31` | The access given by default on new data sources. |
| `data-access-staging-jndi` | `Datasets` | The connection that uploaded files are loaded into, unless changed in the console. A server without that data source loads into its Hibernate database, as before, and says so at start-up. |
| `data-access-staging-schema` | (the connection's default) | The schema for loaded tables. |
| `data-access-dataset-upload-max-mb` | `500` | The largest file that can be uploaded to a dataset, in MB. It also limits REST API answers and connector reads. |
| `data-access-csv-sample-rows` | `10000` | Rows the Data Source Wizard samples. |
| `data-access-datasource-illegal-characters` | `$<>?&#%^*()!~:;[]{}|` | Characters the Data Source Wizard refuses in names. |

Uploaded files are kept in `pentaho-solutions/system/helix-data/uploads`, one folder per dataset. Back them up with the
server: without them a file dataset can't be loaded again.

### Administration pages

The data settings are under **Administration › Data & pipelines**:

- **Connections**: **VFS connections** (cloud storage that datasets and scheduled reports use; see
  [VFS connections](vfs-connections.md)), **API connections** (named REST APIs: a name, an http(s) address and the
  headers that sign in; header values are never shown again) and **File connections for datasets** (which of PDI's file
  connections datasets may read, and under which folder; none is offered until you allow it). **See them as users do**
  opens the users' view on Connections and models.
- **Data storage**:
  - **Uploaded files**: the connection uploaded files are loaded into (**Server default (Datasets)**, or another), and
    its **Schema**. Choosing one of the server's own databases warns: "This is one of the server's own databases.
    Uploaded data belongs in a database of its own, such as Datasets." Datasets loaded before a change keep their
    tables until they are next loaded, or until you move them.
  - **Move loaded data** moves the tables of datasets already loaded from files into another database. **Check** shows
    what would move; **Move** starts it on the server, one dataset at a time, and each keeps working while it moves.
    Old tables are kept until you **Finish**; **Undo** moves them back. Data Source Wizard models stay where they are
    until they are upgraded.
  - **Transformations for datasets**: the **Folder** that transformations behind datasets come from (by default
    `/public/datasets/transformations`; one only administrators can write, which each run checks), and **Allow steps
    that run code** (off by default).
- **AI providers** (formerly Modeling assistant):
  - **AI provider**: the one provider and model that every assistant uses: the modeling assistant here, the pipeline
    assistant in Studio Pipelines and the widget assistant in Studio Dashboards. Choose **None**, Claude, OpenAI, Azure
    OpenAI, Google Gemini, AWS Bedrock (region, access key ID, secret access key and an optional session token), or
    another OpenAI-compatible endpoint, with the fields each needs. Keys, secrets and tokens are stored encrypted and
    never shown again; leave a field empty to keep what is saved. Changing the provider never carries a saved key over
    to the new one. **Test** sends one short message, none of your data, and saves nothing; when it fails it shows the
    provider's own words, without any key.
  - **Modeling assistant**: **Offer the modeling assistant**. With an AI provider set up, column names, types, simple
    statistics and up to three values the author may see are sent to it for descriptions; without one, suggestions
    come from rules on this server. Turned off, the assistant is hidden from the editor.
  - The first time the page is opened after an upgrade, when no AI provider is set yet, the first assistant that had
    its own provider set up becomes the provider of all: Datasets, then Studio Pipelines, then Studio Dashboards. Their
    own settings are left as they were, for going back to an earlier version. The import, each save and each test are
    written to the audit log (`org.pentaho.platform.ai.audit`): who, the provider and the model, never a key.
- **Connector drivers**: see [Drivers that Helix doesn't ship](#drivers-that-helix-doesnt-ship).

### Secrets and their key

Secrets of connector connections, connector database connections, VFS connections and API connections are encrypted
with the server's key, `pentaho-solutions/system/helix-data/secrets.key` (or the file the system property
`pentaho.datasets.secretKeyFile` names). It is made on first use. Back it up with the server, apart from repository
backups: without it, saved secrets can't be read and must be typed again.

### Logs

The server's default `log4j2.xml` shows only errors for `org.pentaho`. Connection tests, data loads and connector use
log at INFO under `org.pentaho.platform.dataaccess`; add that logger at INFO to see them. Plugin and driver changes are
logged on `org.pentaho.helix.audit.plugins` and `org.pentaho.helix.audit.connectors`.

### Sample datasets

Demo and trial servers install a few sample datasets at their first start. See [Sample datasets](sample-datasets.md).

## Tips, known limits and troubleshooting

**Tips**

- Use a read-only database account for connections that only feed reports.
- Give each dataset a description: report authors see it when they choose data.
- Hide technical columns (keys, ids) instead of leaving them out, so joins, calculations and row rules can still use
  them.
- Profile a new file before publishing: "Mostly numbers" and "don't read as" find bad values early.
- Export a dataset before a large change. The zip is easy to compare in Git.
- Schedule a reload for files that arrive in cloud storage, with **Scheduled reloads load only when a newer file has
  arrived** on.

**Known limits**

- Database connections are shared server-wide; there is no per-user sharing of a database connection. Use connector
  connections or datasets with sharing when only some people should use a source.
- A database connection can't be renamed. Make a new one and change what uses it.
- A dataset with row security isn't offered to analyses (Analyzer or Studio Analysis), only to reports.
- Old Excel files (`.xls`) aren't read.
- A live transformation dataset runs with its parameters' defaults and can't be scheduled.
- Some messages still name places by their earlier names, such as "Add one under Data sources" (now **Connections and
  models**) and "Administration › Settings" (now **Administration › Data & pipelines**).

**Troubleshooting and FAQ**

- **I don't see Datasets or Connections and models.** You need Manage Data Sources. Ask an administrator.
- **New dataset is missing from New.** You need both Manage Data Sources and Create Content.
- **A connection type I expect isn't in the list.** Its connector plugin isn't installed, is turned off, failed to load,
  or waits for its driver. Check Administration › Plugins.
- **"(driver needed)" next to a type.** An administrator installs the driver from the vendor, then restarts the server.
- **Test connection works, but saving fails with 403.** Saving also needs Publish Content and Read Content.
- **A dataset says "… is of type MONETDB, which this server doesn't offer: its driver isn't installed."** The
  connection is there, but its database's driver isn't (MonetDB, Firebird and IBM i left the server in Helix 1.1, and
  some connectors wait for a driver). Install the connector or driver under Administration › Plugins, or point the
  dataset at another connection. "No connection named …" means the connection itself doesn't exist.
- **The dataset shows Refresh failed.** Open **Refresh data…** and look at **History** for the reason. Fix it and load
  again; the badge goes when a load succeeds.
- **A report stopped working after I published.** Open **Versions**, compare with the last version, and **Restore** it
  if needed. Next time, read the "Publishing this breaks …" dialog before publishing anyway.
- **People can't see my dataset in reports.** Check that it is **Published**, that it is shared with them, and, if it
  has row rules, that a rule grants them rows.
- **My dataset isn't offered in Studio Analysis.** It needs at least one measure and no row rules.
- **An import says a connection is missing.** Make a connection with the same name on this server first.

## About the screenshots

The screenshots show the Helix console with sample content (the Steel Wheels data and a few example connections).
What you see on your server depends on its plugins, data and your permissions.
