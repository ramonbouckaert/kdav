package io.bouckaert.kdav.client.gvfs

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.DigestClient
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * [gvfs](https://gitlab.gnome.org/GNOME/gvfs), with which GNOME's Files and most other GNOME programs open a server.
 *
 * Recorded from gvfs 1.60.0 in December 2026, with its command `gio`, which does the same as those programs. It has no
 * locks. When it saves a file, it uses only the entity tag to find out whether somebody else has changed it.
 */
class GvfsTest {
    /** What gvfs sends with every request. */
    private val headers = arrayOf(
        "Accept-Encoding: gzip, deflate", "User-Agent: gvfs/1.60.0", "Accept-Language: en-us, en;q=0.9",
        "Connection: Keep-Alive",
    )

    /** A [test] with a server that asks for no password. */
    private fun session(test: ClientTestScope.() -> Unit) = clientTest(*headers, test = test)

    /** A PROPFIND body with these [names], with the same line breaks as in gvfs. */
    private fun propfind(names: List<String>) = names.joinToString(
        separator = "\n",
        prefix = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n <D:propfind xmlns:D=\"DAV:\">\n  <D:prop>\n",
        postfix = "\n  </D:prop>\n </D:propfind>",
    ) { "<D:$it/>" }

    /** What gvfs asks before it does anything with a file. */
    private fun ClientTestScope.kind(status: Int, path: String, depth: Int = 0) = expect(
        status, "PROPFIND $path", "Content-Type: application/xml", "Depth: $depth",
        body = propfind(listOf("resourcetype", "getcontentlength")),
    )

    /**
     * What it asks to show a file or a folder. The header `Apply-To-Redirect-Ref` is from RFC 4437: a redirect
     * reference should be followed by the server and not shown.
     */
    private fun ClientTestScope.info(status: Int, path: String, depth: Int = 0) = expect(
        status, "PROPFIND $path", "Content-Type: application/xml", "Depth: $depth", "Apply-To-Redirect-Ref: T",
        body = propfind(
            listOf(
                "creationdate", "displayname", "getcontentlength", "getcontenttype", "getetag", "getlastmodified",
                "resourcetype",
            ),
        ),
    )

    /**
     * Somebody enters the address of the server in Files, and sees the first folder.
     *
     * The size and the media type must be there, as Files shows them and selects an icon by the type.
     */
    @Test
    fun `mount and list`() = session {
        directory.resolve("a é.txt").writeText("hello")
        directory.resolve("dir").createDirectory()
        expect(200, "OPTIONS /")
        kind(207, "/", depth = 1)
        val members = info(207, "/", depth = 1).multiStatus
        assertEquals(setOf("/", "/a%20%C3%A9.txt", "/dir/"), members.hrefs.toSet())
        assertEquals("5", members.value("/a%20%C3%A9.txt", "getcontentlength"))
        assertEquals("text/plain", members.value("/a%20%C3%A9.txt", "getcontenttype")?.substringBefore(';'))
    }

    /**
     * A file is dragged into the window and then opened.
     *
     * gvfs first makes sure that the name is free. It sends the modification time of the original in the header
     * `X-OC-Mtime`, which comes from ownCloud. If the server confirms this with `accepted`, the file must really have
     * that time afterwards.
     */
    @Test
    fun `copy a file to the server and open it`() = session {
        info(404, "/a.txt")
        kind(404, "/a.txt")
        val upload = expect(201, "PUT /a.txt", "Overwrite: T", "X-OC-Mtime: 1700000000", body = "hello\n")
        assertEquals("accepted", upload["X-OC-Mtime"])
        assertEquals("hello\n", directory.resolve("a.txt").readText())
        val stored = info(207, "/a.txt").multiStatus
        assertEquals("6", stored.value("/a.txt", "getcontentlength"))
        assertEquals("Tue, 14 Nov 2023 22:13:20 GMT", stored.value("/a.txt", "getlastmodified"))
        kind(207, "/a.txt")
        assertEquals("hello\n", expect(200, "GET /a.txt").text)
    }

    /**
     * A file is moved to another folder, renamed and copied.
     *
     * For a new name, gvfs sends `Overwrite: F`. If the name is taken, the answer must be 412, and both files must stay
     * as they were.
     */
    @Test
    fun `move, rename and copy`() = session {
        directory.resolve("a.txt").writeText("hello")
        expect(201, "MKCOL /dir/")
        info(404, "/dir/b.txt")
        kind(404, "/dir/b.txt")
        kind(207, "/a.txt")
        expect(201, "MOVE /a.txt", "Destination: $server/dir/b.txt", "Overwrite: T")
        expect(201, "MOVE /dir/b.txt", "Destination: $server/dir/c%20%C3%A9.txt", "Overwrite: F")
        expect(201, "COPY /dir/c%20%C3%A9.txt", "Destination: $server/d.txt", "Overwrite: T")
        // A name that is taken is not replaced when something is renamed.
        expect(412, "MOVE /d.txt", "Destination: $server/dir/c%20%C3%A9.txt", "Overwrite: F")
        for (name in listOf("d.txt", "dir/c é.txt")) assertEquals("hello", directory.resolve(name).readText(), name)
        assertEquals(2, directory.listDirectoryEntries().size)
    }

    /**
     * A text editor saves a file twice.
     *
     * It remembers the entity tag from after the first time and sends it with the second. HEAD with `If-Match` is how
     * gvfs checks that nobody has changed the file. It must have 412 if somebody has.
     *
     * If the editor has opened the file before, the tag is from that. It says that the file came compressed, as gvfs
     * can undo that, but that must not keep it from being saved.
     */
    @Test
    fun `save in an editor`() = session {
        directory.resolve("d.txt").writeText("old")
        expect(204, "PUT /d.txt", body = "new\n")
        val etag = info(207, "/d.txt").multiStatus.value("/d.txt", "getetag")
        expect(200, "HEAD /d.txt", "If-Match: $etag")
        val saved = expect(204, "PUT /d.txt", "If-Match: $etag", body = "newer\n")
        assertEquals("newer\n", directory.resolve("d.txt").readText())
        assertNotEquals(etag, saved["ETag"])
        // This is how gvfs notices that the file has changed since it was opened.
        expect(412, "HEAD /d.txt", "If-Match: $etag")

        directory.resolve("d.txt").writeText("a longer text\n".repeat(100))
        val opened = expect(200, "GET /d.txt")
        assertEquals("gzip", opened["Content-Encoding"])
        expect(200, "HEAD /d.txt", "If-Match: ${opened["ETag"]}")
        expect(204, "PUT /d.txt", "If-Match: ${opened["ETag"]}", body = "short\n")
        expect(412, "HEAD /d.txt", "If-Match: ${opened["ETag"]}")
    }

    /**
     * gvfs deletes everything in a folder one by one, and then the folder.
     *
     * It leaves out the slash at the end of the folder, and asks for `Depth: 1` even for a file. Both must work.
     */
    @Test
    fun `delete a folder`() = session {
        directory.resolve("dir").createDirectory().resolve("c é.txt").writeText("hello")
        kind(207, "/dir/c%20%C3%A9.txt", depth = 1)
        expect(204, "DELETE /dir/c%20%C3%A9.txt")
        // It leaves out the slash at the end.
        assertEquals(1, kind(207, "/dir", depth = 1).multiStatus.hrefs.size)
        expect(204, "DELETE /dir")
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    /** What Files can show about a server. Both properties are from RFC 4331. */
    @Test
    fun `free space`() = session {
        val quota = expect(
            207, "PROPFIND /", "Content-Type: application/xml", "Depth: 0",
            body = propfind(listOf("quota-available-bytes", "quota-used-bytes")),
        ).multiStatus
        assertEquals(2, quota.properties("/").size)
    }

    /**
     * gvfs knows Digest only with MD5, and counts how often it has used a nonce.
     *
     * So the server must offer MD5 next to SHA-256, and must accept one nonce with a rising count. The name of the file
     * has an accent, and here it is escaped in capital letters.
     */
    @Test
    fun `log in`() = clientTest(
        *headers,
        authentication = Authentication(listOf(Account(User("alice"), PasswordHash.of("alice", "s é")))),
    ) {
        val alice = DigestClient("alice", "s é", "MD5")
        val challenge = alice.challenge(expect(401, "OPTIONS /").all("WWW-Authenticate"))
        for ((index, method) in listOf("OPTIONS", "PROPFIND", "PROPFIND").withIndex()) {
            val authorization = alice.authorization(challenge, method, "/", count = index + 1)
            expect(if (method == "OPTIONS") 200 else 207, "$method /", "Authorization: $authorization")
        }
        val uri = "/a%20%C3%A9.txt"
        expect(201, "PUT $uri", "Authorization: ${alice.authorization(challenge, "PUT", uri, 4)}", body = "hello")
    }
}
