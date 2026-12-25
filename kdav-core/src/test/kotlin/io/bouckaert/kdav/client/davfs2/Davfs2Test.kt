package io.bouckaert.kdav.client.davfs2

import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.dav
import io.bouckaert.kdav.qName
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import javax.xml.namespace.QName
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * [davfs2](https://savannah.nongnu.org/projects/davfs2), which mounts a server as a file system on Linux.
 *
 * Recorded from davfs2 1.7.2 with neon 0.36.0 in December 2026. Programs see ordinary files. davfs2 keeps copies of
 * them, and uploads a file some seconds after a program has closed it. In between, it holds a lock, and it checks the
 * entity tag to find out whether anybody else has changed the file. So it depends on both more than any other client
 * here.
 *
 * How it logs in is in [CadaverTest][io.bouckaert.kdav.client.cadaver.CadaverTest], because the two use the same
 * library.
 */
class Davfs2Test {
    /** A [test] with the headers that davfs2 sends every time. */
    private fun session(test: ClientTestScope.() -> Unit) =
        clientTest("User-Agent: davfs2/1.7.2 neon/0.36.0", "Connection: TE", "TE: trailers", test = test)

    /** Whether a file is a program. The property comes from Apache's `mod_dav_fs`, and neon and davfs2 know it. */
    private val executable = QName("http://apache.org/dav/props/", "executable")

    /** What davfs2 asks when somebody opens the folder at this [path]. */
    private fun ClientTestScope.list(path: String) = expect(
        207, "PROPFIND $path", "Depth: 1", "Content-Type: application/xml", body = """
            <?xml version="1.0" encoding="utf-8"?>
            <propfind xmlns="DAV:"><prop>
            <resourcetype xmlns="DAV:"/>
            <getcontentlength xmlns="DAV:"/>
            <getetag xmlns="DAV:"/>
            <getlastmodified xmlns="DAV:"/>
            <executable xmlns="http://apache.org/dav/props/"/>
            </prop></propfind>

        """.trimIndent(),
    ).multiStatus

    /**
     * Locks a file as davfs2 does before a program writes to it, and returns the token. The [status] is 201 if this
     * creates the file. The answer must confirm what was asked for, with half an hour.
     */
    private fun ClientTestScope.lock(status: Int, path: String): String {
        val answer = expect(
            status, "LOCK $path", "Content-Type: application/xml", "Depth: 0", "Timeout: Second-1800", body = """
                <?xml version="1.0" encoding="utf-8"?>
                <lockinfo xmlns='DAV:'>
                 <lockscope><exclusive/></lockscope>
                <locktype><write/></locktype><owner>davfs2 1.7.2</owner>
                </lockinfo>

            """.trimIndent(),
        )
        assertEquals(listOf("exclusive", "write", "0"), listOf(answer.lock.scope, answer.lock.type, answer.lock.depth))
        assertEquals(1800, answer.lock.seconds)
        return answer.lockToken
    }

    /** The entity tag of a file. The HEAD must also have its right length, which davfs2 shows to programs. */
    private fun ClientTestScope.etag(path: String): String {
        val answer = expect(200, "HEAD $path")
        assertEquals("${Files.size(directory.resolve(path.drop(1)))}", answer["Content-Length"])
        return answer["ETag"]!!
    }

    /**
     * Sends the new content of a file, which must still have this [etag], and returns the new entity tag. The new one
     * must differ, or davfs2 would not notice changes.
     */
    private fun ClientTestScope.upload(path: String, content: String, etag: String, token: String): String {
        expect(204, "PUT $path", "If-Match: $etag", "If: <$server$path> (<$token>)", body = content)
        return etag(path).also { assertNotEquals(etag, it) }
    }

    /** Removes the lock with this [token]. */
    private fun ClientTestScope.unlock(path: String, token: String) =
        expect(204, "UNLOCK $path", "Lock-Token: <$token>")

    /**
     * What happens when a program writes a new file. LOCK on a URL where nothing is creates an empty file (RFC 4918
     * section 7.3), so that nobody else can take the name. The content follows later. Returns the entity tag.
     */
    private fun ClientTestScope.create(path: String, content: String): String {
        val token = lock(201, path)
        return upload(path, content, etag(path), token).also { unlock(path, token) }
    }

    /**
     * `mount -t davfs`, then `ls -l`.
     *
     * - `OPTIONS` must have class 2. Without it, davfs2 does not lock files.
     * - The folder itself must be in the list. Other folders must have a slash at the end and the type `collection`.
     * - The entity tag in the list must be the same as in HEAD, because davfs2 compares the two.
     * - `executable` must be `T` for a program and `F` for other files. A folder does not have it, so there it must be
     *   reported with 404 and not left out.
     */
    @Test
    fun `mount and list`() = session {
        directory.resolve("a é.txt").writeText("hello")
        directory.resolve("dir").createDirectory()
        directory.resolve("run").createFile(PosixFilePermissions.asFileAttribute(PosixFilePermission.entries.toSet()))
        val options = expect(200, "OPTIONS /", "Keep-Alive: ")
        assertContains(options.list("DAV"), "2") // without it, davfs2 doesn't lock

        val members = list("/")
        assertEquals(setOf("/", "/a%20%C3%A9.txt", "/dir/", "/run"), members.hrefs.toSet())
        assertEquals("5", members.value("/a%20%C3%A9.txt", "getcontentlength"))
        assertEquals(expect(200, "HEAD /a%20%c3%a9.txt")["ETag"], members.value("/a%20%C3%A9.txt", "getetag"))
        for ((href, value) in mapOf("/a%20%C3%A9.txt" to "F", "/run" to "T")) {
            assertEquals(value, members.properties(href).getValue(executable).textContent, href)
        }
        assertContains(members.properties("/dir/", 404), executable)
        for ((href, types) in mapOf("/dir/" to listOf(dav("collection")), "/a%20%C3%A9.txt" to emptyList())) {
            val type = members.properties(href).getValue(dav("resourcetype"))
            assertEquals(types, type.childElements.map { it.qName }, href)
        }
    }

    /** `df`, which shows the size of the file system. Both properties are from RFC 4331, and must be numbers. */
    @Test
    fun `free space`() = session {
        val quota = expect(
            207, "PROPFIND /", "Depth: 0", "Content-Type: application/xml", body = """
                <?xml version="1.0" encoding="utf-8"?>
                <propfind xmlns="DAV:"><prop>
                <quota-available-bytes xmlns="DAV:"/>
                <quota-used-bytes xmlns="DAV:"/>
                </prop></propfind>

            """.trimIndent(),
        ).multiStatus
        for (name in listOf("quota-available-bytes", "quota-used-bytes")) {
            assertEquals(true, quota.value("/", name)?.toLong()?.let { it >= 0 }, name)
        }
    }

    /**
     * A program writes a file, and later adds a line to it.
     *
     * For the second upload davfs2 doesn't ask for the entity tag again. It uses the one from after the first, so
     * nothing that kdav does by itself may change it, like removing the lock.
     */
    @Test
    fun `write and change a file`() = session {
        val etag = create("/a.txt", "hello\n")
        assertEquals("hello\n", directory.resolve("a.txt").readText())

        // Later changes use the entity tag that davfs2 already has.
        val token = lock(200, "/a.txt")
        upload("/a.txt", "hello\nmore\n", etag, token)
        unlock("/a.txt", token)
        assertEquals("hello\nmore\n", directory.resolve("a.txt").readText())
        assertEquals("11", list("/").value("/a.txt", "getcontentlength"))
    }

    /**
     * Another program changes the file directly in ZFS, without WebDAV, while davfs2 still has the old content.
     *
     * The upload has the old entity tag and must be refused with 412, although the lock is valid. Otherwise the changes
     * of the other program would be lost. This only works because kdav makes the entity tag from what ZFS knows about
     * the file, and not from its own requests.
     */
    @Test
    fun `a file that something else has changed`() = session {
        val etag = create("/a.txt", "hello\n")
        directory.resolve("a.txt").writeText("from another program\n")
        val token = lock(200, "/a.txt")
        expect(412, "PUT /a.txt", "If-Match: $etag", "If: <$server/a.txt> (<$token>)", body = "x")
        unlock("/a.txt", token)
        assertEquals("from another program\n", directory.resolve("a.txt").readText())
    }

    /**
     * `touch empty`.
     *
     * davfs2 uploads even an empty file after it has created it with LOCK, with `Content-Length: 0`. This must work
     * like any other upload.
     */
    @Test
    fun `an empty file`() = session {
        val token = lock(201, "/empty")
        expect(204, "PUT /empty", "If-Match: ${etag("/empty")}", "If: <$server/empty> (<$token>)", body = "")
        etag("/empty")
        unlock("/empty", token)
        assertEquals("", directory.resolve("empty").readText())
    }

    /**
     * `mv` for a file and for a folder, `rm` and `rmdir`.
     *
     * After moving a file davfs2 asks for its entity tag. A folder is moved with everything in it, and the names have
     * accents, which it escapes in small letters.
     */
    @Test
    fun `move and delete`() = session {
        create("/a.txt", "hello\n")
        expect(201, "MKCOL /dir/")
        expect(201, "MOVE /a.txt", "Destination: $server/dir/b%20%c3%a9.txt", "Overwrite: T")
        assertEquals("hello\n", directory.resolve("dir/b é.txt").readText())
        assertNotNull(expect(200, "HEAD /dir/b%20%c3%a9.txt")["ETag"])
        expect(201, "MOVE /dir/", "Destination: $server/dir2/", "Overwrite: T")
        assertEquals("hello\n", directory.resolve("dir2/b é.txt").readText())
        expect(204, "DELETE /dir2/b%20%c3%a9.txt")
        expect(204, "DELETE /dir2/")
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    /**
     * Many editors write a new file, and give it the name of the old one as soon as they have closed it.
     *
     * davfs2 waits with uploads, so at the time of the MOVE the new file is still empty and locked. It uploads the
     * content only under the final name. The old file must be replaced, and the lock must not go along (RFC 4918
     * section 7.6), so davfs2 can take out a new one there.
     */
    @Test
    fun `save in an editor`() = session {
        create("/doc", "v1\n")
        // davfs2 has not uploaded the new file yet when it is renamed.
        val newToken = lock(201, "/doc.new")
        etag("/doc.new")
        expect(
            204, "MOVE /doc.new", "Destination: $server/doc", "Overwrite: T", "If: <$server/doc.new> (<$newToken>)",
        )
        // The lock is not moved, so it needs another.
        val token = lock(200, "/doc")
        upload("/doc", "v2\n", etag("/doc"), token)
        unlock("/doc", token)
        assertEquals("v2\n", directory.resolve("doc").readText())
        assertFalse(directory.resolve("doc.new").exists())
    }

    /**
     * `chmod +x`, and then a program that changes the file.
     *
     * Setting the property must not change the entity tag, because the content is still the same. Otherwise davfs2
     * would download the file again, or refuse to upload the next change. It asks with GET whether its copy is still
     * good, which must have 304.
     *
     * The file on the server must become executable too, and after `chmod -x` not be so any more.
     */
    @Test
    fun `make a file executable and open it again`() = session {
        val etag = create("/doc", "v2\n")
        val modified = expect(200, "HEAD /doc")["Last-Modified"]
        fun chmod(value: String) {
            val change = expect(
                207, "PROPPATCH /doc", "Content-Type: application/xml",
                body = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n<D:propertyupdate xmlns:D=\"DAV:\"><D:set>" +
                    "<D:prop><executable xmlns=\"${executable.namespaceURI}\">$value</executable></D:prop></D:set>\n" +
                    "</D:propertyupdate>\n",
            ).multiStatus
            assertEquals(setOf(executable), change.properties("/doc").keys)
            assertEquals(value, list("/").properties("/doc").getValue(executable).textContent)
            assertEquals(value == "T", Files.isExecutable(directory.resolve("doc")))
        }
        chmod("T")

        // davfs2 still has the content, and it has not changed.
        val token = lock(200, "/doc")
        expect(304, "GET /doc", "If-None-Match: $etag", "If-Modified-Since: $modified")
        upload("/doc", "v3\n", etag, token)
        unlock("/doc", token)
        assertTrue(Files.isExecutable(directory.resolve("doc")))
        chmod("F")
    }
}
