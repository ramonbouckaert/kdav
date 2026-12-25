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

/** gvfs, which GNOME's Files uses. Recorded from gvfs 1.60.0 in December 2026. */
class GvfsTest {
    private val headers = arrayOf(
        "Accept-Encoding: gzip, deflate", "User-Agent: gvfs/1.60.0", "Accept-Language: en-us, en;q=0.9",
        "Connection: Keep-Alive",
    )

    private fun session(test: ClientTestScope.() -> Unit) = clientTest(*headers, test = test)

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

    /** What it asks to show a file or a folder. */
    private fun ClientTestScope.info(status: Int, path: String, depth: Int = 0) = expect(
        status, "PROPFIND $path", "Content-Type: application/xml", "Depth: $depth", "Apply-To-Redirect-Ref: T",
        body = propfind(
            listOf(
                "creationdate", "displayname", "getcontentlength", "getcontenttype", "getetag", "getlastmodified",
                "resourcetype",
            ),
        ),
    )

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
    }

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

    @Test
    fun `free space`() = session {
        val quota = expect(
            207, "PROPFIND /", "Content-Type: application/xml", "Depth: 0",
            body = propfind(listOf("quota-available-bytes", "quota-used-bytes")),
        ).multiStatus
        assertEquals(2, quota.properties("/").size)
    }

    /** gvfs knows only MD5, and counts how often it has used a nonce. */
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
