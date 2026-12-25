# Mapping WebDAV to ZFS

kdav assumes it serves a directory on a ZFS dataset and keeps state in ZFS itself, not a side
database. Decisions, RFC deviations and open questions are in [PLAN.md](../PLAN.md).

Implemented so far: collections and files, content type, dead properties, locks, replacing file
contents, copying and moving, bindings, redirect references, ordered collections, quota, Linux users, access control,
sync, versions, and search.

## Mapping

| WebDAV | ZFS | Notes |
|---|---|---|
| Collection, resource | Directory, file | Real names, browsable outside kdav |
| `getlastmodified` | The file's modification time | Clients can set it, to the second. [Details](#modification-times) |
| `executable`, from Apache | The permission to execute the file | [Details](#executable-files) |
| Content type | Extended attribute `user.mime_type` | The freedesktop.org convention, so other programs can read it |
| Content language | Extended attribute `user.xdg.language` | Also a freedesktop.org convention, though only a proposed one |
| Dead properties, `displayname` | One extended attribute, `user.kdav.properties`, with `xattr=sa` | 32K in total per resource; more is refused with 507. [Why](#dead-properties) |
| Locks | Extended attribute on the lock root, `user.kdav.locks` | 16K in total per resource. ZFS has no locks of its own that fit. [Why](#locks) |
| `resource-id` | Dataset ID, inode number and generation number | Nothing is stored. [Details](#bindings) |
| Bindings (RFC 5842) | Hard links | Files only: directories cannot be hard linked, so collections refuse with `DAV:binding-allowed` |
| Access control (RFC 3744) | POSIX ACLs, `acltype=posix` | Reported with deny ACEs, as in RFC 3744 §6. [Details](#access-control) |
| Versions (RFC 3253) | `.zfs/snapshot/<name>/<path>` | Any snapshot will do. kdav's own are called `<dataset>@kdav-version-<time>-<inode number>`. [Details](#versions) |
| Sync token (RFC 6578) | A snapshot, `<dataset>@kdav-sync-<time>` | Own name prefix, so sync snapshots are not listed as file versions. [Details](#sync) |
| Search (RFC 5323) | Reading everything in the scope | ZFS has no index. [Details](#search) |
| Quota (RFC 4331) | `quota`, `refquota` and project quotas, read through `statvfs` | No privileges needed. [Details](#quota) |
| MOVE | `rename(2)` | Keeps the inode, so properties, creation date and ACLs move too |
| COPY | Block cloning through `copy_file_range(2)` | Needs the `block_cloning` pool feature, otherwise a normal copy |
| Collection order (RFC 3648) | Extended attribute on the directory, `user.kdav.order` | 16K of names. ZFS keeps no order of its own. [Details](#collection-order) |
| Redirect references (RFC 4437) | Empty file with the target in an extended attribute, `user.kdav.redirect` | Not a symlink: Linux forbids user attributes on those, and targets can be any URL. [Details](#redirect-references) |

### Names

By default ZFS takes names as they are. Two properties change that, and can only be set when a dataset is created:

- `normalization` makes all ways to write a character the same. `ü` can be one character or a `u` with an accent added
  to it, and Macs often use the second way.
- `casesensitivity=insensitive` makes `README` and `readme` the same.

A file can then be found by names other than the one it is stored with. kdav looks up the stored one by listing the
directory, and uses only that. There are two reasons:

- Locks, and checks such as whether a collection would be moved into itself, compare paths.
- Linux remembers each name separately. After a file is deleted by one name, Linux can still open it by another, and
  what is written there is lost. kdav takes such a file for gone. It cannot stop other programs from writing to it.

Answers have the URL that the client asked for. kdav lists a directory only if the dataset has one of these properties
and the name could be written in another way, so on other datasets this costs nothing. If the `zfs` command is not
available, kdav cannot find out about `normalization`, and assumes that both ways to write an accent are the same.

### Linux users

Each user of kdav maps to a Linux user. Whenever kdav touches the file system for a request, it first calls
`setfsuid`, `setfsgid` and `setgroups` for the current thread only, as Samba does, and switches back
afterwards. The kernel and ZFS then do the rest: they check permissions and POSIX ACLs, set the owner of new
files, and count them towards that user's quota.

- The user ID for file access is the only one that changes. If the others did too, the Linux user could send
  signals to kdav.
- Linux takes away root's power to ignore file permissions while a thread's file access user is not root.
- A coroutine can continue on a different thread, so nothing that waits may run while switched. An upload is
  received into a file that is already open.
- kdav reads locks as root if the user cannot, because a lock counts whether or not the user can see it.

### Access control

ACLs are the files' own, so they apply to every other program too, and `getfacl` and `setfacl` show and change the same
thing.

| WebDAV | POSIX ACL |
|---|---|
| `DAV:read` | `r`, and for a directory also `x` |
| `DAV:write` | `w`, and for a directory also `x` |
| `DAV:property` with `DAV:owner` or `DAV:group` | `user::` and `group::` |
| `DAV:href` | `user:<number>:` and `group:<number>:` |
| `DAV:all` | `other::` |

- Without `acltype=posix` on the dataset, only the ordinary permission bits can be set. An ACL request that names a user
  or group is then refused with `DAV:allowed-principal`.
- Permission to execute a file has no privilege of its own. An ACL request leaves it as it is, and gives it to new
  readers if anyone had it. Permission only to search a directory stays too, but no property shows it.
- What the mask takes away (`chmod` changes that, for a file with an ACL) is not reported as granted. An ACL request sets
  the mask so that it takes nothing away.

An ACL request for a directory also sets its default ACL, which ZFS copies to whatever is created there. If bob
creates a file in alice's directory, `user::` in the file's ACL means bob, and `group::` means his group. So that alice
and the directory's group keep the access that they have to the directory, the default ACL names them:

```
$ getfacl --omit-header shared
user::rwx
user:bob:rwx
group::r-x
mask::rwx
other::---
default:user::rwx
default:user:alice:rwx
default:user:bob:rwx
default:group::r-x
default:group:alice:r-x
default:mask::rwx
default:other::---
```

### Modification times

If a client says when a file was last changed, that becomes the file's modification time, so every other program sees it
too. Linux allows this only to the owner of the file and root. For anybody else who may write to the file, an upload
gets the present time as usual.

Clients send whole seconds, and may send the same time for different content. But entity tags, sync and versions all
recognize a change by the modification time. kdav therefore fills in the rest of the time, down to the nanosecond, at
random:

```
$ stat --format=%y photo.jpg
2023-11-15 09:13:20.419737115 +1100
```

### Executable files

`T` in the property `executable`, in the namespace `http://apache.org/dav/props/`, means that somebody has permission to
execute the file. davfs2 and cadaver show and change it, so `chmod +x` in a folder mounted with davfs2 does the same as
on the server.

- Setting it to `T` gives the permission to everybody who can read the file, including users and groups in its ACL. `F`
  takes it from everybody. If the property has the value already, nothing changes.
- Only the owner of the file and root can set it, because Linux allows nobody else to change the mode.
- A copy is executable if the original is. When COPY overwrites a file that belongs to somebody else, that file's
  permission stays as it was.
- It is not part of a version, like the ACL. Going back to an earlier version leaves it alone.

### Dead properties

PROPPATCH must make all of its changes or none. ZFS has no way to change several extended attributes
at once, so a resource's properties are kept as one XML document in a single attribute.

A property gets an attribute of its own only if there is a convention for it that other programs can
use, and plain text can hold its value. That is just the content language: `displayname` can carry
`xml:lang`, which must be kept. If either attribute cannot be written, both are put back, but a crash
between the two writes can leave only one changed (D-4918-1 in [PLAN.md](../PLAN.md)).

With `xattr=sa`, replacing an attribute of up to 32K is a single ZFS transaction. ZFS stores a bigger
one as a hidden file, which it empties and then rewrites, so a crash or a full disk in between would
lose every property. The same happens at any size without `xattr=sa`, or if a file's attributes,
including any set by other programs, pass 64K in total.

### Locks

A WebDAV lock has a token, an owner and a timeout, can cover a whole tree, and has to survive a restart.
Nothing in ZFS does this:

- `flock` and `fcntl` locks come from the Linux kernel, not ZFS. They belong to a running process and
  end with it.
- `nbmand` (mandatory locking) has not worked on Linux since 5.15.
- `zfs hold` only stops a snapshot being destroyed.
- The immutable flag needs a root capability, stops everyone including the lock's owner, and never
  expires.

So a lock is stored as an extended attribute on its root, with its expiry time, and kdav enforces it.
Other programs that write to the dataset are not stopped by it.

- The lock's own path is stored with it, and it counts only while that path leads to the same file.
  A lock that another program has copied or renamed along with the file is therefore ignored.
- To find the locks on a resource, kdav reads the attribute on it and on each collection above it.
- A Depth infinity LOCK, and MOVE of a collection, have to look at everything in the collection first.
- An expired lock is ignored, and removed the next time the locks on that resource change.

A lock on a collection has to protect a file in it from changes made through the file's other hard links too.
Neither Linux nor ZFS can say where those are, so kdav cannot find the locked collection from the other side. When
a lock or a new binding makes it necessary, it therefore records the file's path in the locked collection in an
attribute on the file, `user.kdav.bindings`. A recorded path counts only while it still leads to the same file, so
nothing has to be cleaned up. There is room for 8K of paths.

### Replacing file contents

Replacing a file by rename is atomic but creates a new inode, which would break its hard links and
drop its extended attributes. PUT therefore uploads to a temporary file on the same dataset, then
clones the result into the existing inode. An interrupted upload leaves the old contents intact, but
the final clone is not atomic for concurrent readers.

A user can have permission to change a file but not to add anything next to it. The temporary file is then in the
server's own temporary directory (`java.io.tmpdir`), where only the server can read it. If that is not on the same
pool, the content is copied instead of cloned.

The clone needs space of its own, and running out part way would destroy the file. If less than twice
the size of the upload is free, kdav therefore makes a spare clone first, and refuses the PUT if that
fails. The file can still be left partly overwritten if another program takes the space at that moment,
or if kdav is killed during the clone.

### COPY and MOVE

COPY first builds the whole copy under a hidden temporary name next to the destination. If nothing is there, the
copy is then renamed into place, so nobody sees half of it. It gets all of the source's extended attributes except
locks, but the ACL of a newly created file, as RFC 3744 §7.4 requires. Hard links within a collection stay hard
links in the copy.

If something is there already, it has to stay the same resource, with the same hard links (RFC 5842 §2.3). So each
file is overwritten in place, like a PUT, and gets the source's attributes instead of its own. Whatever else was in
a collection is deleted first. Before anything changes, kdav checks that all of that can be deleted.

MOVE is a single rename. Two things follow from that:

- A resource cannot be moved to another dataset. The request fails with 502, and the client has to
  COPY and DELETE instead.
- A collection with another dataset mounted inside it cannot be moved, because the mount would go
  back to its old place the next time it was mounted. The request fails with 403.

A file replaces a file atomically. If either is a collection, what is there is first checked to be deletable, then
renamed to a hidden name. It is deleted after the move, or put back if the move fails.

MKCOL with properties (RFC 5689) also builds the directory under a hidden name and renames it, so it
never appears without its properties.

If kdav is killed during any of these, a hidden `.kdav-upload-*` file or directory can be left behind. Nothing
removes these yet. After a MOVE, BIND, UNBIND or REBIND, it could hold a collection that was being replaced or
deleted.

### Redirect references

The attribute is plain text: `temporary` or `permanent`, a space, and the target. Other programs can create one too:

```
touch report && setfattr -n user.kdav.redirect -v 'temporary /archive/report.pdf' report
```

It counts only while the file is empty. If another program writes something to the file, it is an ordinary file from
then on, because otherwise nobody could reach that content through kdav.

### Collection order

ZFS finds directory entries by a hash of their names, so it has no order to offer. The attribute on an ordered
collection is plain text: the URI of the ordering type, then the names of the members, each on a line of its own. In
a name, `%` is written as `%25` and a line break as `%0A`. It can be written by hand:

```
setfattr -n user.kdav.order -v "$(printf 'DAV:custom\nintro.txt\nchapter1.txt')" book
```

- Members that are not in the attribute, such as files that another program has added, come after the rest, oldest
  first. They are recorded when kdav next adds something.
- Names without a member are ignored, and dropped at the next change. A file that another program deletes and creates
  again therefore keeps its place.
- When a member is added, its place is recorded first. If adding it then fails, the attribute is put back.
- There is room for 16K, which is about 800 names of 20 characters. When that is full, kdav leaves out names at the end
  that would be in the right place without it, so adding files at the end usually still works. Otherwise the request
  gets 507.
- Linux lets only the owner of a directory with the sticky bit, like `/tmp`, change its attributes. Nobody else can
  add to it while it is ordered.

### Bindings

A binding is a hard link, which is why it needs so little: content, properties, locks and permissions all belong to
the inode. BIND links the file under a hidden name and renames it into place, so it can replace something in one step.
REBIND is the same rename as MOVE. UNBIND removes a file, or renames a collection to a hidden name and then deletes
it, so that it goes all at once.

`DAV:resource-id` is a UUID made from three numbers that ZFS already keeps:

- The dataset's ID, from `statfs`. ZFS chooses it at random when the dataset is created, so clones and received
  copies get their own. The `guid` property is similar, but only the `zfs` program can read it.
- The inode number.
- The generation number, which is the transaction group that the file was created in. When ZFS uses an inode number
  again, the generation is different.

The last two come from `name_to_handle_at`, which is how NFS servers identify files. A UUID stored in an extended
attribute would not do, because `cp -a` copies it.

### Sync

A sync token names a snapshot and the collection's inode number in it. To say what has changed, kdav compares the
collection in that snapshot with the collection in a new one, member by member.

- A new snapshot is made only when a client asks, and only if something in the collection is different from the latest
  one. They are destroyed after 7 days, which kdav checks every hour. Destroying one sooner does no harm: clients that
  have a token for it start from the beginning.
- Until then, the space of deleted and overwritten files is not free. Snapshots do not count towards `refquota`, but
  do towards `quota`.
- kdav runs the `zfs` command as its own Linux user, who needs the permissions `snapshot`, `destroy` and `mount`. No
  command says whether somebody has them, so kdav makes a snapshot and destroys it when it first needs to know.
- The comparison uses the user's own file permissions, in the snapshots too.
- A file counts as changed if its entity tag or anything that clients can set is different, or if the user can now read
  it, or no longer can. Locks do not count, nor do other changes of permissions.
- If a client asked for only so many changes, its token also has the previous snapshot and the last path it was told
  about. It gets the rest of the same changes first, however much has changed since.

`zfs diff` does the same comparison, and is faster if little has changed in a very large collection. But it reports a
file with several hard links under only one of its paths, while RFC 6578 §3.2 wants them all, and it takes about 10 ms
for each changed file. kdav looks at everything in the collection, which takes about half a second for 50,000 files.

### Versions

The versions of a file are what snapshots have at its path, as long as it is the same file: ZFS gives it the same inode
number and creation time in all of them. The file's own change time (`ctime`) puts them in order. Snapshots that follow
each other without a change to the content, content type or dead properties have the same version.

- kdav makes a snapshot when a client sends VERSION-CONTROL for a file that has no versions yet, or CHECKIN for one that
  has changed. A snapshot is always of the whole dataset, but the name of this one ends with the file's inode number, in
  hexadecimal, and only that file has a version in it.
- In a snapshot that something else made, such as `zfs-auto-snapshot` or an administrator, every file has one.
- UPDATE writes the old content and dead properties into the file, whose locks, owner and ACL stay. It then makes a
  snapshot whose name ends with the ID of that version too. This is the only record that the file went back. If that
  snapshot cannot be made, kdav puts the file back as it was.
- A file is checked in while its size, modification time, content type and dead properties are those in the newest
  version, and otherwise checked out. So a change by another program counts too, unless it sets the time back.
- The URL of a version is `/.kdav-versions/<ID>/<path of the file>`. The ID is the inode number and a hash of what makes
  the version different from others. It does not depend on the snapshot, so it stays the same when old snapshots are
  destroyed, as long as one has that version.
- `DAV:version-name` is the time, or for a snapshot that kdav did not make, its name. If several of those have the same
  version, it is the first name in alphabetical order.
- kdav never destroys these snapshots, because nothing says when a version is no longer needed. To see how much space
  they take: `zfs list -t snapshot -o name,used <dataset>`.
- The dataset needs the same permissions as for [sync](#sync). kdav never needs `zfs rollback`, which would take
  everything else in the dataset back too.

Linux mounts each snapshot when it is first looked into, and unmounts it after 5 minutes. That takes about 4 ms, so with
hundreds of snapshots the first request for the versions of a file can take seconds.

### Search

ZFS keeps no index of names, properties or contents that a program could ask, and kdav has no database of its own. So a
search (RFC 5323) reads the directories, inodes and extended attributes of everything in its scope, as a PROPFIND with
Depth infinity does. With `xattr=sa`, ZFS reads a file's attributes together with its inode. For 50,000 files that takes
about half a second if they are in memory, and 2 seconds if the result has to be sorted.

To sort, kdav keeps only the values to sort by and the paths, and reads the properties again for the response.

### Quota

`quota-available-bytes` and `quota-used-bytes` come from `statvfs`, so they match `df`:

- Available is the smallest of the limits that apply: `quota`, `refquota`, those of parent datasets, and
  free space in the pool.
- Used is what the dataset refers to now. It leaves out snapshots and child datasets, although `quota`
  counts them, so with `quota` the two figures do not add up to the limit. With `refquota` they do.
- On a directory with a project quota, both are for the project.
- User and group quotas are enforced but do not show in the figures.
- ZFS rounds both to its record size, usually 128K, and a change can take a few seconds to show.

Close to a quota, ZFS makes each write wait for the disk. kdav writes uploads in 256K pieces, because
smaller ones could take minutes.

ZFS reports an exceeded quota and a full pool as different errors, which become `quota-not-exceeded` and
`sufficient-disk-space`. Java gives both only as text, in the system's language, so kdav asks the C
library for the wording to look for.

## References

- [zfsprops(7)](https://openzfs.github.io/openzfs-docs/man/master/7/zfsprops.7.html)
- [zfs-diff(8)](https://openzfs.github.io/openzfs-docs/man/master/8/zfs-diff.8.html)
- [zfs-allow(8)](https://openzfs.github.io/openzfs-docs/man/master/8/zfs-allow.8.html)
- [zpool-features(7)](https://openzfs.github.io/openzfs-docs/man/master/7/zpool-features.7.html)
