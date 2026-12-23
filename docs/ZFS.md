# Mapping WebDAV to ZFS

kdav assumes it serves a directory on a ZFS dataset and keeps state in ZFS itself, not a side
database. Decisions, RFC deviations and open questions are in [PLAN.md](../PLAN.md).

Implemented so far: collections and files, content type, dead properties, locks, replacing file
contents, and copying and moving.

## Mapping

| WebDAV | ZFS | Notes |
|---|---|---|
| Collection, resource | Directory, file | Real names, browsable outside kdav |
| Content type | Extended attribute `user.mime_type` | The freedesktop.org convention, so other programs can read it |
| Content language | Extended attribute `user.xdg.language` | Also a freedesktop.org convention, though only a proposed one |
| Dead properties, `displayname` | One extended attribute, `user.kdav.properties`, with `xattr=sa` | 32K in total per resource; more is refused with 507. [Why](#dead-properties) |
| Locks | Extended attribute on the lock root, `user.kdav.locks` | 16K in total per resource. ZFS has no locks of its own that fit. [Why](#locks) |
| `resource-id` | Undecided | See the open questions in [PLAN.md](../PLAN.md#open-questions) |
| Bindings (RFC 5842) | Hard links | Files only: directories cannot be hard linked, so collections refuse with `DAV:binding-allowed` |
| Access control (RFC 3744) | POSIX ACLs, `acltype=posix` | Reported with deny ACEs, as in RFC 3744 §6 |
| Versions (RFC 3253) | `.zfs/snapshot/<name>/<path>` | Consecutive snapshots with the file unchanged count as one version |
| Sync token (RFC 6578) | A snapshot, compared with `zfs diff` | Own name prefix, so sync snapshots are not listed as file versions |
| Quota (RFC 4331) | `quota` and `refquota`, read through `statvfs` | Per dataset; no privileges needed |
| MOVE | `rename(2)` | Keeps the inode, so properties, creation date and ACLs move too |
| COPY | Block cloning through `copy_file_range(2)` | Needs the `block_cloning` pool feature, otherwise a normal copy |
| Collection order (RFC 3648) | Extended attribute on the directory | The 64K cap limits very large ordered collections |
| Redirect references (RFC 4437) | Empty file with the target in an extended attribute | Not a symlink: Linux forbids user attributes on those, and targets can be any URL |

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

### Replacing file contents

Replacing a file by rename is atomic but creates a new inode, which would break its hard links and
drop its extended attributes. PUT therefore uploads to a temporary file on the same dataset, then
clones the result into the existing inode. An interrupted upload leaves the old contents intact, but
the final clone is not atomic for concurrent readers. If the clone itself fails, for example because
the disk is full, the file can be left partly overwritten.

### COPY and MOVE

COPY builds the whole copy under a hidden temporary name next to the destination, then renames it
into place, so a half-finished copy is never visible. The copy gets all of the source's extended
attributes, but the ACL of a newly created file, as RFC 3744 §7.4 requires.

MOVE is a single rename. Two things follow from that:

- A resource cannot be moved to another dataset. The request fails with 502, and the client has to
  COPY and DELETE instead.
- A collection with another dataset mounted inside it cannot be moved, because the mount would go
  back to its old place the next time it was mounted. The request fails with 403.

A file replaces a file atomically. If either is a collection, the destination is deleted first, as
RFC 4918 §9.9.3 requires, after checking that the rename is likely to work.

If kdav is killed during a PUT or COPY, a hidden `.kdav-upload-*` file or directory can be left
behind. Nothing removes these yet.

## References

- [zfsprops(7)](https://openzfs.github.io/openzfs-docs/man/master/7/zfsprops.7.html)
- [zfs-diff(8)](https://openzfs.github.io/openzfs-docs/man/master/8/zfs-diff.8.html)
- [zfs-allow(8)](https://openzfs.github.io/openzfs-docs/man/master/8/zfs-allow.8.html)
- [zpool-features(7)](https://openzfs.github.io/openzfs-docs/man/master/7/zpool-features.7.html)
