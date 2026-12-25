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
| `photosync/` | PhotoSync, an app that copies photos from a phone | Server logs that others have published. Those for logging in and for file dates are a guess |
| `rclone/` | rclone 1.60.1 | Recorded with kdav. One for file dates is from the source of a newer version |
| `davix/` | davix 0.8.10 | Recorded with kdav |
| `firefox/` | Firefox 149, with the page that kdav has for each folder | Recorded with kdav. The one for following a link is a guess |
| `curl/` | curl 8.18.0 and Wget 1.25.0 | Recorded with kdav |

**kdav has not been used with a real Windows, macOS, Microsoft Office or PhotoSync yet.** The Nextcloud clients cannot
work with it, because they need more of Nextcloud than WebDAV.

## Modification times

WebDAV has no standard way to upload a file and keep the time at which it was last changed. kdav knows these:

| What the client sends | Clients |
|---|---|
| The header `X-OC-Mtime`, in seconds or milliseconds since 1970 | GNOME Files, rclone, PhotoSync |
| The header `Date`, if there is no valid `X-OC-Mtime`. In HTTP it is the time of the request itself | |
| PROPPATCH of `Win32LastModifiedTime` | Windows |
| PROPPATCH of `DAV:lastmodified` | Newer versions of rclone |

- For rclone, set `vendor = nextcloud`. Otherwise it does not send the time.
- In PhotoSync, turn on "Preserve File Dates" in the settings of the WebDAV target.
- `DAV:getlastmodified` cannot be set, because RFC 4918 section 15.7 says that it should be protected. WinSCP tries to.
- An upload whose time makes no sense, like 0, gets the present time.
- If a time is in the future, the file gets it, but kdav reports the present time (RFC 9110 section 8.8.2.1).
- Folders do not keep their time.

## Trying a client

Use a server with a password, because that is where clients differ most. Older ones need the `MD5` hash in
[`config.json`](../README.md#configuration).

- [ ] Connect, and log in
- [ ] Open a folder with many files, and one with subfolders
- [ ] Copy a file to the server and back, and compare the two
- [ ] See whether the file on the server still has its original modification time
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
Server in Finder. In **PhotoSync**, add a WebDAV target.

If something fails, record what the client sent, for example with Wireshark, and add it to the client's test.
