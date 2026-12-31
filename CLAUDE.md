# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

kdav is a WebDAV server and embeddable library in Kotlin, backed by ZFS. kdav-fuse is a client that mounts it on Linux.
README.md covers configuration, acting as Linux users, snapshots, mounting, and how to prepare the ZFS datasets and
packages that the tests need.

## Commands

```
./gradlew build                                                     # compile everything and run all tests
./gradlew :kdav-core:test --tests '*standards.rfc4918*'             # the tests of one RFC
./gradlew :kdav-core:test --tests '*rfc4918.PutTest'                # one class
./gradlew :kdav-core:test --tests '*rfc4918.PutTest.9_7_1*'         # by the section that starts a test's name
./gradlew :kdav-server:test --tests '*LitmusTest'                   # the external litmus suite
./gradlew :kdav-fuse:test --tests '*RemoteFilesTest'                # some of the FUSE client, with each compression
./gradlew :kdav-fuse:test --tests '*RealServerTest'                 # kdav-fuse and kdav-server as real processes
./gradlew :kdav-web:test                                            # the browser page, in Chromium and Firefox
./gradlew :koverLog :koverHtmlReport                                # test coverage, in build/reports/kover/html
./gradlew :kdav-server:run --args=/absolute/path/to/config.json     # run the server
cd kdav-web && npm install && npm run dev                           # work on the browser page, with kdav running
```

- There is no lint task. Detekt runs only in IntelliJ, and `kdav-web` is only type-checked (`tsc`, part of the build).
- Gradle does not know about the ZFS datasets or `KDAV_TEST_ROOT`. After changing those, add `--rerun` to a test task, or
  it may be skipped as up to date.
- The build fails if the tests run less than 98% of all lines or take less than 95% of all branches (`koverVerify`).
  Programs that tests start with `javaCommand`, such as the server of `LinuxServer`, count too, and so does the
  `kdav-fuse` that `MainTest` starts. Many of the branches that are left are made by the compiler and cannot be taken.
- Storage tests fail rather than skip without a writable ZFS dataset.
- Dependency versions are in `gradle/libs.versions.toml`, except those of npm packages, which are in
  `kdav-web/package.json`. What all Kotlin modules have in common is in the `build.gradle.kts` of the root.

## Architecture

`kdav-web` (TypeScript, Vite) → resources of `kdav-core` (protocol and storage) → `kdav-server` (config file, Netty,
`main`). Protocol logic belongs in `kdav-core`, which has Kotlin's explicit API mode on. `kdav-fuse` is a program of its
own that only speaks HTTP with the server. Only its tests use `kdav-core` and `kdav-server`. `kdav-compression` is the
one thing that both sides share: zstd through libzstd and the foreign function API, gzip with Java's own classes, and
the names of both in HTTP. It has to stay as small as `kdav-fuse`, and without libraries of Java.

### The packages of kdav-core

Groups of packages know each other by interfaces, and each class, interface or object has a file of its own. The
exception is one that only serves another: that is declared inside it, and is private if possible. If only top-level
functions use it, it is private in their file.

- The root package is the public API. `authentication` is behind it, and anything can use `xml` and `uri`.
- `protocol` is HTTP and WebDAV. `protocol.method` has a `DavMethod` for each HTTP method, and most other packages have
  one feature each. Of storage, they know only the public interfaces and values in `storage` itself.
- `storage` is that contract. `ResourceStore` consists of an interface for each role (`LockStore`, `SyncStore`, ...).
- `storage.engine` keeps resources in files and directories. It uses only the next two.
- `storage.metadata` is everything that kdav itself records in the file system. `Schema` has all extended attributes,
  `ReservedNames` the names of hidden files, and `SnapshotNames` those of snapshots.
- `storage.filesystem` has interfaces for all that kdav needs from the file system. `storage.zfs` and `storage.linux`
  implement them, and nothing else accesses files.

