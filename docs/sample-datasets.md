# Sample datasets

Helix ships a small set of sample datasets (CWBA-525). The demo and trial downloads install them once, at the first start of a new server, so that a new installation has something to explore. A production server installs none unless you switch them on. They are ordinary datasets: an administrator can change, share or delete them like any other.

[Deutsch](sample-datasets.de.md)

| Dataset | Data | Shows |
|---|---|---|
| `healthcare-encounters-by-region` | Healthcare sample database | Row security: the role **Regional Analyst** sees only the region West |
| `saas-mrr-by-plan` | SaaS sample database (Flowboard) | Monthly recurring revenue, seats and net new MRR by plan and month |
| `retail-sales-by-region` (since set version 2) | Retail sample database | Row security: **Regional Analyst** sees only customers in the region West |

## How they are installed
- The installer runs in the background after the server has started. It doesn't hold up the start.
- It installs and publishes the datasets as an **administrator**: the first user, by name, who holds the administrator role. It never uses a fixed user name. That administrator becomes their owner. If no user holds the role yet, it waits and logs a warning, then tries again every 30 seconds.
- It waits for the sample connections (`Healthcare`, `SaaS`, `Retail`), which the default content makes at the first start. A sample whose connection is missing waits, and the others are installed. After half an hour it stops until the next start. A server set up before the retail sample has no `Retail` connection: import `samples.zip` (or make the connection) to get the retail sample.
- A dataset whose id is already taken is left as it is.

## The marker
The installer records what it installed in `/etc/datasets/samples-installed.json` in the repository: the version of the sample set, and the id of every sample it has installed with the set version that brought it. An id stays listed for good. A sample you delete is therefore **not** installed again at the next start, nor by a later Helix version. A later version that adds samples installs only the new ones.

## Switching it on or off
The installer is **off** by default, and so on the production server download. It runs only when the server starts with `-Dhelix.samples.install=true` (for example in `JAVA_OPTS_EXTRA`), or with the environment variable `HELIX_SAMPLES_INSTALL=true`. Only the value `true` switches it on. The property wins over the environment variable, so `-Dhelix.samples.install=false` keeps it off whatever the variable says. A demo or trial download is built with it set to `true`; the standard server download is not.

Switching it off later doesn't remove samples that are already installed. Switching it on for a server that had it off installs the samples at its next start, as long as the sample connections exist.

## Row security in the healthcare and retail samples
`healthcare-encounters-by-region` and `retail-sales-by-region` have the same row rules, on the facility's region and on the customer's region: **Regional Analyst** sees region West; Administrator, Power User, Business Analyst, Report Author and Schedule Power User see all rows. As soon as a dataset has any row rule, a role without one sees **no rows**. The sample user `viewer` (no role) therefore sees the dataset but no data. That is deliberate: it shows the rule. The sample users are made under Administration › Server › Maintenance › **Sample users…**.

## Log messages
The messages start with `Sample datasets:` or `Installed the sample dataset`. They come from the loggers `org.pentaho.platform.dataaccess.dataset.service.SampleDatasets` and `…SampleDatasetsStarter`. The server's default `log4j2.xml` shows only errors for `org.pentaho`. To see them, add these two loggers at level `INFO`.
