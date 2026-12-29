# Sample datasets

Helix's sample datasets come with the **samples packages** (CWBA-1126): each business's package brings its own. A server installs them only when an administrator installs the package with the Plugin Manager. A server without the samples packages has no sample dataset. They are ordinary datasets: an administrator can change, share or delete them like any other.

[Deutsch](sample-datasets.de.md)

| Dataset | Samples package | Data | Shows |
|---|---|---|---|
| `healthcare-encounters-by-region` | `samples-meridian-health` | Healthcare sample database | Row security: the role **Regional Analyst** sees only the region West |
| `saas-mrr-by-plan` | `samples-flowboard-saas` | SaaS sample database (Flowboard) | Monthly recurring revenue, seats and net new MRR by plan and month |
| `retail-sales-by-region` | `samples-retail` | Retail sample database | Row security: **Regional Analyst** sees only customers in the region West |

## How they are installed
- The platform's samples importer installs a package's datasets at the start after the package is installed, after the package's connection (`Healthcare`, `SaaS`, `Retail`). It doesn't hold up the start.
- This plugin makes, checks and publishes each one, as an **administrator**: the first user, by name ignoring case, who holds the administrator role. That administrator becomes its owner. While no user holds the role, the datasets wait, and the next start tries again.
- The importer records each dataset in the package's record (`/etc/samples/<package>.json`). A dataset you delete is **not** installed again, not even by a new version of the package.
- A dataset whose id is already taken is left as it is.
- A new version of a package replaces a dataset only when nobody changed it. Removing the package removes a dataset nobody changed, unless reports use what it published.

## Servers that had the sample datasets before
Before CWBA-1126 this plugin installed the sample datasets by itself when the server started with `helix.samples.install=true` (or `HELIX_SAMPLES_INSTALL=true`), and recorded them in `/etc/datasets/samples-installed.json`. That setting is gone: it is ignored. When such a server gets the samples packages, the importer reads that file once: a dataset it lists is adopted by its package, and one an administrator deleted stays deleted. The file is left as it is.

## Row security in the healthcare and retail samples
`healthcare-encounters-by-region` and `retail-sales-by-region` have the same row rules, on the facility's region and on the customer's region: **Regional Analyst** sees region West; Administrator, Power User, Business Analyst, Report Author and Schedule Power User see all rows. As soon as a dataset has any row rule, a role without one sees **no rows**. The sample user `viewer` (no role) therefore sees the dataset but no data. That is deliberate: it shows the rule. The packages make the role Regional Analyst. The sample users are made under Administration › Server › Maintenance › **Sample users…**.

## Log messages
The messages start with `Installed the dataset` or `The dataset`, from the logger `org.pentaho.platform.dataaccess.dataset.service.PackageDatasetInstaller`; the server's `log4j2.xml` shows it at `INFO`. The samples importer's own lines (`Samples package …`, and `helix.audit.samples`) say what each start did.
