# Data access: user guide

Data access is where data gets ready for reporting. You connect to databases, turn files, queries and tables into
**datasets**, and publish them. Once a dataset is published, Studio Reports can use it as a reporting model and
Studio Analysis and Studio Dashboards can use it as a cube.

This guide covers the Datasets and Data sources pages of the Helix console. The other Studio tools have their own guides:

| Tool | What it's for | Guide |
| --- | --- | --- |
| Data access | Connections and datasets | this page |
| Studio Analysis | Charts and pivot tables on a cube (`.xview`) | `pentaho-analytics-studio/docs/user-guide.md` |
| Studio Report | Table reports on a reporting model (`.xtable`) | `pentaho-studio-reporting/docs/user-guide.md` |
| Studio Dashboard | Dashboards built from analyses and reports (`.xboard`) | `pentaho-studio-dashboards/docs/user-guide.md` |

## Getting around

Sign in to Pentaho Server at `/pentaho/Login`, then open the console at `/pentaho/console`. The left menu holds
**Home**, **Files**, **Schedules**, **Datasets**, **Data sources** and **Administration**. **Search Helix** (⌘K or
Ctrl+K) finds any file, dataset or connection by name.

![The console home page](images/console-home.png)

The **New** button creates folders, uploads files, adds database connections and starts new Studio documents.

![The New menu](images/console-new-menu.png)

## Datasets

**Datasets** lists every dataset you can see, with its owner, status and when it last changed. Filter the list by
source, owner and status. Certified datasets are listed first.

![The Datasets page](images/datasets.png)

Each dataset has these actions, left to right:

- **Edit**: open the dataset to change it.
- **Versions**: see earlier versions, compare them and roll back with one click.
- **Lineage**: see which reports, analyses and dashboards use the dataset before you change or delete it.
- **Certify**: mark the dataset as trusted, with a note. Only people with the certify permission see this action.
  Any later change to its source, columns, model, relationships or security removes the certification.
- **Share**: choose who can use the dataset.
- **Export**: download the dataset as a readable file you can keep in Git. **Import** at the top of the page loads one back.
- **Delete**.

A dataset whose last refresh failed shows a warning badge until a refresh succeeds.

Data sources made with the old Data Source Wizard are listed under **From the Data Source Wizard**. They keep working
in existing reports. **Review** upgrades one to a dataset and keeps its id, so reports built on it continue to work.

### Creating a dataset

**New dataset** walks through four steps: **Source**, **Columns**, **Model** and **Publish**. The dataset is saved
as a draft as soon as you preview its source, so you can leave and come back.

![Step 1 of a new dataset: choosing the source](images/dataset-new.png)

1. **Source**: give the dataset a name and an optional description (people see it when they choose data for a report).
   Then choose where the data comes from:
    - **File**: a CSV, Excel, Parquet or JSON file. You can upload it, take the newest file in a cloud storage folder
      (Amazon S3, Azure Blob Storage or Google Cloud Storage) through a VFS connection that an administrator shared with you ([VFS connections](vfs-connections.md)), call a REST API, or run a PDI transformation.
      The data is loaded into a table on the server.
    - **SQL query**: one read-only SELECT on a database connection. It runs with a 30-second limit.
    - **Database tables**: one or more tables or views on a database connection.

   **Preview data** shows the first rows.
2. **Columns**: pick the columns to keep, name them and set their types. A **Profile** shows each column's empty
   values, distinct values, ranges and how sure the type guess is. It also flags problems such as a mostly empty
   column or numbers stored as text.
3. **Model**: decide which columns are measures (numbers to add up) and which are dimensions and hierarchies, and
   relate tables. Relationships can go beyond one fact table: snowflaked tables, shared dimensions, and the same table
   joined more than once (for example an order date and a ship date that both use one date table). Here you also add
   calculated fields, formats, descriptions and synonyms. The **modeling assistant** suggests types, measures,
   hierarchies, descriptions and joins for you to accept or change. Previews show the model's own totals.
4. **Publish**: set row-level security if some people should only see some rows (by user, role or attribute), then
   publish. The dataset becomes a reporting model and a cube.

![Editing a dataset whose source is a SQL query](images/dataset-edit.png)

Editing a published dataset keeps your model changes when the source changes: renamed columns, formats and
calculations are carried over wherever the columns still exist.

### Refreshing file datasets

A file dataset can be refreshed in three ways: replace its rows, append to them, or reload on a schedule. A refresh
loads into a new table and switches over only when the load succeeds, so reports never see a half-loaded table.

## Data sources

**Data sources** lists database connections, analysis schemas (cubes), metadata models and Data Source Wizard sources.
The chips at the top filter by kind. **New database connection** adds a connection, and existing ones can be edited.
**Test connection** tries one before you save it, and says what to check when it doesn't work. When you edit a connection,
a blank password stands for the saved one; after a change of the server, database or options, type it again to test.
Schemas and models can be downloaded.
To load an analysis model from a file, use **Data sources**, or import a zip with an export manifest in Files. Importing
a single schema file in Files only stores that file.

![The Data sources page, filtered to SteelWheels](images/data-sources.png)

## What to expect

- Who can do what depends on server permissions. Creating datasets, certifying them and managing connections can each
  be limited to particular roles, so some of these buttons may not appear for you.
- A PDI transformation used **live** (through PDI Data Services) is queried at report time, not loaded into a table.
  It needs the PDI Data Services plugin installed on the server.
- Screenshots were taken on a Pentaho Server 11.1 test server with the SteelWheels sample data.
