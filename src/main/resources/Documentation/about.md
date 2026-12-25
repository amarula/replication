This plugin can automatically push any changes Gerrit Code Review
makes to its managed Git repositories to another system.  Usually this
would be configured to provide mirroring of changes, for warm-standby
backups, or a load-balanced public mirror farm.

The replication runs on a short delay.  This gives the server a small
time window to batch updates going to the same project, such as when a
user uploads multiple changes at once.

Typically replication should be done over SSH, with a passwordless
public/private key pair.  On a trusted network it is also possible to
use replication over the insecure (but much faster due to no
authentication overhead or encryption) git:// protocol, by enabling
the `receive-pack` service on the receiving system, but this
configuration is not recommended.  It is also possible to specify a
local path as replication target. This makes e.g. sense if a network
share is mounted to which the repositories should be replicated.

It is possible to
[configure](config.md#configuring-cluster-replication) the plugin so
that multiple primaries share the replication work approximately evenly.

Replication of Git LFS objects
------------------------------

When enabled with `remote.<name>.replicateLfs = true` and a pushed ref
references Git LFS pointer files, the plugin uploads the corresponding LFS
objects to the destination using the standard Git LFS batch API before pushing
the Git refs. No LFS endpoint or credential configuration is required:

* For HTTP(S) destinations the LFS endpoint is derived from the replication URL
  as `<repository-url>/info/lfs`.
* For SSH destinations the endpoint is discovered using the standard
  `git-lfs-authenticate` command.
* The same credentials configured for the replication remote are used for the
  LFS requests.

LFS objects are read from the file system storage of the Gerrit LFS plugin
(`fs.directory` from `etc/lfs.config`, or the plugin's default
`$GERRIT_SITE/data/lfs` directory). LFS objects stored in S3 are not replicated.

When a full replication is triggered (for example with
`replication start --all` or `gerrit.replicateOnStartup`), LFS objects for all
refs matching the remote's push refspecs are checked and missing objects are
uploaded, even if the Git refs themselves are already up-to-date on the
destination.

Replication of account data (NoteDb)
------------------------------------

To replicate the account data in NoteDb the following branches from the
`All-Users` repository must be replicated:

* `refs/users/*` (user branches)
* `refs/meta/external-ids` (external IDs)
* `refs/starred-changes/*` (star labels, not needed for Gerrit replicas)
* `refs/sequences/accounts` (account sequence numbers, not needed for Gerrit
  replicas)
