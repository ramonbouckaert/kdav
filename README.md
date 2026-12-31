# kdav

A WebDAV server for the JVM, written in Kotlin and backed by ZFS.

- `kdav-core`: the protocol, embeddable in any Ktor application with `routing { webDav(store) }`
- `kdav-server`: a runnable server, configured with a [`config.json`](#configuration) file
- `kdav-fuse`: shows the files of a kdav server as a [folder on Linux](#a-folder-on-linux)
- `kdav-web`: the page that `kdav-core` shows for a folder in a browser, made with TypeScript and Vite
- `kdav-compression`: how `kdav-core` and `kdav-fuse` [compress](#compression) what they send

An application that embeds `kdav-core` should run with `--enable-native-access=ALL-UNNAMED`. Without it, Java prints a
warning, and may in future refuse. kdav would then be unable to act as other Linux users, to report `DAV:resource-id`,
to support access control or to compress with zstd, and would recognise a full disk or an exceeded quota only if the
system's messages are in English.

It needs Java 27, and `./gradlew build` also runs the tests, which need [some preparation](#tests). For `kdav-web`, the
first build downloads Node.js and Vite into the folder of that module.

```
./gradlew build
./gradlew :kdav-server:installDist
kdav-server/build/install/kdav-server/bin/kdav-server config.json
```

Java takes the names of files for whatever the locale says when it starts, so kdav only starts with one for UTF-8. If
there is no locale, as in many containers, set `LC_ALL=C.UTF-8`.

In a browser, the URL of a folder shows a page with its files, newest first. A click on a column's name sorts it. Drop
files or folders onto the page to upload them. The rest works as in a file manager: a double click opens a file or
folder, and a click selects it. Hold Ctrl or Shift, or draw a box with the mouse, to select several. The up and down
arrow keys select the next one, or one more with Shift, and Enter opens it.

The box at the top searches the folder and everything beneath it while you type, for names that have all of the words in
them, in small or capital letters. The results stay in place of the list until you clear the box, and can be sorted,
selected, renamed and deleted like any other entries. There are 200 at first, and up to 1000 with “Show more”. While
others change the folder, the page searches again every 10 seconds at most. Other clients can search by name too, with
`SEARCH` (RFC 5323) and kdav's own property `name` in the namespace `tag:bouckaert.io,2026:kdav`.

A right click opens a menu to download a file, and to rename or delete things, upload files and create a folder, for
users who may do that. If several things are selected, it can only delete them. The Delete and Backspace keys ask to
delete what is selected too, and R asks for a new name. With the Shift key, a right click opens the menu of the browser
instead. On phones and tablets, a tap opens a file or folder, and a long press opens the menu. Without JavaScript the
page only shows the folder.

A long list appears while kdav is still reading the folder, and the page puts it in order as it grows. Without
JavaScript, it appears when kdav has read all of it.

Browsers also show the files themselves. Scripts in those run, but kdav tells browsers to treat them like those of
another website. A script in a file that somebody else has uploaded could otherwise do everything that you can.

The page follows what happens in the folder, even if another program on the same computer does it. It does not notice
when the date of a folder in the list changes because of something in there, or when a file that has several paths is
changed through one in another folder. For this, the page keeps a request open while its tab is visible. A proxy must
pass on the answer to `?action=watch` at once, and must not end it before 30 seconds of silence.

To work on that page, start kdav, and then run `npm install` once and `npm run dev` in `kdav-web`. This needs Node.js.
It prints an address where you see the folders of kdav, and where changes to the style and the script show at once.
After a change to `index.html`, build and restart kdav. If kdav is not at `http://localhost:8080`, set `KDAV_URL`.

To let people open a folder in their WebDAV client from a web page, link to the folder's URL with
`?action=davmount` added (RFC 4709). The client has to support that.

Clients can change a part of a file, or add something to it, without sending the rest. They do that with `PATCH`, in the
[format of SabreDAV](https://sabre.io/dav/http-patch/). `kdav-fuse` needs it to let programs write, and so does
[webdavfs](https://github.com/miquels/webdavfs), which is a similar program.

WebDAV has only whole seconds for when a file was last changed. Nobody has agreed on anything better, so kdav has its
own extension for that. If a server has it, `<https://bouckaert.io/kdav/modified>` is in the `DAV` header of its answer
to `OPTIONS`:

- The property `modified` in the namespace `tag:bouckaert.io,2026:kdav` is the exact time in UTC, like
  `2026-12-28T09:30:00.123456789Z`. Clients have to ask for it by name. They can set it with `PROPPATCH`, but only for
  files, and from 1970 to 2262.
- The header `X-KDAV-Mtime` is the same as this property. Clients can send it with `PUT`, `POST` and `PATCH`. The
  server sends it wherever it sends `Last-Modified`, and in the answers to `MKCOL` and to `PROPPATCH` with
  `Prefer: return=minimal`.
- The header `X-KDAV-If-Unmodified-Since` is the same as `If-Unmodified-Since`, but with such a time. `kdav-fuse` sends
  it to delete a folder only if nobody has put anything in it since it looked. If a request has both, this one counts.
  Older servers can have the rest of this and still ignore the header, so clients should always send both.

Clients that do not know this can set the time with the property `DAV:lastmodified`, or with the header `X-OC-Mtime` of
these requests. Both are in seconds since 1970, and can have a fraction like `1798450200.123456789`. If a file has that time
already when `PROPPATCH` sets it without a fraction, the rest of it stays. If a request has both headers, `X-KDAV-Mtime`
counts.

Programs go through folders one by one, and WebDAV has a request for each of them, or one for everything beneath a
folder, however much that is. So kdav has another extension of its own: if `<https://bouckaert.io/kdav/lists>` is in the
`DAV` header, a `PROPFIND` can ask for more folders in the same request. Servers that do not know this ignore it.

```xml
<propfind xmlns="DAV:" xmlns:k="tag:bouckaert.io,2026:kdav">
  <prop><resourcetype/><getetag/></prop>
  <k:ancestors><prop><quota-available-bytes/></prop></k:ancestors>
  <k:lists files="1000" depth="1"><href>/photos/2025/</href><href>/photos/2026/</href></k:lists>
</propfind>
```

- With `ancestors`, the answer begins with all collections above the one of the request, from the root on. Those that
  the user may not see are missing. If there is a `prop` in it, that is what the client wants to know about them, and
  otherwise the same as about everything else.
- With `lists`, and only with `Depth: 1`, there is an element `lists` at the end of the answer, with a `list` for each
  of these folders. That has a `response` for the folder and one for each of its members. With `depth="infinity"`, it
  also has the lists of all folders beneath the one of the request, and beneath those with an `href`. The order is that
  in which programs go through folders: each one is followed by those that are in it.
- All of these lists together have at most as many responses as `files` says, and never more than 10,000. A list is always complete: if one does not
  fit, it is missing, like all after it. If a folder cannot be listed, only its own list is missing.
- The server sends what it has while it looks for the rest. As soon as `lists` begins, the first list is complete.

## Configuration

`kdav-server` reads the file given as its argument, or `config.json` in the current directory:

```json
{
  "root": "/tank/files",
  "host": "127.0.0.1",
  "port": 8080,
  "behindHttpsProxy": true,
  "users": [
    {
      "name": "alice",
      "linuxUser": "alice",
      "authentication": ["digest", "basic"],
      "password": {
        "SHA-256": "(from kdav-server password alice)",
        "MD5": "(from kdav-server password alice)"
      }
    },
    {
      "name": "alice-phone",
      "linuxUser": "alice",
      "password": { "SHA-256": "(from kdav-server password alice-phone)" },
      "allow": [{ "actions": ["read"] }]
    }
  ]
}
```

| Setting | Default | Meaning |
|---|---|---|
| `root` | | The directory to serve, on ZFS |
| `host` | `127.0.0.1` | The address to listen on |
| `port` | `8080` | |
| `behindHttpsProxy` | `false` | Say `true` only if clients can reach kdav in no other way than through a proxy that uses HTTPS. The proxy must pass on the `Host` header, and add the address of the client to `X-Forwarded-For`, which kdav writes in its log when a login fails. kdav then sends clients on to `https` URLs |
| `users` | none | Without any, nobody has to log in, and kdav listens only on its own computer. Unless `behindHttpsProxy` is set, it then answers only at `localhost` or an IP address, so that no website can reach it through your browser |

Each user has:

| Setting | Default | Meaning |
|---|---|---|
| `name` | | What they log in with |
| `linuxUser` | | The Linux user whose file permissions they have, and who will own the files they create |
| `password` | | Run `kdav-server password <name>` to make this. Leave out `MD5` to refuse older clients that support nothing better |
| `authentication` | `["digest"]` | How they can log in: `digest`, `basic` or both. `basic` sends the password itself, so it needs `behindHttpsProxy` |
| `userAgent` | any | The only program that this user can log in with, as a regular expression for its `User-Agent`. See [below](#programs-that-cannot-log-in) |
| `allow` | everything | A list of [what they may do, and where](#limiting-what-users-can-do), as far as their Linux user can do it too |

Users can give each other access to their files and folders, with a WebDAV client that supports RFC 3744. Everyone who
can log in can therefore find out the names and groups of the Linux users in this file. The ZFS dataset needs
`acltype=posix` for this (`sudo zfs set acltype=posix xattr=sa <dataset>`).

kdav understands HTTP/1.1 and HTTP/2 on the same port, both without TLS. A proxy can use HTTP/2 if it starts with that at
once, which is called h2c with prior knowledge. In Caddy, for example, that is `reverse_proxy h2c://127.0.0.1:8080`.
Browsers use HTTP/2 only with a proxy that adds HTTPS.

The password hashes are enough to log in with, so kdav insists that other Linux users cannot read the file.
kdav reads it, and looks up the Linux users and their groups, only when it starts.

### Programs that cannot log in

Before somebody logs in, kdav does not know who it will be, so it offers all methods that any of the users has. Most
programs choose the best one that they know, and that fails if this user has only `basic`. Others, like PhotoSync, give
up if `digest` is offered too. If a user has `userAgent`, programs that it matches are offered only what is in the
`authentication` of that user, and the user cannot log in with any other program:

```json
{
  "name": "alice-photos",
  "linuxUser": "alice",
  "authentication": ["basic"],
  "userAgent": "PhotoSync.*",
  "password": { "SHA-256": "(from kdav-server password alice-photos)" }
}
```

- The expression has to match all of the `User-Agent`, and capital letters count. What a program sends is usually in the
  log of the proxy. Only the first 1000 characters count.
- If it matches for several users, their methods are offered together.
- With another program, the user gets the same answer as for a wrong password. That includes browsers. Other programs are
  not offered what only this user has in `authentication`, unless all users have `userAgent`.
- Users without `userAgent` can log in with any program, but only with their own methods. So with a program that is
  offered only `basic`, those who have only `digest` cannot log in.
- A program can send any `User-Agent` that it wants, so this does not stop somebody who knows the password.

### Limiting what users can do

Without `allow`, a user can do everything that their Linux user can. With it, they can do only what it lists. Each entry
has `actions`, and `paths` where these are allowed, as a regular expression. Without `paths`, that is everywhere. If
several entries match a path, all of their actions are allowed there. For example, this is for somebody who can look
into the folder `photos` and add JPEG files to it, but cannot open, change or delete any, not even their own:

```json
"allow": [
  { "actions": ["list"], "paths": "/|/photos/.*" },
  { "actions": ["bind"], "paths": "/photos/[^/]*\\.jpg" }
]
```

| Action | Meaning |
|---|---|
| `list` | List a folder, and see the size, date and other properties of a file, but not what is in it |
| `read-content` | Open a file |
| `read` | Both of these. Copying needs both too |
| `bind` | Add a file or folder that is not there yet, with its content |
| `unbind` | Delete it, or move it away |
| `write-content` | Change the content of a file that is there already, and lock it |
| `write-properties` | Change its properties, such as its date |
| `write` | `bind`, `unbind`, `write-content` and `write-properties` together |
| `write-acl` | Change who has access. This is not a part of `write` |

- The path starts at `root`, like `/photos/2026/a.jpg`. That of a folder ends with a slash, and `/` is the `root`
  itself.
- The expression has to match all of the path, so `/photos/` alone does not include what is in there. It has the
  [syntax of Java](https://docs.oracle.com/en/java/javase/27/docs/api/java.base/java/util/regex/Pattern.html), and in
  JSON, each backslash has to be there twice.
- To look in a folder, users need `list` for its path. Without that for `/`, they cannot start at the top, but have to
  know the URL of something that they may use. In a folder that they may look in, they see the names of all files, but
  nothing else about those whose own path is not allowed.
- To add, rename or delete a file, what counts is its own path, and not that of the folder that it is in. Renaming needs
  `unbind` for the old path and `bind` for the new one. If a user may delete a folder, but not everything in it, the
  rest stays.
- Nothing can be moved to a path where the user may do more with it than before, such as read it. To give a file another
  path as well (`BIND`), they also have to be allowed to read it.
- Some programs first create an empty file or a lock, and then write to it, or upload under another name and then rename
  that. Only `bind` is not enough for these.
- Capital letters count, and names are compared as they are stored, even on a dataset that finds files by other
  spellings.
- A file with several paths (hard links) can be used at each one, as far as that is allowed there.

Older versions had `deny` and `paths` instead. kdav does not start with these, because the user could do everything if
it ignored them. `"deny": ["write"]` is now `"allow": [{ "actions": ["read"] }]`, and `"paths": "..."` is
`"allow": [{ "actions": ["read", "write", "write-acl"], "paths": "..." }]`.

### Acting as Linux users

kdav must be started by root to act as other Linux users. Otherwise `linuxUser` can only be the one that runs
it. Root needs only three of its powers for this, so a systemd service can take away the rest:

```ini
[Service]
Environment=LC_ALL=C.UTF-8
ExecStart=/opt/kdav-server/bin/kdav-server /etc/kdav/config.json
CapabilityBoundingSet=CAP_SETUID CAP_SETGID CAP_DAC_READ_SEARCH
NoNewPrivileges=true
```

### Snapshots

Some clients can ask for only what has changed since the last time (RFC 6578). kdav uses ZFS snapshots for this, and
offers it if the Linux user that runs kdav may make and destroy them. Root needs this permission too, if the service
takes its powers away as above:

```
sudo zfs allow <user> snapshot,destroy,mount <dataset>
```

These snapshots are called `kdav-sync-` and the time. kdav makes one only when a client asks and something has changed,
and destroys it after 7 days. Until then, deleting files does not free their space. If you need it sooner, you can
destroy these snapshots yourself; clients then look at everything again.

### Compression

kdav compresses what it sends if the client can undo that, with zstd if possible, and otherwise with gzip. This goes for
files that become smaller, such as text, and for everything that kdav writes itself, like the list of a folder. It does
not compress pictures, films and archives, nor what fits into one packet anyway. Clients can compress what they send in
the same two ways, whatever it is. There is nothing to configure.

For zstd, kdav uses the library `libzstd.so.1`. Nearly every Linux has that, in the package `libzstd1`,
`libzstd` or `zstd`. If it is not there, kdav uses gzip, which takes several times as long and saves less.

- A compressed file has another ETag, which ends with `-zstd"` or `-gzip"`. To change the file, a client can use any of
  them in `If-Match` or `If`.
- The usual parts of files, `Range: bytes=...`, are never compressed. HTTP would count the bytes after compression, and
  kdav would have to compress everything before a part to know where it starts.
- For `kdav-fuse`, which reads only parts, kdav has range units of its own: `Range: kdav-zstd=0-1048575` or
  `kdav-gzip=`. The numbers are those of the file, and the part comes compressed by itself. If that is not worth it,
  the part comes as it is, and `Content-Range` says `bytes`. Other clients can use this too. The answer to `OPTIONS` has
  `Accept-Ranges` with these units, and `Accept-Encoding` with what kdav takes.
- With zstd, the client decides how much memory kdav needs to read a request, up to 8 MiB. So kdav reads only 32 of
  these at the same time. It refuses more with status 415 and `Accept-Encoding: gzip`, and the client can send the same
  again with gzip or as it is. `kdav-fuse` does the latter by itself, and tries zstd again after a minute.

### Hidden files

While kdav is still working on something, that has a name that starts with `.kdav-`, which clients cannot see:

- `.kdav-upload-` is for what kdav makes, such as uploads and copies. kdav deletes this if anything goes wrong. Should
  the permissions not allow that, it tries again every hour. If kdav itself is stopped, this can stay behind. So when it
  starts, it looks through all directories, and deletes what has not changed for a day.
- `.kdav-replaced-` is for directories that are being replaced or removed. If one stays behind, it can have something in
  it that is still needed, so **kdav never deletes these later**. It writes a warning to its log when it starts, and you
  can look at them and delete them yourself.

## A folder on Linux

`kdav-fuse` shows a folder of a kdav server as one of your own computer, for all programs. It needs Java 27 and the
package `fuse3`, but not root, and runs on 64-bit ARM and x86:

```
./gradlew :kdav-fuse:installDist
kdav-fuse/build/install/kdav-fuse/bin/kdav-fuse --user alice https://files.example.org ~/files
```

It asks for the password, or reads it from the first line of a file with `--password-file <file>`. That should be a
file that only you can read. The folder is there until you stop `kdav-fuse`, for example with Ctrl+C, or run
`fusermount3 -u ~/files`. To have it always, make a systemd service in `/etc/systemd/system/kdav-fuse.service`, and
start it with `sudo systemctl enable --now kdav-fuse`:

```ini
[Unit]
Wants=network-online.target
After=network-online.target

[Service]
User=alice
ExecStart=/opt/kdav-fuse/bin/kdav-fuse --user alice --password-file /home/alice/.config/kdav-password \
    https://files.example.org /home/alice/files
SuccessExitStatus=143
Restart=on-failure
RestartSec=10

[Install]
WantedBy=multi-user.target
```

It runs as you, but should not be a service of yours (`systemctl --user`). When a computer goes to sleep, systemd first
freezes all programs of users. If that includes `kdav-fuse`, a program that is just waiting for a file cannot be frozen
anymore, and the computer stays on and tries again and again.

With `--vanilla`, it uses only what is in the RFCs about WebDAV and HTTP, and `PATCH` in the
[format of SabreDAV](https://sabre.io/dav/http-patch/), and none of kdav's own extensions, whatever the server says that
it can do. Then it also works with other servers that have this `PATCH`, such as those made with SabreDAV itself. The
answer to `OPTIONS` must have `sabredav-partialupdate` in its `DAV` header. This is what is different:

- No RFC has a way to set the date of a file. So `cp -p`, `rsync -a` and `touch` on an older file say that this is not
  permitted, but the content is copied. What a program sees is the date that the server has given to the file.
- For the same reason, no file can be executed. `chmod +x` does nothing, without an error.
- Dates are whole seconds. If somebody puts a file into a folder in the same second in which you delete that, it can be
  deleted too.
- The parts of files that programs read are not compressed. All else is, if the server can do that.
- It asks for each folder on its own. So whatever goes through many folders takes longer if the server is far away.
- Symbolic links need a server with RFC 4437, which is rare.

With `-o`, it passes options on to libfuse, such as `-o ro` to change nothing, or `-o allow_other` for other users of
the computer to see the files too, which `/etc/fuse.conf` has to allow. `man mount.fuse3` has all of them.

- With `https`, it uses HTTP/3 if the server or the proxy in front of kdav has that, and otherwise HTTP/2 or HTTP/1.1.
  Without `https`, it never sends the password itself, so the user needs `digest`, but anyone on the way can see and
  change the files. If the certificate is from an authority of your own, Java has to know that one:
  `JAVA_OPTS="-Djavax.net.ssl.trustStore=<file>"`.
- It compresses what it sends and receives if the server does that too, with zstd or gzip. Older versions of kdav do
  not, and work without. zstd needs the same [library](#compression) here as on the server.
- Other computers see what a program writes after a second at most, or as soon as it closes the file. The other way
  around, it can take three seconds until programs see what others have changed, or longer in a folder for which the
  server needs more than a moment. Several computers can add to the same file, like a log, but locks are only for
  programs on the same computer.
- Programs get the first files of a large folder while the rest is still on its way. If the connection is lost then, or
  if somebody else moves the folder, they get an error, because the list would not be complete.
- If a program goes through the files or folders of a folder one after the other, it asks for the next ones before the
  program needs them, because each question to a server that is far away takes a while.
- While a program reads a file, it gets only one version of it. If somebody else changes the file in the meantime, the
  program gets the error “Stale file handle”, unless the file has only become longer.
- If the connection is lost, programs wait for up to a minute, and then get an error. If something that a program has
  written is lost, it is told when it closes the file, or before.
- When the computer goes to sleep, programs that wait for the server get an error at once, because the computer could
  not sleep otherwise. So music stops, and a file that is being copied has to be copied again. What programs have
  written to files that they still have open is sent when the computer is awake. Then programs wait for up to 30 seconds
  until there is a network. For this, `kdav-fuse` needs systemd and its library `libsystemd.so.0`, which nearly every
  Linux has. If it works, `systemd-inhibit --list` shows `kdav-fuse`.
- All files belong to you, with the permissions that your umask gives to new files. What you may really do is up to the
  server. You can make a file executable, but not change its owner, or the date of a folder. Other permissions stay as
  they are, without an error, because programs like rsync would not work with one. So `chmod 600` does not hide a file
  from anyone. If the server lets you create a file but not make it executable, a new program is a file like any other.
- Dates of files are exact. Older versions of kdav have only seconds. After you update the server, start `kdav-fuse`
  again so that it finds out. Files that got their date from a client before that have something random after the
  seconds, until a program sets it again.
- `rsync -a` and `cp -a` copy everything, but then say that they could not set the dates of folders. For rsync,
  `--omit-dir-times` avoids that.
- Symbolic links must be relative, because the server cannot know what is on your computer. There are no hard links and
  no extended attributes.

It takes about 120 MB of memory while there is little to do, and 20 MB more while programs use many files, however large
these are. libfuse needs another 15 MB for every 100,000 files, for as long as Linux remembers their names.

## Tests

The tests in `standards` check what each RFC says, section by section: those of `kdav-core` what it says about servers,
and those of `kdav-fuse` what it says about clients. Where they do not do what an RFC says, there is a test with
`@Ignore` that explains why. The tests in `client` repeat what real clients send.

The tests need a ZFS dataset at `/kdavtest` that you can write to, or at another path in `KDAV_TEST_ROOT`. It needs
`acltype=posix` and `xattr=sa`, and two datasets in it: one with a small limit, and one on which a file can be found by
several names. Some tests make snapshots, for which you need permission:

```
sudo zfs create -o refquota=64M -o recordsize=4K kdavtest/quota
sudo zfs create -o normalization=formD -o casesensitivity=insensitive kdavtest/names
sudo chown $USER /kdavtest /kdavtest/quota /kdavtest/names
sudo zfs allow $USER snapshot,destroy,mount,hold,release kdavtest
```

The tests of `kdav-core` use the program `zstd` to check what kdav compresses, so they need the package with that name.

The tests of `kdav-server` run the WebDAV test suite litmus. They also run the server as several Linux users, for which
you need a range of numbers in `/etc/subuid` and `/etc/subgid`:

```
sudo apt install litmus uidmap
```

The tests of `kdav-fuse` mount a real server, on the same dataset, and need the packages `fuse3` and `dbus-daemon`.
`RealServerTest` starts both programs like people do, and looks at what they send each other.

The tests of `kdav-web` use the page in Chromium and Firefox, with a real server on the same dataset. The first run
downloads both browsers. If they need packages that are not installed, run `npx playwright install-deps` in `kdav-web`.
A report is in `kdav-web/build/reports/playwright`.

GitHub runs all of this for every pull request and for every push to `master`. `.github/workflows/build.yml` has the
commands that prepare a new Ubuntu 26.04 for it.
