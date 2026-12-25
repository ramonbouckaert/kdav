# kdav plan

kdav is a Kotlin WebDAV server and library that stores everything in ZFS. This file holds the
decisions, the deviations from the RFCs, the test strategy and the order of work.

- Per-feature checklist: [docs/STANDARDS.md](docs/STANDARDS.md)
- How WebDAV concepts map to ZFS: [docs/ZFS.md](docs/ZFS.md)
- Real clients, and how to try one: [docs/CLIENTS.md](docs/CLIENTS.md)

## Decisions

| Topic | Decision |
|---|---|
| Shape | `kdav-core` is an embeddable library; `kdav-server` is a runnable server on top of it |
| HTTP | Ktor |
| Page for browsers | Its own module, `kdav-web`, in TypeScript without a framework. Vite builds it, and `kdav-core` has the result in its resources, so that applications that embed kdav have the page too |
| Storage | ZFS, used idiomatically, with no side database. Where ZFS has no idiomatic answer, the project owner decides |
| Platform | Linux with stock OpenZFS |
| Access control (RFC 3744) | The files' own POSIX ACLs (`acltype=posix`) |
| Versioning (RFC 3253) | History is read from ZFS snapshots, with no extra metadata. kdav makes one only when a client asks, with VERSION-CONTROL, CHECKIN or UPDATE. Snapshots that something else makes count too. Of the optional features, only `update` is wanted |
| Configuration | `kdav-server` reads a `config.json` file: users, the Linux user each maps to, how they can log in, and what they are denied. [README.md](README.md#configuration) describes it |
| Authentication | kdav has its own passwords, separate from system accounts, so Digest (RFC 4918 §20.1) can be supported. Basic is allowed only over HTTPS |
| Users | kdav accesses files as the Linux user of whoever sent the request, so the kernel checks permissions. Root has to start it |
| Principals | Linux users and groups, at `/.kdav-principals/users/<number>` and `/.kdav-principals/groups/<number>`. POSIX ACLs store the same numbers. No collection lists these URLs, which RFC 4918 §5.1 allows |
| Bindings (RFC 5842) | Hard links. `DAV:resource-id` comes from ZFS's own numbers for the dataset and the file, so nothing extra is stored |
| Redirects (RFC 4437) | An empty file with the target in an extended attribute |
| Sync (RFC 6578) | Snapshots as sync tokens, with a 7-day expiry. kdav finds the changes by comparing them through `.zfs/snapshot`, not with `zfs diff`, which leaves out all but one path of a file with several. [Why](docs/ZFS.md#sync) |
| Modification times | A file keeps the time that the client says it had before it was uploaded: in `X-OC-Mtime`, or failing that in the `Date` of the request. PROPPATCH can also set it, with ownCloud's `DAV:lastmodified` or with the property that Windows uses. [Details](docs/CLIENTS.md#modification-times) |
| Search (RFC 5323) | No index: a search looks at everything in its scope, as a PROPFIND does. [Why](docs/ZFS.md#search) |

## Deviations from the RFCs

Every decision that departs from an RFC is listed here with an ID. IDs are never reused. Tests for
these requirements carry `@Ignore` with the ID (see [Testing](#testing)). D-3253-4 and D-4918-5 are no longer needed.

### Requirements not met

| ID | RFC section | Requirement | What kdav does | Cause |
|---|---|---|---|---|
| D-3253-1 | 3253 §3.1.1 | `DAV:comment` is a required property, including on versions | Not supported | No extra metadata |
| D-3253-2 | 3253 §3.1.2 | `DAV:creator-displayname` is a required property, including on versions | Not supported | No extra metadata |
| D-3253-3 | 3253 §3.15 | MOVE must preserve versioning properties | A moved file loses its link to earlier versions, because snapshots are looked up by path. They can still be read at their own URLs. For the same reason, a new binding of a file has only the versions made after it | Snapshot history |
| D-3253-12 | 3253 §3.2.2, §3.16 | A file that was checked out by a change under a lock is checked in, as a new version, when the lock is removed | It stays checked out until a client sends CHECKIN, or something else makes a snapshot | Versions are made only when a client asks |
| D-3253-13 | 3253 §3.12 | A checked-out file stays checked out until it is checked in | It is checked in again if its dead properties and content type are changed back to what they were in the latest version. Writing the content always counts as a change | No extra metadata: the state comes from comparing the file with the snapshot |
| D-3744-1 | 3744 §5.7 | `DAV:inherited-acl-set` lists other resources that control access | Always empty, although POSIX also requires search permission on every parent directory | POSIX ACLs |
| D-3744-6 | 3744 §8.1 | After an ACL request, the changeable ACEs are exactly the submitted ones, or the request fails | An ACL that gives everyone the access asked for is accepted, but reported in POSIX form: in a fixed order, with ACEs for the same principal merged, and with deny ACEs only where they make a difference. A user with an ACE of their own can also have less than asked for, if a group that they are in is granted more: that is then reported as a deny ACE | A POSIX ACL has one entry per user or group and no order, and a user's own entry replaces those of their groups |
| D-4918-1 | 4918 §9.2 | PROPPATCH makes all of its changes or none | Holds for every failure except a crash or power cut, which can separate a change to `getcontentlanguage` from the others | The language has its own attribute, `user.xdg.language` |
| D-4918-2 | 4918 §14.26 | `xml:lang` in scope is stored with a property | Dropped from `getcontentlanguage`, whose value is a language tag, not text in a language | The attribute is plain text |
| D-4918-3 | 4918 §8.8 | `Last-Modified` at a URL increases whenever its content changes | Not after a MOVE of a file that is older than one deleted from the destination earlier, or in a replaced collection. The ETag still changes | A moved file keeps its modification time |
| D-4918-4 | 4918 §8.6, §8.8 | `Last-Modified` at a URL increases whenever its content changes, and it and the ETag stay the same otherwise | A client can give a file any modification time, also an older one or the one that it has. If that changes the time but not the content, the ETag changes too. Different content still never has the same ETag | Files keep their original modification time |
| D-6578-1 | 6578 §3.5.2 | A member added and then removed between two sync requests must be reported as removed | Not reported: it is in neither snapshot | Snapshot sync |

### Optional features left out

The RFCs allow these to be missing, but a client may notice.

| ID | RFC section | Feature | Cause |
|---|---|---|---|
| D-3253-5 | 3253 §4 | `checkout-in-place`: CHECKOUT, UNCHECKOUT, and `DAV:keep-checked-out` in CHECKIN. CHECKIN itself works, because without it nobody could make a second version, but the `DAV` header does not have the token | No extra metadata: nowhere to store checked-out state |
| D-3253-6 | 3253 §8 | `label` | No extra metadata |
| D-3253-7 | 3253 §6 | `workspace` | Snapshot history is linear |
| D-3253-8 | 3253 §9 | `working-resource` | Snapshot history is linear |
| D-3253-9 | 3253 §11 | `merge` | Snapshot history is linear |
| D-3253-10 | 3253 §13 | `activity` | Snapshot history is linear |
| D-3253-14 | 3253 §5 | `version-history` | Not wanted |
| D-3253-15 | 3253 §12 | `baseline` | Not wanted |
| D-3253-16 | 3253 §14 | `version-controlled-collection` | Not wanted |
| D-3253-11 | 3253 §3.13 | Deleting a single version; refused with `DAV:no-version-delete` | A snapshot holds versions of many files |
| D-3744-2 | 3744 §5.5 | Deny ACEs that a POSIX ACL cannot express, such as one for a group that comes before a grant for somebody who could be in it; refused with `DAV:no-ace-conflict` | POSIX ACLs only grant, and have no order |
| D-3744-3 | 3744 §5.5.1 | ACEs for `DAV:authenticated`, `DAV:unauthenticated` and `DAV:self`; refused with `DAV:allowed-principal` | POSIX ACLs cannot store them |
| D-3744-4 | 3744 §3 | Granting `write-content`, `write-properties`, `bind` or `unbind` separately; marked abstract under `DAV:write` | POSIX has one write bit |
| D-3744-5 | 3744 §3.5-3.8 | Granting `unlock`, `read-acl` or `read-current-user-privilege-set`, which are marked abstract, or `write-acl`, which only the owner has, as a protected ACE | POSIX has no equivalent |
| D-5323-1 | 5323 §5.16 | `contains`, which searches the contents of files, and so `score`; refused with 422 | ZFS has no index of contents, so each search would read every file |
| D-5842-1 | 5842 §4 | Bindings to collections; refused with `DAV:binding-allowed` | ZFS cannot hard link directories |
| D-5842-2 | 5842 §4, §6 | Bindings across datasets; refused with `DAV:cross-server-binding` | Hard links cannot cross datasets |
| D-5842-3 | 5842 §3.2 | `DAV:parent-set` | ZFS cannot say where a file's hard links are without a scan of the whole dataset |

### Limits within the RFCs

These conform, and are recorded so nobody mistakes them for bugs. They need no `@Ignore`.

- **Sync tokens expire after 7 days.** RFC 6578 §3.2 says to invalidate tokens "only when absolutely
  necessary", and gives limited change storage as an acceptable reason.
- **Other datasets are synchronized on their own.** A dataset mounted in a collection has its own snapshots, so a
  report on the collection has 403 with `DAV:sync-traversal-supported` for it, as §3.3 describes. If it is mounted
  over a directory that a client already knows, the client is not told.
- **`If` with a sync token is not a lock.** Two requests at the same moment can both find that nothing has changed,
  if they change different members.
- **A resource's dead properties can total 32K; more is refused with 507.** This is the most that ZFS
  can replace atomically. Above it, a crash or a full disk could lose every property. See
  [docs/ZFS.md](docs/ZFS.md#dead-properties).
- **A resource's locks can total 16K; more is refused with 507.** That is about 50 shared locks. The
  reason is the same.
- **`depth-noroot` works only for PROPFIND.** Servers may ignore any preference (RFC 7240 §2), and other
  methods ignore this one.
- **`return=representation` is ignored when an upload is refused with more than 1 MiB still to come.** Many
  clients read nothing until they have sent everything, so sending the file would leave both sides waiting.
- **POST to a collection uses the `Slug` header as the new file's name**, as RFC 5995 §3.3 allows. Slashes
  and control characters become dashes, and dots and spaces are trimmed from both ends. If the name is
  taken, a number up to 99 is added, and after that a random UUID. Without a `Slug`, the name is just a
  UUID.
- **POST from a page on another website is refused with 403.** Browsers let any page send a POST to any
  server without asking it first, so a hostile page could otherwise add files. A website on a different
  host cannot use POST even if the application that embeds kdav allows it through CORS.
- **An upload over a file needs room in the server's temporary directory if the user may not add to the
  collection.** Otherwise it is stored next to the file until it is complete. COPY then writes straight over the file.
- **COPY over a file leaves its owner and ACL alone.** RFC 5842 §2.3 wants it to stay the same resource. RFC 3744
  §7.4 wants the ACL that "an individual resource creation request (e.g., MKCOL, PUT)" would give, and PUT over
  a file leaves the ACL alone too. A new copy gets the ACL of a new file.
- **Password guessing is not slowed down.** Each failed login is logged with the address it came from.
- **Extended MKCOL creates only plain collections.** Any other `resourcetype` gets `valid-resourcetype`,
  as RFC 5689 §3.3 requires, because kdav has no special kinds of collection yet.
- **Quota properties are on collections only**, and give the same figures as `df`. RFC 4331 §2 to §4
  allow this. What the figures leave out is listed in [docs/ZFS.md](docs/ZFS.md#quota).
- **Locks last an hour by default and at most 7 days.** RFC 4918 §6.6 leaves the timeout to the server.
- **A Depth infinity LOCK that a locked member prevents returns 207, with 423 for that member.** RFC
  4918 contradicts itself here: §7.4 asks for a 423 response and §9.10.3 for a 207. kdav follows
  §9.10.3, which is more specific and has an example.
- **A locked file is locked under all of its hard links**, as RFC 5842 §9 requires. For a lock on a collection,
  this leaves out hard links that another program adds while the collection is locked. It also means that a
  collection cannot be locked if it has files that the user may not change and that have other hard links.
- **BIND and REBIND keep a lock on the URL that they replace**, and it then covers the new resource. RFC 5842 does
  not say. MOVE does the same (RFC 4918 §7.6).
- **BIND needs more than read access to the file.** Linux lets users link only files that they own, or can both
  read and write (`fs.protected_hardlinks`).
- **REBIND and MOVE cannot replace the collection that the source is in.** RFC 4918 §9.9.3 has the destination
  deleted first, and the source would go with it.
- **A file restored from a backup into a new dataset gets a new `DAV:resource-id`.** It is a new resource as far as
  RFC 5842 §2.7 is concerned.
- **Clients that do not know RFC 4437 cannot delete or rename a redirect reference itself**, only the collection
  that it is in. §5 requires every request for a reference to be redirected unless it has the
  `Apply-To-Redirect-Ref: T` header, so such a client may act on the target instead.
- **Redirect loops are not prevented.** RFC 4437 §17.2 leaves this open. kdav never follows a redirect itself, and
  clients give up after a few.
- **A relative target stays as it is when its reference is moved or copied**, so it can lead somewhere else from
  there. RFC 4437 §10 resolves it against the reference's current URL.
- **The target of a redirect can have 8K; more is refused with 507.** Many clients refuse a longer header.
- **Redirects are sent only to users who may read the reference's file.** Others get 403 for GET, as with any file
  that they may not read.
- **UPDATEREDIRECTREF needs the `write-properties` privilege.** RFC 3744 does not say which it should be.
- **`getcontenttype` and `creationdate` are protected.** RFC 4918 §15.1 and §15.5 allow this. PUT sets
  the content type.
- **MOVE to another dataset returns 502.** RFC 4918 §9.9.4 allows this. COPY between datasets works.
- **A resource cannot be moved to another spelling of its own name.** On a dataset with `normalization` or
  `casesensitivity=insensitive` both are the same resource, so MOVE has 403, as RFC 4918 §9.9.4 recommends. That
  includes changing only the case of a name. [How names are found](docs/ZFS.md#names).
- **The property `executable` is the file's permission to execute.** It comes from Apache's `mod_dav_fs`, and davfs2 and
  cadaver use it. No RFC defines it. Only the owner of the file and root can set it, as with `chmod`. Apache gives the
  permission to the owner alone, but kdav gives it to everybody who can read the file, because files can be shared
  between Linux users. COPY keeps it. [Details](docs/ZFS.md#executable-files).
- **GET on a collection returns a page for browsers**, unless it asks for a mount document. RFC 4918 §9.4 leaves the
  response open. The page is the module `kdav-web`. It can be sorted with `?C=N&O=A`, like the pages of Apache and
  nginx. Because GET sends its type, a collection has the property `getcontenttype` (§15.5). The page has no length,
  entity tag or date: §15 would want the first two as properties as well, and the date of a collection does not change
  with the files in it. Its script, style and images are at `/.kdav-listing/assets/`. Their names change with their
  content, so browsers can keep them for good. They can only be read, and are not WebDAV resources: PROPFIND has 405.
- **The page can change a collection only with WebDAV.** Its script sends PUT, MKCOL, MOVE and DELETE, so there is
  nothing on the server that only the page uses. It offers only what the user has the privileges for, and the server
  checks them as always. Other sites cannot show the page in a frame, where they could trick people into a click.
- **GET can ask for one range of bytes.** With several, the answer is the whole file, which RFC 9110 §14.2 allows. A
  download that `If-Range` continues needs the entity tag: a date is not enough, because a file can change twice in one
  second (§8.8.2.2). macOS sends a date, so it starts again.
- **A mount document names the collection itself**, without `dm:open`, which RFC 4709 §3.3 makes optional. The user
  may not have access to the collections above it.
- **Only the types that XML Schema defines are checked**, apart from `ID`, `IDREF`, `ENTITY` and `NOTATION`, which
  need a whole document. RFC 4316 §3 leaves the choice open. A property with any other type is stored with it, but the
  response to PROPPATCH does not confirm the type.
- **Quota properties are sent without a type.** RFC 4316 §3 asks for types only where they tell the client something,
  and RFC 4331 already says that these are numbers.
- **An ordered collection has room for 16K of names; a change that needs more is refused with 507.** Adding members at
  the end usually still works. See [docs/ZFS.md](docs/ZFS.md#collection-order).
- **A member that MOVE renames within an ordered collection keeps its position.** RFC 3648 §6.1 leaves this open.
- **ORDERPATCH needs the `write-properties` privilege, and a `Position` header needs `bind`.** RFC 3744 mentions
  neither.
- **Symlinks and special files are not served**, so nothing outside the served directory is reachable.
- **The names `.zfs` and `.kdav-*` are reserved** at every level, for snapshots, principals, the files of the page for
  browsers, and unfinished uploads and copies.
- **Principals are system users and groups only.** Accounts in `config.json` that share a Linux user share its
  principal, because file permissions cannot tell them apart.
- **Everyone who is logged in can find the Linux users in `config.json` and their groups**, to give them access.
  Visitors who are not logged in find nobody. Any other user or group has a URL too, because files can belong to
  them, but that shows only their number, and they can be in an ACL only if they already are.
- **`DAV:group-member-set` lists only users who can be found.** The group can have other members in Linux.
- **Principals support only OPTIONS, PROPFIND and REPORT.** RFC 3744 §2 asks only for PROPFIND. Their `DAV` header
  has only `bind` and `access-control`, which RFC 5842 §8.1 and RFC 3744 §7.2 want from everything on the server, and
  `version-control` and `update`, which RFC 3253 wants wherever any of its properties or reports are supported. Class
  `1` would promise PROPPATCH, COPY and MOVE too. The same goes for versions.
- **ACLs are reported with deny ACEs.** RFC 3744 §6 models UNIX permissions this way. `DAV:acl-restrictions` therefore
  has `no-invert`, but not `grant-only`.
- **Nobody is asked to send ACEs that make no difference.** Whoever an ACL request leaves out gets no access, so
  there is no `required-principal`.
- **An ACL can have 256 ACEs.**
- **ACL changes on a collection do not reach existing members.** New ones get the same access for everyone as the
  collection, through its default ACL. An ACL request replaces any default ACL that was set by hand.
- **Only the owner of a file can change its ACL**, or the Linux user root, as with `setfacl`.
- **In `config.json`, denying `write` also denies `write-acl`.** RFC 3744 keeps them apart, but otherwise somebody
  who may only read could give others access.
- **A collection's members show that they exist even to users who may not read them.** They are reported with 403
  and `DAV:need-privileges`, because Linux lists their names too.
- **`DAV:principal-property-search` searches only `displayname`**, for any part of it, in any case.
- **`DAV:expand-property` answers with 507 for the rest once it has expanded about 8 million characters.** A small
  request could otherwise ask for an endless response.

- **A snapshot that something else makes puts every file in it under version control**, and checks in those that
  have changed. RFC 3253 §3.5 lets a server do that by itself. Snapshots for sync do not count.
- **Snapshots for versions never expire.** They keep the space of what is deleted or overwritten afterwards, anywhere
  in the dataset, until an administrator destroys them. Whoever may change a file can make them.
- **A version is gone when the last snapshot of it is destroyed.** RFC 3253 §3.13 allows this. The next version then
  has the one before it as its predecessor.
- **A file that is replaced instead of changed starts a new history.** Many editors, and DELETE followed by PUT, do
  this. It is a new resource, and the versions of the old one can still be read at their own URLs.
- **UPDATE is refused while a file has changes that are in no version.** RFC 3253 §7.1 describes it only for files that
  are checked in, and the changes would be lost. The client has to send CHECKIN first.
- **`DAV:auto-version` is always `DAV:checkout`, and protected.** RFC 3253 §3.2.2 lets a server fix its value.
- **A version can be read only by those who could read the file then and can read it now.** Once the file is gone, only
  the permissions that it had then count.
- **UPDATE needs the privileges `write-content` and `write-properties`, and `read` for the version.** RFC 3744 does not
  mention it. VERSION-CONTROL and CHECKIN need `write-properties`, as appendix B says.
- **Properties of the parts of RFC 3253 that kdav does not have cannot be set by clients.** They would otherwise look as
  if they meant something. The error is `DAV:supported-live-property`.
- **No collection lists the URLs of versions**, which RFC 4918 §5.1 allows. The `version-tree` report does.
- **If the snapshot of an UPDATE is destroyed, the file seems to have been changed since the version before it.**
  Nothing else says that it went back to an earlier one.

- **A search takes as long as listing everything in its scope**, which is about half a second for 50,000 files.
- **Comparing a property that is not defined is neither true nor false.** RFC 5323 contradicts itself: §5.5.3 says that
  such values are less than all others in comparisons, but appendix A and the example in §5.11.1 that the result is
  unknown. kdav follows the latter for conditions, and the former for the order of results, where §5.6 repeats it.
- **A sorted search result has at most 100,000 resources.** The response then has 507 for the request-URI, as §2.3.1
  describes. A result that is not sorted has no limit. If the client itself asked for only so many, there is no 507.
- **A search can have 1,000 operators and 100 scopes.** More are refused with 422. Each operator has to be tried on
  every resource, and everything in each scope has to be looked at.
- **Text is compared character by character**, in the order of Unicode's numbers, not in the alphabetical order of any
  language. Case matters unless the query has `caseless="yes"`.
- **A property that a client has given a type (RFC 4316) is compared as that type** if the value in the query fits it,
  as RFC 5323 §5.10 allows. In a sorted result, values of different types come one type after the other.
- **A date or time without a time zone counts as UTC** in a search. XML Schema leaves the order of such values open.
- **Typed literals can be numbers, booleans, dates, times, strings and URIs.** Other types of XML Schema, such as
  `duration`, get 422.
- **Members that the user may not read count as if they had no properties**, as RFC 5323 §7 requires. A query for what
  does *not* have a property therefore finds them. They are reported with 403, as in a PROPFIND.
- **SEARCH needs the `read` privilege**, for the request-URI and for each scope. RFC 3744 does not mention it. It works
  on every file and collection, with any scopes on the server.

## Open questions

None at the moment.

## ZFS checks

Run on the test pool on 2026-12-24 with OpenZFS 2.4.5 (module) and 2.4.1 (tools). All passed:

- [x] A non-root user with `zfs allow` can create, diff and destroy snapshots on Linux
- [x] `zfs diff` reports a change that touches only extended attributes, on files and directories
- [x] A non-root user can read old versions through `.zfs/snapshot`

A file created and deleted between the snapshots was absent from the diff, which confirms D-6578-1.

The delegation used was `zfs allow <user> snapshot,destroy,mount,diff,hold,release <dataset>`.

Run on 2026-12-25, for RFC 6578:

- `zfs diff` reports a file with several hard links under only one of them, even if all are still there.
- With 50,500 files and directories, `zfs diff` took 0.02 s if nothing had changed, 0.6 s for 50 changed files and
  5.6 s for 500. Comparing the snapshot with the directory took 0.4 to 0.8 s each time.
- `zfs destroy` sometimes fails with "dataset is busy" right after something in the snapshot was first looked at. It
  works a moment later.
- In a user namespace, ZFS says that the dataset does not exist.
- After a snapshot is destroyed, its directory in `.zfs/snapshot` can still be opened if it was looked at before, but
  is empty. Only the list of what is in `.zfs/snapshot` is right.

Run on 2026-12-25, for RFC 3253:

- A file has the same inode number and creation time in every snapshot, and its `ctime` puts them in order. One that is
  deleted and created again has another inode number.
- Changes to locks and permissions change only `ctime`.
- `zfs snapshot` takes 15 to 20 ms. The first look into a snapshot takes about 4 ms, because Linux mounts it, and
  again after 5 minutes without use. Later ones take microseconds.
- With 100 snapshots, finding the versions of a file takes about 2 ms, or 0.5 s if none of them is mounted. Asking for
  `DAV:checked-in` in a folder of 100 files took 0.2 s. `allprop` does not include it, and is as fast as before.

Run on 2026-12-25, on a dataset with `normalization=formD` and `acltype=off`:

- An ACL that names a user or group is refused with `DAV:allowed-principal`. All other tests passed.
- Linux remembers both spellings of a name separately. After a file is deleted by one, it can still be opened by the
  other, and what is written there is lost. This happens without kdav too. Such a file has a link count of 0.

## Testing

### Standards tests

All RFC conformance tests live in `kdav-core`, with one folder per RFC:

```
kdav-core/src/test/kotlin/io/bouckaert/kdav/
├── standards/
│   ├── rfc3253/
│   ├── rfc3648/
│   ├── rfc3744/
│   ├── rfc4316/
│   ├── rfc4331/
│   ├── rfc4437/
│   ├── rfc4709/
│   ├── rfc4918/
│   ├── rfc5323/
│   ├── rfc5397/
│   ├── rfc5689/
│   ├── rfc5842/
│   ├── rfc5995/
│   ├── rfc6578/
│   └── rfc8144/
├── client/
│   ├── cadaver/
│   ├── curl/
│   ├── davfs2/
│   ├── davix/
│   ├── firefox/
│   ├── gvfs/
│   ├── libreoffice/
│   ├── macos/
│   ├── office/
│   ├── photosync/
│   ├── rclone/
│   └── windows/
└── (everything else)
```

- Together, the tests cover every testable server requirement of each RFC, through the library's
  public HTTP behaviour.
- Each test names the RFC section it covers and asserts what the RFC says, not what kdav does.
- Each test has a doc comment with a quote from the RFC, a link to its section, and an explanation of how the test shows
  this. It also says what is kdav's own choice. For a deviation, it has the reason and what kdav does instead.
- Every deviation has at least one test in the folder of its RFC, annotated with its ID:

  ```kotlin
  @Ignore("D-6578-1: a member that was added and removed between two snapshots is in neither")
  @Test
  fun `3_5_2 a member that was added and then removed`() = ...
  ```

- If the deviation is an optional feature that is left out, the test asserts what the RFC requires of a server that has
  the feature.
- `@Ignore` in `standards/` is only for deviations listed above. Unfinished work and failing tests
  never use it; tests arrive with the feature they cover.

### Client tests

`client/` has one folder for each client. A test repeats what that client sends when somebody does something with it,
like saving a document, and checks what the client needs from the answers and what is on disk afterwards. The requests
go over a real connection exactly as the client writes them.

- Each file says where its requests come from: a recording of the real client, its source, or logs that others have
  published. [docs/CLIENTS.md](docs/CLIENTS.md) has an overview.
- Each test has a doc comment that says what somebody does with the client, and what is special about its requests.
- If nobody has published what a client sends for some step, the test says that its request is a guess.
- What a client expects never overrides an RFC. If they conflict, it is a deviation.

### Other tests

Anything else lives outside `standards/` and `client/`: ZFS storage, configuration, internal
units, and kdav's own behaviour, such as the refusals chosen for deviations.

### litmus

`kdav-server` runs [litmus](https://github.com/notroj/litmus), an independent WebDAV conformance
suite, against the real server as part of `./gradlew build`. Each litmus check is reported as its own
test. litmus must be installed: if it is missing the test fails, with instructions.

### ZFS in tests

Tests that touch storage run on a real ZFS dataset, not a substitute. If none is available they fail
with a clear message instead of being skipped. Quota tests need a second dataset with a small limit,
because setting a quota takes root. [CLAUDE.md](CLAUDE.md) has the command that creates it.

## Order of work

1. **Base:** RFC 4918, starting with GET, PUT, DELETE, MKCOL and PROPFIND
2. **Small extensions:** RFC 4331, 5689, 8144, 5995
3. **Identity:** authentication and principals, RFC 5397
4. **Structure:** RFC 5842, 4437, 4709, 4316, 3648
5. **Access control:** RFC 3744, and the `REPORT` parts of RFC 3253 it needs
6. **Snapshots:** RFC 6578, RFC 3253
7. **Search:** RFC 5323

An RFC is done when each requirement has a passing test or an `@Ignore` with a deviation ID.
