# kdav

A WebDAV server for the JVM, written in Kotlin and backed by ZFS.

- `kdav-core`: the protocol, embeddable in any Ktor application with `routing { webDav(store) }`
- `kdav-server`: a runnable server configured with `KDAV_ROOT` (the directory to serve,
  on ZFS), `KDAV_HOST` (default `127.0.0.1`) and `KDAV_PORT` (default `8080`)

It needs Java 27. The tests also need a writable ZFS directory and the litmus WebDAV test suite (see
[CLAUDE.md](CLAUDE.md)).

```
./gradlew build
KDAV_ROOT=/kdavtest ./gradlew :kdav-server:run
```

- [PLAN.md](PLAN.md): decisions, deviations from the RFCs, test strategy and order of work
- [docs/STANDARDS.md](docs/STANDARDS.md): progress against each RFC
- [docs/ZFS.md](docs/ZFS.md): how WebDAV concepts map to ZFS