Parts are put together only in `Protocol`, `UserParts` (for the engine) and `ZfsStore`.

### A request

1. `Route.webDav` (`WebDav.kt`) authenticates. `WebDavTree` then makes an `Exchange`: the call and its target, what the
   user may do, and the store, with `store.actingAs(user)`.
2. `WebDavTree` looks up the `DavMethod`. Before that answers, it refuses URLs that are not UTF-8, handles redirect
   references, refuses bodies that would be ignored (`takesBody`) or that it cannot decompress, checks the `If` header,
   and sends paths under reserved roots to their `ReservedUrls`: principals and the files of the browser page. These
   have URLs, but are not resources in the store.
3. The method checks privileges with `rights.require(...)` and calls the `store`. The packages of the features parse and
   write what it needs. Whatever else can be wrong is checked after the privileges and before `checkPreconditions`.
4. Failures are exceptions. The store throws `StoreException` with a `Reason`, which knows nothing about HTTP;
   `StoreFailures.kt` maps each reason to a status and a precondition code. Protocol code throws `DavException`.

Responses of any size are written to Ktor's channel, which suspends while the client is slow (`FileContent`,
`MultiStatus`). Do not use `respondOutputStream`: it keeps one of 64 threads for as long as the client takes. What is
short is finished before it is sent, so that it has a `Content-Length` (`respondMultiStatus` and
`WrittenContent.prepared`). Without one, the end is sent separately, and through a proxy that can take tens of
milliseconds more, for each request.

A folder can have any number of files, so nothing between the disk and the client may wait for all of them. The store
gives them in parts (`membersInParts`), each in a `session.io` of its own, and PROPFIND and the browser page send what
they have about each part at once (`flush`). They do not do that after the last one, so that the end comes together with
it. Files are in no order, except in an ordered collection (RFC 3648), which is a single part. The store reads the next
part while the last one is sent, because the two would take much longer in turns.

A PROPFIND can also ask for the folders above its own and for the lists of others (README, `ListsRequest`).
`MemberLists` writes these after the first list. A client takes each for complete, so whatever does not fit or cannot
be read has to be left out as a whole. `respondMultiStatus` waits a moment before it sends the start of an answer,
because more may come, but not for longer than a `flush` allows.

`protocol.compression` decides how an answer is compressed (`negotiateCoding`) and does it (`WrittenContent`,
`AnswerBody`). `receiveBody` undoes it for requests, so nothing else may read a body. Rules that are easy to break:

- Whatever has another coding needs another ETag (`withCoding`), and `Vary` even if it is not compressed this time. When
  reading, conditions are about the one ETag of that answer. When writing, any of the same version will do.
- `Content-Length` of a request is that of the compressed body. Limits, and the ranges of `PATCH`, are about what comes
  out, because a few bytes can become very many. With zstd, the client also decides how much memory that takes, so only
  so many such bodies are read at the same time (`zstdBodies`).
- `Range` counts the bytes of the file, and a part in `bytes` is never compressed. `RangeUnit` has the units that are.
  `Accept-Ranges` has them only for OPTIONS, because some clients compare it with exactly `bytes`.
- If the server cannot send all of something compressed, it has to fail. Finishing it would make it look complete.
- `AnswerBody.flush` also flushes the encoder. Without that, the start of a list would wait for the rest.

`kdav-server` also accepts HTTP/2 without TLS (h2c), only from clients that start with it. Ktor's support for that lacks
a few things that HTTP/1.1 has, such as limits on what it keeps in memory. `CleartextHttp2.kt` and `Http2Bodies.kt` add
them, so do not set `enableH2c` without those. `Http1Bodies.kt` makes the body of a request fail if the connection is
lost or a chunk is invalid, which Ktor would take for its end. `CutOffAnswers.kt` closes the connection if an answer fails, before Ktor knows,
which could otherwise still send the regular end. `Http1Requests.kt` gives Ktor only one request of a connection at a
time, and closes the connection so that the last answer arrives. If a client waits for `100 Continue`, it gets that only
when something reads the body, so whatever can be refused without the body has to be checked before. There is no support
for HTTP/1.0, on purpose.

