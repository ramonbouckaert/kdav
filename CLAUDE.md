# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

kdav is a WebDAV server and embeddable library in Kotlin, backed by ZFS. README.md covers configuration, acting as Linux
users, snapshots, and how to prepare the ZFS datasets and packages that the tests need.

## Commands

```
./gradlew build                                                     # compile everything and run all tests
./gradlew :kdav-core:test --tests '*standards.rfc4918*'             # the tests of one RFC
./gradlew :kdav-core:test --tests '*rfc4918.PutTest'                # one class
./gradlew :kdav-core:test --tests '*rfc4918.PutTest.9_7_1*'         # by the section that starts a test's name
./gradlew :kdav-server:test --tests '*LitmusTest'                   # the external litmus suite
./gradlew :kdav-server:run --args=/absolute/path/to/config.json     # run the server
cd kdav-web && npm install && npm run dev                           # work on the browser page, with kdav running
```

- There is no lint task. Detekt runs only in IntelliJ, and `kdav-web` is only type-checked (`tsc`, part of the build).
- Gradle does not know about the ZFS datasets or `KDAV_TEST_ROOT`. After changing those, add `--rerun` to a test task, or
  it may be skipped as up to date.
- Storage tests fail rather than skip without a writable ZFS dataset.
- Dependency versions are in `gradle/libs.versions.toml`, except those of npm packages, which are in
  `kdav-web/package.json`.

## Architecture

`kdav-web` (TypeScript, Vite) → resources of `kdav-core` (protocol and storage) → `kdav-server` (config file, Netty,
`main`). Protocol logic belongs in `kdav-core`, which has Kotlin's explicit API mode on.

### A request

1. `Route.webDav` (`WebDav.kt`) authenticates, then makes one `WebDavHandler` per request, with `store.actingAs(user)`.
2. `WebDavHandler.handle` looks up the HTTP method in the `methods` map. Before that method runs, `answer` handles
   redirect references, checks the `If` header, and sends paths under reserved roots elsewhere: principals, versions of
   files and the files of the browser page. These have URLs, but are not resources in the store.
3. The method checks privileges with `require(...)` and calls the `ResourceStore`. The other files in the package parse
   and write what it needs, mostly one per feature (`Locks`, `Ordering`, `Search`, `Reports`, ...).
4. Failures are exceptions. The store throws `StoreException` with a `Reason`, which knows nothing about HTTP; the end of
   `WebDavHandler.kt` maps each reason to a status and a precondition code. Protocol code throws `DavException`.

What a resource supports is stated in several places that have to agree: the `methods` map, `Resource?.methods` (for
`Allow`), and the compliance classes in the `DAV` header. Live properties are in `computedProperties` in `Properties.kt`,
and those that `allprop` leaves out are also in `propertiesNotInAll`. `Described` is what PROPFIND, REPORT and SEARCH work
on, whether it is a resource, a version or a principal.

### Storage

`ResourceStore` is the interface, and its doc comments are the contract. `ZfsStore` is the only implementation. There is
no database: all state is in the file system.

- Collections are directories and everything else is a regular file. Symlinks and special files are not served.
- Dead properties, locks, bindings, redirects and member order are extended attributes (constants at the end of
  `ZfsStore.kt`), with size limits that keep ZFS's writes of them atomic.
- Bindings (RFC 5842) are hard links, so a file can have several paths. Access control (RFC 3744) is POSIX ACLs.
- Sync tokens (RFC 6578) and versions (RFC 3253) come from ZFS snapshots. Sync snapshots expire; version snapshots are
  never destroyed by kdav.
- Names that start with `.kdav-`, and `.zfs`, are reserved and hidden (`isReserved`).

Rules inside `ZfsStore` that are easy to break:

- Files are accessed in `io { }`, which switches to the dispatcher and to the user's Linux identity, and translates
  exceptions. That identity belongs to the thread (`ThreadUser`, by `setfsuid`), so a block must not suspend or move to
  another thread, and virtual threads cannot be used. `asServer { }` goes back to the identity of the process.
- Uploads are the exception (`receive`), because writing the body suspends. It goes to a temporary file that was opened
  as the user, and only the commit runs in `asUser { }`. Checks before the upload are repeated in the commit.
- Changes go through `change(entries) { }`. It holds `changes` for reading and the mutexes, striped by inode, of all
  entries. Take all of them in one call: nesting can deadlock. Changes to WebDAV locks hold `changes` for writing.
- The `check` and `update` callbacks run while those are held, so preconditions are evaluated right before the change.
- On datasets with `normalization` or `casesensitivity=insensitive`, a file is found by several names. Compare paths only
  after `StoredNames` has given the stored spelling.
- What Java cannot do with files is in `NativeCalls`, `ThreadUser` and `SystemError`, through the foreign function API.
  That is why everything runs with `--enable-native-access=ALL-UNNAMED`.

### The browser page

GET on a collection returns a page. `Listing.kt` fills `{path}`, `{rows}` and `{can}` in the built `index.html` of
`kdav-web`, and has to work without JavaScript. The script only adds changes, which it makes with ordinary WebDAV
requests. No test runs it, so try changes in a browser. After a change to `index.html`, rebuild and restart kdav.

## Tests

- `standards/rfcNNNN/` asserts what an RFC says. Each test's name starts with the section, and its doc comment quotes the
  text with a link and explains how the test shows it. Check the text of the RFC, not memory:
  `https://www.rfc-editor.org/rfc/rfcNNNN.txt`
- Where kdav deliberately departs from an RFC or leaves out an optional feature, there is a test with `@Ignore("...")`
  that explains why in full. Never use `@Ignore` there for unfinished or failing work.
- `client/<client>/` repeats what real clients send, byte for byte over a socket (`clientTest`). Doc comments say what the
  client does and why.
- All other tests are outside both. Most use `webDavTest { }` (`WebDavTestScope.kt`), which serves an empty directory on
  the test dataset with Ktor's test host.
- Test classes run in parallel on one dataset. Make stores with `testStore(directory)`, which sees only its own snapshots.
- `LinuxServer` in `kdav-server` starts the real server in a user namespace, to test acting as several Linux users.
