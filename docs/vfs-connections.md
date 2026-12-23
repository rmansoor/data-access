# VFS connections

VFS connections (CWBA-392; **cloud connections** before Helix 1.1) to Amazon S3 and S3-compatible stores, Azure Blob
Storage and Google Cloud Storage moved out of data-access into the **helix-cloud-storage** plugin (CWBA-573). How to
make, share and use them, and scheduled output to them, is described in that plugin's README: `pentaho-platform`
repository, `helix-cloud-storage-plugin/README.md`.

[Deutsch](vfs-connections.de.md)

What stays with data-access:

- **Datasets** read files from the VFS connections shared with their owner, through the plugin's service. Without the
  plugin no VFS connection is offered, and a dataset that reads from one fails with a message that says so; PDI file
  connections work as before.
- **The connections file and its key.** The connections stay in `/etc/datasets/secure/vfs-connections.json`, with
  their secrets encrypted by data-access's key (`system/helix-data/secrets.key`, or the file named by
  `pentaho.datasets.secretKeyFile`): **back up the key file with the server**. Servers from before CWBA-755 kept it in
  `system/data-access/secrets.key`; it is copied to the new place at start and never deleted. If the two places ever
  hold different keys, stored secrets stay locked and the log names both files: the right key is the one with which the
  saved connections open. Keep that one in `system/helix-data` and remove the other. The plugin reaches that one file through
  the handle data-access grants it.
- **The upgrade from cloud connections.** When data-access starts and `vfs-connections.json` isn't there yet, the
  connections of the former file (`cloud-connections.json`) are written to it once: ids, sharing and secrets kept. The
  former file and the key are never changed.
- **Old addresses.** `/plugin/data-access/api/v2/settings/vfs-connections[/...]` and
  `/settings/cloud-connections[/...]` answer `308` with `/plugin/helix-cloud-storage/api/v1/connections[/...]`;
  `/plugin/data-access/api/v2/cloud-output/targets[/...]` answers `308` with
  `/plugin/helix-cloud-storage/api/v1/output/targets[/...]` (method, body and query kept).
- **Names.** A VFS connection can't take the name of a PDI file connection (compared ignoring case); data-access
  tells the plugin those names. Connections that already share a name with one are kept.