A new `DavMethod`, `LiveProperty` or `Report` has to be listed in `Protocol`, in the order that clients get. What a
resource supports is stated in more places that have to agree: `SupportedMethods` (for `Allow`) and `ComplianceClasses`
(for the `DAV` header). What kdav has invented itself is in the README, because others can only know it from there.
`Described` is what PROPFIND, REPORT and SEARCH work on, whether it is a resource or a principal.

### Storage

The doc comments of `ResourceStore` and its roles are the contract. `ZfsStore` is the only implementation: a
`StorageEngine` on a `ZfsFileSystem`. There is no database: all state is in the file system.

- Collections are directories and everything else is a regular file. Symlinks and special files are not served.
- Dead properties, locks, bindings, redirects and member order are extended attributes, with size limits that keep ZFS's
  writes of them atomic. People have files with these, so their names and formats must stay as they are.
- Files have exactly the modification time that a client gives them, which can be the same for different content. So
  whatever sets it also writes a new `Schema.version`, before the time. That is part of the ETag, and sync compares it.
- Bindings (RFC 5842) are hard links, so a file can have several paths. Access control (RFC 3744) is POSIX ACLs.
- Sync tokens (RFC 6578) come from ZFS snapshots, which expire.
- There are no versions of files. What is left of RFC 3253 (REPORT, `expand-property` and the `supported-*-set`
  properties) is there because other RFCs require it.
- Names that start with `.kdav-`, and `.zfs`, are reserved and hidden.

The engine has a class for each role of the store. Those are in packages that do not use each other: what they need from
one another are the interfaces in `storage.engine.part`. Rules inside the engine that are easy to break:

- Files are accessed in `session.io { }`, which switches to the dispatcher and to the user's Linux identity, and
  translates exceptions. That identity belongs to the thread (`ThreadUser`, by `setfsuid`), so a block must not suspend
  or move to another thread, and virtual threads cannot be used. `asServer { }` goes back to the identity of the
  process.
- Uploads are the exception (`session.receive`), because writing the body suspends. It goes to a hidden file that was
  opened as the user, and only the commit runs in `asUser { }`. Checks before the upload are repeated in the commit.
- A request can be cancelled just when `session.io` is done, and then nobody gets its result. What has to be closed is
  therefore opened with `session.open` or `session.whileOpen`.
- Whatever is not finished yet is in a `HiddenPlace`. Closing that deletes what is still there, even if the directory
  was moved or the user lost permission, and `Leftovers` finds what a crash left. Both use more than the user's
  permissions, so never put anything there that existed before. A directory that makes way for something is renamed
  instead (`Removal.deleteAtOnce`), and deleted only as the user.
- A new thread starts with the identity of the thread that starts it. Whatever starts one that stays must do so as the
  process, like `Inotify`.
- If a change has several parts and one fails, each of the others has to be undone in an `undoing { }` of its own. On a
  full disk, undoing one can fail too, and that must not keep the rest from being undone.
- Changes go through `coordinator.change(entries) { }`. It holds `changes` for reading and the mutexes, striped by
  inode, of all entries. Take all of them in one call: nesting can deadlock. Changes to WebDAV locks go through
  `changeLocks`, which holds `changes` for writing.
- Files are overwritten in place, as a whole or only a part (`Upload.offset`), while clients can still be reading them.
  Do that only with `FileUpdates`, which first tells `OpenFiles`, so that nobody gets the start of one version and the
  rest of another. It also makes sure that there is room before it changes anything. Other programs do not tell
  `OpenFiles`, so it looks at the date and the size after each read. If they are different, the file must still have
  what was read last.
