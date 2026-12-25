# WebDAV clients

Tests in `kdav-core/src/test/kotlin/io/bouckaert/kdav/client/` repeat what these clients send, and check that they get
what they need:

| Folder | Client | Where the requests come from |
|---|---|---|
| `windows/` | Network drives in Windows Explorer | Logs and notes that others have published. Those for renaming are a guess |
| `office/` | Microsoft Office on such a drive, and Office for Mac | Logs and notes that others have published. Those for saving are a guess |
| `macos/` | Finder, and every other program that uses a mounted server | Apple's source of the file system, `webdavfs` 403.100.1 |
| `davfs2/` | davfs2 1.7.2 | Recorded with kdav |
| `gvfs/` | GNOME Files, gvfs 1.60.0 | Recorded with kdav |
| `libreoffice/` | LibreOffice 26.2.7.3 | Recorded with kdav |
| `cadaver/` | cadaver 0.28 | Recorded with kdav |
| `rclone/` | rclone 1.60.1 | Recorded with kdav |
| `davix/` | davix 0.8.10 | Recorded with kdav |
| `curl/` | curl 8.18.0 and Wget 1.25.0 | Recorded with kdav |

**kdav has not been used with a real Windows, macOS or Microsoft Office yet.** The Nextcloud clients cannot work with
it, because they need more of Nextcloud than WebDAV.

## Trying a client

Use a server with a password, because that is where clients differ most. Older ones need the `MD5` hash in
[`config.json`](../README.md#configuration).

- [ ] Connect, and log in
- [ ] Open a folder with many files, and one with subfolders
- [ ] Copy a file to the server and back, and compare the two
- [ ] The same with a large file, an empty file, and a name with spaces and accents, like `Müller & Søn #1.txt`
- [ ] Open that last file on another system too
- [ ] Rename and move a file and a folder, also over one that exists
- [ ] Edit a file and save it twice
- [ ] Open the same file on a second computer: it should be read-only there, or say who has it open
- [ ] Leave a document open for more than an hour, then save it
- [ ] Delete a file, and a folder that is not empty
- [ ] Look at the free space

On **Windows**, use `net use * http://<server>:8080/`. The WebClient service must be running. Windows itself refuses to
download files over 50 MB until `FileSizeLimitInBytes` in its registry is raised. On **macOS**, use Go > Connect to
Server in Finder.

If something fails, record what the client sent, for example with Wireshark, and add it to the client's test.
