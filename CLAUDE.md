# CLAUDE.md

kdav is a Kotlin/JVM WebDAV server and library backed by ZFS. Read [PLAN.md](PLAN.md) before
starting work: it holds the decisions, RFC deviations, open questions and order of work.

## Commands

```
./gradlew build                                      # compile and run all tests
./gradlew :kdav-core:test --tests '*standards.rfc4918*'   # one RFC
./gradlew :kdav-server:run --args=/path/to/config.json    # see README.md
cd kdav-web && npm run dev                           # the page for browsers, see README.md
```

The build uses Java 27. If `java` is not on the PATH, set `JAVA_HOME` to a JDK that Gradle supports
(IntelliJ keeps them in `~/.jdks`).

Java, Kotlin and Gradle versions depend on each other. Before changing one, check the
[Gradle](https://docs.gradle.org/current/userguide/compatibility.html) and
[Kotlin](https://kotlinlang.org/docs/gradle-configure-project.html) compatibility tables.

## Layout

- `kdav-core`: protocol library, with explicit API mode on
- `kdav-server`: runnable server; keep protocol logic out of it
- `kdav-web`: the page for browsers, in TypeScript with Vite. The build puts it into the resources of `kdav-core`
- `docs/STANDARDS.md`: per-RFC checklist
- `docs/ZFS.md`: WebDAV to ZFS mapping
- `docs/CLIENTS.md`: real clients, and how to try one
- `gradle/libs.versions.toml`: all dependency versions, except those of npm packages, which are in
  `kdav-web/package.json`

## Rules

- **Check the RFC text**, not memory, when implementing or testing a requirement:
  `https://www.rfc-editor.org/rfc/rfcNNNN.txt`
- **Deviations:** never depart from an RFC silently. Ask the user, then record it in PLAN.md with a
  new `D-<rfc>-<n>` ID, and add a test with `@Ignore("D-...: reason")` to the folder of that RFC. This includes
  optional features that are left out.
- **Storage:** use idiomatic ZFS features and no side database. If there is no idiomatic ZFS way, ask
  the user before choosing an alternative.
- **Advertise only what works:** add a method to `Allow`, or a token to the `DAV` header, only once it
  is implemented and tested.
- **Progress:** tick items in `docs/STANDARDS.md` in the same change that implements and tests them.

## Tests

- RFC conformance tests go in `kdav-core/src/test/kotlin/io/bouckaert/kdav/standards/rfcNNNN/`. They
  assert what the RFC says and name the section.
- Tests that repeat what a real client sends go in `client/<client>/`, next to `standards/`. Say where the requests come
  from, and mark any that are a guess.
- Every test and class in `standards/` and `client/` has a doc comment. In `standards/` it quotes the RFC, with a link
  to the section, and explains how the test shows this. In `client/` it says what the client does and why.
- All other tests go outside both.
- `kdav-server` tests run the litmus WebDAV suite, which must be installed: `sudo apt install litmus`.
- Storage tests need a writable directory on ZFS: `/kdavtest`, or set `KDAV_TEST_ROOT`. Quota tests need
  a dataset inside it called `quota`, with a small limit:
  `sudo zfs create -o refquota=64M -o recordsize=4K kdavtest/quota && sudo chown $USER /kdavtest/quota`
- Name tests need a dataset called `names`, on which a file can be found by several names:
  `sudo zfs create -o normalization=formD -o casesensitivity=insensitive kdavtest/names`, then
  `sudo chown $USER /kdavtest/names`
- Sync and version tests make snapshots of these datasets:
  `sudo zfs allow $USER snapshot,destroy,mount,hold,release kdavtest`
- `kdav-server` tests also run the server in a user namespace, where it can act as several Linux users. This
  needs the `uidmap` package, and a range for the current user in `/etc/subuid` and `/etc/subgid`.
- No test runs the script in `kdav-web`. The build only checks its types. After changing it, try it in a browser.
- In `standards/`, use `@Ignore("D-...: reason")` only for deviations recorded in PLAN.md, never for
  unfinished or failing work.