- `User.allowed` limits what a user can do at which paths, like file permissions that belong to paths. `AllowedPaths`
  checks that, and everything that reads or changes a file for a user has to ask it for the right `Privilege`, for each
  member too if it is about a whole collection. For `Bind` and `Unbind`, what counts is the path of what is added or
  removed. `Resource.allowed` of a collection can only say that they may be possible in there, so the store has to
  check them. Whatever gives a file another path also needs `requireNoMore`, or that would be a way around the rules.
  `ReadProperties` is to list a collection or see a file's properties, and `ReadContent` to open a file. For clients
  both are `DAV:read`, because RFC 3744 has only that. Whatever passes on a whole file needs both (`requireReadable`).
- The `check` and `update` callbacks run while those are held, so preconditions are evaluated right before the change.
- On datasets with `normalization` or `casesensitivity=insensitive`, a file is found by several names. Compare paths
  only after `ResourceFiles` has given the stored spelling.
- What Java cannot do with files is in `storage.linux`, through the foreign function API. That is why everything runs
  with `--enable-native-access=ALL-UNNAMED`.

### The browser page

GET on a collection returns a page. `Listing` fills `{path}`, `{rows}` and `{can}` in the built `index.html` of
`kdav-web`. The script adds changes and a search, for which it makes ordinary WebDAV requests. It makes the rows of
search results itself (`search.ts`), and they have to be like those of `Listing`. If somebody types more, it looks for
that in the results that it has, so it has to compare names like the server (`foldCase`).

The rows are sent while the store still looks for more files. That is why they are in no order, with sizes in bytes and
times to the second: `rows.ts` puts them in order while they arrive, and shows them for people. The script is `async`,
so the end of the page is not there yet when it starts. Chromium does not match `:last-child` in a table that is still
arriving, nor does it tell the script if the connection is lost. Without JavaScript, `<noscript>` leads to
`?action=sorted`, which the server puts in order, and for which it does need all members first. The two orders have to
agree (`Listing.Order` and `rows.ts`).

While the page is visible, `?action=watch` sends it an event when something has changed (`WatchStore`, with inotify),
and it asks for the list again. The events say nothing about what has changed, so they need no snapshots and no other
check of permissions. `?action=rows` is only the rows. The last one always has the version of the list, which is known
only then, and without it the list is not complete. `ListingVersions` remembers which rows there were in the last lists.
If the script says which one it has (`since`), the answer has only what is different, which `list.ts` puts together.

Without compression, which a client does not have to support, rows are nearly all that is sent, so they have nothing
twice: no end tags, classes or titles, and only relative URLs. The style finds the picture for a file by the end of its
`href`, and the script takes the name from there too. These pictures are inside the built style, so that they need no
requests of their own, which browsers would only make after they have the style and the list.

After a change to `index.html`, rebuild and restart kdav.

### kdav-fuse

It runs all the time on people's computers, so it has to be small: no libraries but Kotlin's own and jFUSE, apart from
`kdav-compression`, and options for Java in `build.gradle.kts` that save memory. Measure before and after you change
those, or anything that happens for each request. The packages know only those before them:

- `client` is WebDAV with Java's `HttpClient`, which has HTTP/3. `WebDavClient` has a method for each kind of request,
  and the rest of the package is what that needs.
- `file` is what makes a file system of it. `RemoteFiles` has the operations, `OpenFile` is a file that programs have
  open, and `Handle` is one of these programs. `Folders` asks for lists, which also have the answers about single
  files, and programs read a `Listing` while it arrives.
- `mount` is FUSE. `KdavOperations` translates between the kernel and `RemoteFiles`, and `Native` has what jFUSE lacks,
  by reflection and offsets into the structures of libfuse. Check these after every update of jFUSE.
- `sleep` knows none of these. `SleepWatch` hears from logind when the computer goes to sleep, through libsystemd and
  the foreign function API, and `Main` has it call `pause` and `resume` of `WebDavClient`.

Rules that are easy to break:

