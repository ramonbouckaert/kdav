package io.bouckaert.kdav.client.macos

import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The Finder and everything else that uses a mounted server on macOS.
 *
 * Not recorded from a Mac, but written from Apple's source of the file system,
 * [webdavfs 403.100.1](https://github.com/apple-oss-distributions/webdavfs). The names that it asks for are from
 * [sabre/dav](https://sabre.io/dav/clients/finder/).
 *
 * macOS turns what programs do with files into requests. Programs know nothing about WebDAV, so there are many
 * requests, and everything that a Mac keeps with a file must have a place on the server.
 */
class FinderTest {
    /** A [test] with the headers that macOS sends every time. */
    private fun session(test: ClientTestScope.() -> Unit) =
        clientTest("User-Agent: WebDAVFS/1.7 (01708000) Darwin/9.6.0 (i386)", "Accept: */*", test = test)

    /** A PROPFIND body with these [names], with the same line breaks as in Apple's source. */
    private fun propfind(vararg names: String) = names.joinToString(
        separator = "",
        prefix = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<D:propfind xmlns:D=\"DAV:\">\n<D:prop>\n",
        postfix = "</D:prop>\n</D:propfind>\n",
    ) { "<D:$it/>\n" }

    /** What macOS asks to find out whether something exists, how large it is, and whether it is a folder. */
    private fun ClientTestScope.stat(status: Int, path: String, depth: Int = 0) = expect(
        status, "PROPFIND $path", "Content-Type: text/xml", "Depth: $depth",
        body = propfind("getlastmodified", "getcontentlength", "creationdate", "resourcetype"),
    )

    /** Locks a file for ten minutes and returns the token. The owner is the same for every Mac. */
    private fun ClientTestScope.lock(path: String): String {
        val answer = expect(
            200, "LOCK $path", "Depth: 0", "Timeout: Second-600", "Content-Type: text/xml; charset=\"utf-8\"",
            body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<D:lockinfo xmlns:D=\"DAV:\">\n" +
                "<D:lockscope><D:exclusive/></D:lockscope>\n<D:locktype><D:write/></D:locktype>\n<D:owner>\n" +
                "<D:href>http://www.apple.com/webdav_fs/</D:href>\n</D:owner>\n</D:lockinfo>\n",
        )
        return answer.lockToken
    }

    /**
     * Sends the new content of a file, with the [token] of its lock.
     *
     * The body comes in chunks, so the length is not in `Content-Length` but in a header of Apple's own. A server that
     * cannot read chunks would store an empty file. Afterwards, macOS asks for the new entity tag.
     */
    private fun ClientTestScope.upload(path: String, content: String, token: String) {
        val length = content.toByteArray().size
        expect(
            204, "PUT $path", "X-Expected-Entity-Length: $length", "If: (<$token>)", "Transfer-Encoding: chunked",
            body = content,
        )
        val stored = expect(
            207, "PROPFIND $path", "Content-Type: text/xml", "Depth: 0", body = propfind("getlastmodified", "getetag"),
        ).multiStatus
        assertNotNull(stored.value(stored.hrefs.single(), "getetag"))
    }

    /**
     * What happens when a program writes a new file. It is created empty with PUT, then locked, and filled with a
     * second PUT.
     */
    private fun ClientTestScope.create(path: String, content: String) {
        stat(404, path)
        expect(201, "PUT $path", "Content-Length: 0")
        stat(207, path)
        val token = lock(path)
        upload(path, content, token)
        expect(204, "UNLOCK $path", "Lock-Token: <$token>")
    }

    /**
     * "Connect to Server" in the Finder, and a look into a folder.
     *
     * - `OPTIONS` must have class 2. Without it, macOS mounts the server read-only.
     * - It asks for the free space with the names from RFC 4331 and with two older ones. The latter must have 404.
     * - It looks for several names that have a meaning on a Mac, like `.DS_Store`. None exists, and each needs a clear
     *   404.
     * - The first folder is listed with one more property than the others, in a namespace of Apple's.
     */
    @Test
    fun `connect and open a folder`() = session {
        directory.resolve("Fotos").createDirectory().resolve("a.txt").writeText("hello")
        assertContains(expect(200, "OPTIONS /").list("DAV"), "2") // otherwise it is read-only
        stat(207, "/")
        val quota = expect(
            207, "PROPFIND /", "Content-Type: text/xml", "Depth: 0",
            body = propfind("quota-available-bytes", "quota-used-bytes", "quota", "quotaused"),
        ).multiStatus
        assertEquals(listOf(2, 2), listOf(200, 404).map { quota.properties("/", it).size })
        for (name in listOf("._.", ".DS_Store", ".metadata_never_index", ".Spotlight-V100", "Contents")) {
            stat(404, "/$name")
        }

        // The root is listed with one more property than other folders.
        val root = expect(
            207, "PROPFIND /", "Content-Type: text/xml", "Depth: 1",
            body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<D:propfind xmlns:D=\"DAV:\">\n" +
                "<D:prop xmlns:A=\"http://www.apple.com/webdav_fs/props/\">\n<D:getlastmodified/>\n" +
                "<D:getcontentlength/>\n<D:creationdate/>\n<D:resourcetype/>\n<A:appledoubleheader/>\n</D:prop>\n" +
                "</D:propfind>\n",
        ).multiStatus
        assertEquals(setOf("/", "/Fotos/"), root.hrefs.toSet())
        val folder = stat(207, "/Fotos/", 1).multiStatus
        assertEquals("5", folder.value("/Fotos/a.txt", "getcontentlength"))
    }

    /**
     * A file is dragged into the window of the server.
     *
     * macOS creates two files. What a Mac disk stores as attributes of the file goes into a second one, whose name
     * begins with `._`. kdav treats it like any other file. The content has an accent, so its length in bytes is not
     * the number of letters, and the character may be divided between two chunks.
     */
    @Test
    fun `copy a file to the server`() = session {
        create("/a.txt", "héllo")
        create("/._a.txt", "attributes that macOS keeps in a second file")
        assertEquals("héllo", directory.resolve("a.txt").readText())
        assertEquals(2, directory.listDirectoryEntries().size)
    }

    /**
     * A program has a file open for a long time, writes to it, and then moves and deletes it.
     *
     * macOS refreshes the lock before it expires, with a LOCK that has no body. The token must stay the same. Another
     * program without the token gets 423. MOVE and DELETE have the token of the file itself, which must be enough, and
     * the lock is gone after both. So the file needs a new one at its new place.
     */
    @Test
    fun `keep a file open`() = session {
        create("/a.txt", "one")
        val token = lock("/a.txt")
        val refreshed = expect(
            200, "LOCK /a.txt", "Depth: 0", "Timeout: Second-600", "Content-Type: text/xml", "If: (<$token>)",
        )
        assertEquals(listOf(token, 600L), listOf(refreshed.lock.token, refreshed.lock.seconds))
        upload("/a.txt", "two", token)
        // Another program can't change it.
        expect(423, "PUT /a.txt", "Transfer-Encoding: chunked", body = "three")
        // A file is moved or deleted together with its lock.
        expect(201, "MOVE /a.txt", "If: (<$token>)", "Destination: $server/b.txt")
        val newToken = lock("/b.txt")
        expect(204, "DELETE /b.txt", "If: (<$newToken>)")
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    /**
     * A file replaces another one, and a folder replaces an empty one.
     *
     * macOS never sends an `Overwrite` header. According to RFC 4918 section 10.6, an existing file must be replaced
     * then. macOS itself has made sure that this is what the program wants. It takes the time of a change from the
     * header `Date`, so this must be there in the right format.
     */
    @Test
    fun `rename and delete`() = session {
        create("/a.txt", "one")
        create("/b.txt", "two")
        for (path in listOf("/Folder/", "/Empty/")) assertNotNull(expect(201, "MKCOL $path")["Date"])
        // There is never an Overwrite header, so this replaces b.txt.
        val moved = expect(204, "MOVE /a.txt", "Destination: $server/b.txt")
        ZonedDateTime.parse(moved["Date"]!!, DateTimeFormatter.RFC_1123_DATE_TIME) // used as the time of the change
        assertEquals("one", directory.resolve("b.txt").readText())

        // It checks that a folder is empty before it replaces it.
        assertEquals(listOf("/Empty/"), stat(207, "/Empty/", 1).multiStatus.hrefs)
        expect(204, "MOVE /Folder/", "Destination: $server/Empty/")
        expect(204, "DELETE /Empty/")
        assertEquals(listOf("b.txt"), directory.listDirectoryEntries().map { it.name })
    }

    /**
     * Large files are read in parts, and other files are kept until they have changed.
     *
     * - With `If-Modified-Since`, macOS asks whether its copy is still good.
     * - For a part, it takes whatever comes back. A server that ignored `Range` would give programs the wrong bytes.
     * - It continues a download with a date in `If-Range`. RFC 9110 section 13.1.5 allows a date only if it is a strong
     *   validator, and kdav does not regard it as one, because a file can change twice in one second. So kdav sends the
     *   whole file, and macOS starts again.
     */
    @Test
    fun `read a file`() = session {
        directory.resolve("a.txt").writeText("0123456789")
        val whole = expect(200, "GET /a.txt")
        assertEquals("0123456789", whole.text)
        expect(304, "GET /a.txt", "If-Modified-Since: ${whole["Last-Modified"]}")
        // The Mac takes whatever comes back for the part that it asked for.
        assertEquals("4567", expect(206, "GET /a.txt", "Range: bytes=4-7").text)
        // It continues a download only if a date says that the file is the same, and kdav doesn't trust those. Then it
        // starts again.
        val rest = expect(200, "GET /a.txt", "If-Range: ${whole["Last-Modified"]}", "Range: bytes=4-")
        assertEquals("0123456789", rest.text)
    }

    /**
     * macOS writes an accent as a character of its own, after the letter.
     *
     * "ü" is then two characters, `u` and U+0308, while most other systems use one. kdav must keep the name as it was
     * sent. If it came back in the other form, a Mac might not find its own file again.
     */
    @Test
    fun `names with accents`() = session {
        create("/u%CC%88.txt", "hello")
        assertEquals("u\u0308.txt", directory.listDirectoryEntries().single().name)
        assertContains(stat(207, "/", 1).multiStatus.hrefs, "/u%CC%88.txt")
        expect(200, "GET /u%CC%88.txt")
    }
}