- With `--vanilla` (`WebDavClient.isVanilla`), nothing may be sent that is not in an RFC or in the `PATCH` of SabreDAV,
  even if the server says that it knows it. So whatever is new and kdav's own needs a way to do without, and
  `RealServerTest` has a list of all headers, methods and namespaces that are allowed then. No RFC can set dates or make
  files executable: the first is an error, because programs rely on it, and the second is ignored, like `chmod 600`.
- The `HttpClient` has no threads of its own for callbacks (`Runnable::run`). Whatever it calls, like a `BodySubscriber`
  or a `BodyPublisher`, runs on the one thread that serves all connections, and must not block.
- A request is repeated only if the connection was lost, never after an answer, and only if it can do no harm the second
  time: not if it appends, creates, moves or deletes. The server may have done it already.
- Linux cannot freeze a program that waits for an answer of ours, and then the computer does not go to sleep. So between
  `pause` and `resume` nothing may wait, whatever it is for: `Http` ends all requests and refuses others. That is a
  `PausedException` if the request was not sent or can be sent again, and otherwise the same error as for a lost
  connection. `OpenFile` keeps what it could not send because of that, and everything that depends on it has to fail
  until it is sent. If the last program closes the file before that, it is told that this is lost, so it must not be
  sent later. After `resume`, there is no network for a few seconds, so whatever cannot connect tries again.
- `SleepWatch` holds up the computer until `pause` is done, so that must be quick. It believes only what logind says
  when it asks, because a signal can be old, or from anybody. All this is not enough if `kdav-fuse` is frozen before
  the programs, or together with them, so it has to be a system service (README).
- A write says which version it knows (`If-Match`). If there is another, it is done nevertheless, as on a disk, but then
  the kernel must not keep what it has of the file. What depends on the rest of the file, like making it shorter, or
  replaces another one is not done then.
- If a file is not what the kernel knows when a program opens it, that is `Failure.Stale`: the kernel looks for it again
  and opens it, but only once, and then the program gets the error. So the second time, the file is opened without what
  the kernel knows (`Handle.isDirect`). That needs a look in between (`KernelView.refuseOnce`), because a file that has
  been replaced is first opened by the name to which libfuse has moved it. The kernel cannot look if a program opens a
  file without its name (`/proc/self/fd/5`, or mounted alone in a sandbox, as for thumbnails in GNOME Files). So it is
  also opened if the same thread asks twice (`findCaller`).
- If a read is refused because there is another version, we may just be making that, and the answer is not here yet. So
  `Handle.read` first waits for the `OpenFile`, and keeps it until the program has got something. A `Handle` that is
  added after a change has missed that (`OpenFile.add`).
- The kernel keeps what it is told: the attributes and names for a second, and the content until `KernelView.cached`
  differs from the ETag when a program opens the file. Every change goes through `KernelView`, so that this stays right.
- If the kernel has only a part of a file, a list is not enough to open it, because that can be two seconds too old. The
  rest would then come from another version, which is refused, and the program would get an error. So the server is
  asked, unless the kernel has all of the file (`KernelView.hasAll`).
- Large memory comes only from `Blocks`, of which there are 16. If there is none, things must work without one. What is
  written is compressed into a second block, so without that it is sent as it is. A `Start` has memory of its own, so
  only the last few keep it (`RemoteFiles.remember`).
- `ServerCodings` knows what the server can compress, from the answer to OPTIONS at the start. The server can be
  replaced by an older one after that, or have too many requests with zstd (`zstdBodies`), so a refusal is no error:
  everything that is compressed is in `codings.use { }`, which does it again without. Requests ask for `identity` in
  `Accept-Encoding`, except for lists of folders.
- Java collects garbage only when there is no room for more, and would always have all of its heap by then. So
  `Housekeeping` looks every 10 seconds whether that is worth it, and first has everything forgotten that is too old to
  be used. Whatever remembers something large needs a `forgetOld` that `RemoteFiles.forgetOld` calls, and must work if
  that comes at any time. The heap only becomes smaller with the options for it in `build.gradle.kts`.
- What is written is sent later (`OpenFile.settle`). Whatever reads attributes or content has to settle first, and an
  error has to reach the program at its next write, flush or close. If the program sets the date before that, as `cp -a`
  does, both are in one request (`OpenFile.setModified`).
- Each request is a round trip, which can take longer than everything else, so none may be sent without need. The kernel
  and programs ask for one thing after the other, and these classes ask for what comes next at the same time:
  - `QuotaAhead` for how much room there is, together with the first folder, for as long as programs need that.
  - `Folders` for lists. After a second, the kernel asks again for all folders on the way to a file, one by one, so this
    asks for all of them up to the last one that was used (`askFor`). If a program goes from one folder to the next, it
    also asks for those that follow (`guess`), and for all that is in them if the program goes there too (`goesDeep`).
  - `Start` for a file's attributes and its first bytes, when a program opens it. `FilesAhead` does that for the files
    that follow, if a program opens one after the other.
  - `ReadAhead` for the next part of a file. The kernel sends two reads at the same time, so they arrive in any order.

  `Walk` guesses what follows, and how much of it a program needs within a second. `Succession` has the orders in which
  programs go through a folder: GNOME Files starts with the last folder in it, to count what is in each.

  If several threads ask for the same file at the same time, `KernelView` sends one request for all of them.
- If the server can do that (`hasLists`), all lists that are needed at the same time are one request (`Folders.Answer`).
  The first one is what somebody waits for, so what else comes with it must never hold it up. The `Way` comes before it:
  the folders in which it is, and how much room there is. The server leaves out what does not fit. Whoever waits for
  that must not get an error, so it gets a request of its own (`Listing.giveUp`). In a deep answer, the lists of folders
  are on their way as soon as the list around them has arrived (`expectListOf`), or programs would ask for them again.
  Older servers get a request for each list, as `FoldersTest` shows.
- This must not become a cache, because others can change files at any time. Answers are used within a second at most
  (`EarlyAnswer`), and lists until two seconds after all of them has arrived, which only `Listing` decides. With the
  second of the kernel, that is three. After that, only the names in a list are still used, to guess what follows.
  Neither may be used if we have changed something since (`KernelView.change`), or if there is a newer answer
  (`KernelView.hasNews`). Whatever changes files asks the server itself.
- The kernel asks about each file again after a second, and at once if a program wants to know whether it may execute a
  file and may not. GNOME Files does that with every file. So `Folders.find` rather waits for the list of the whole
  folder, but nobody knows how many questions follow. That is why `Folder.saved` compares what single answers would take
  with how long programs have waited for lists. Even if these are of no use, everything takes about twice as long at
  most. If the server is slow, as with a disk that is busy, a list can take longer than it can be used.
- Nobody may need the lists for which `Folders` has asked. So if there are more than 1000 files, the rest comes only
  while somebody wants it (`Listing.awaitInterest`), or it would take the connection and memory from others. `Entries`
  has the files in as few bytes as possible, and finds names even if the server ignores case. Then only the server can
  say whether it is the same file.
- The answer to a change has the ETag and the date of the new version, so `OpenFile` knows its attributes without
  asking, but only if the last version was the one that it knew. Older servers do not say the date, or anything after
  PROPPATCH, and then it asks.
- Dates are exact if the server said at the start that it knows them (`hasExactTimes`), and otherwise whole seconds.
  They must never be a mixture: programs would think that somebody has changed the file.
- WebDAV can only delete a folder with all that is in it, so `RemoteFiles.deleteFolder` looks first, and the server
  compares when the folder was modified. That has to be the exact time (`X-KDAV-If-Unmodified-Since`), because whole
  seconds do not show what somebody has put there right after the last change.
- A move first goes by what the kernel has been told in the last second (`KernelView.known`). That is safe only because
  the server compares it (`If`, `Overwrite: F`). If it refuses, `RemoteFiles` asks and tries again. If the file is not
  newer than the one that it replaces, the server gives it a new date (RFC 4918 section 8.8), so the old one is set
  again.
- For a folder, the kernel must get all attributes with the names. If it has to ask for each file, `ls -l` takes minutes
  in a large folder. Tests count requests for this (`TestServer.requestsOf`).
- The kernel can want the next part of a list long after that has arrived, and then the attributes in it can be older
  than what it knows. A file would look cut off with them. So `RemoteFiles.isCurrent` decides whether it gets them.
  With only the name, the kernel goes on with what it knows, or asks.
- Each `Listing` has a thread of its own that reads it, so that a slow program does not hold up the connection. If the
  rest is lost, programs get an error after the last file that has arrived, never just the end: they would delete the
  others from a copy. Until the server has said that there is such a folder, nothing is in the list, not even `.`.
- The server cannot go on with a list if the folder is moved. So a move first waits for those that programs here are
  reading (`Folders.await`).

## Tests

- `standards/rfcNNNN/` asserts what an RFC says. Each test's name starts with the section, and its doc comment quotes the
  text with a link and explains how the test shows it. Check the text of the RFC, not memory:
  `https://www.rfc-editor.org/rfc/rfcNNNN.txt`
- `kdav-core` has these for what RFCs ask of servers, `kdav-server` for what depends on its own setup of Netty, and
  `kdav-fuse` for what they ask of clients.
- `checkAnswer` and `MultiStatus` check every answer that a test of `kdav-core` gets, for what RFCs demand of all.
- Where kdav deliberately departs from an RFC or leaves out an optional feature, there is a test with `@Ignore("...")`
  that explains why in full. Never use `@Ignore` there for unfinished or failing work.
- `client/<client>/` repeats what real clients send, byte for byte over a socket (`clientTest`). Doc comments say what the
  client does and why.
- All other tests are in the package of what they test, and most are named after the class or file there. Helpers that
  tests in several packages share are in the root package, and those that several modules share are in
  `kdav-core/src/testFixtures`.
- Most tests use `webDavTest { }` (`WebDavTestScope.kt`), which serves an empty directory on the test dataset with Ktor's
  test host. Those of the store alone use `storeTest { }` (`StoreTestScope.kt`), or extend `StorageTest` if all in a
  class need the same store or files.
- Test classes run in parallel on one dataset. Make stores with `testStore(directory)`, which sees only its own snapshots.
- `kdav-web/tests` uses the page in browsers, with Playwright. To run only some, first run
  `./gradlew :kdav-server:installDist`, because that has the page in it and nothing notices if it is old. Then run
  `npx playwright test list.spec.ts --project chromium` in `kdav-web`. Each test has a `folder` of its own, and any
  error that the script does not handle fails it.
- `RealServerTest` runs the programs `kdav-server` and `kdav-fuse`, and compares the files with those on a disk after
  the same commands. `Wire` is between them and records what they send. An empty `libzstd.so.1` stands for a computer
  without that. `MountTest` and `RemoteFilesTest` run three times: with zstd, with gzip and without compression.
  `MountTest` also runs with `--vanilla`, so what needs an extension of kdav belongs in `ExtensionsMountTest`.
- `TestServer` in `kdav-fuse` is a real server. Its `directory`, changed behind its back, plays the other computers, and
  `beforeNext` does that just when a request arrives. `FakeServer` gives answers that kdav never would. `MountTest` goes
  through the kernel, and all lists are too old as soon as a test uses `directory`, because its clock goes ahead. Tests
  must not map files of a mount into their own memory: if anything goes wrong, Java crashes.
- `SleepTest` runs `kdav-fuse` with a `FakeLogind` on a D-Bus of its own, so the computer of the tests never sleeps.
- `LinuxServer` in `kdav-server` starts the real server in a user namespace, to test acting as several Linux users.
