package io.bouckaert.kdav.client.davfs2

import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.dav
import io.bouckaert.kdav.qName
import java.nio.file.Files
import javax.xml.namespace.QName
import kotlin.io.path.createDirectory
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

/**
 * davfs2, which mounts a server as a file system on Linux. Recorded from davfs2 1.7.2 with neon 0.36.0 in December
 * 2026.
 */
class Davfs2Test {
    private fun session(test: ClientTestScope.() -> Unit) =
        clientTest("User-Agent: davfs2/1.7.2 neon/0.36.0", "Connection: TE", "TE: trailers", test = test)

    private val executable = QName("http://apache.org/dav/props/", "executable")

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

    private fun ClientTestScope.etag(path: String): String {
        val answer = expect(200, "HEAD $path")
        assertEquals("${Files.size(directory.resolve(path.drop(1)))}", answer["Content-Length"])
        return answer["ETag"]!!
    }

    /** Sends the new content of a file, which must still have this [etag], and returns the new entity tag. */
    private fun ClientTestScope.upload(path: String, content: String, etag: String, token: String): String {
        expect(204, "PUT $path", "If-Match: $etag", "If: <$server$path> (<$token>)", body = content)
        return etag(path).also { assertNotEquals(etag, it) }
    }

    private fun ClientTestScope.unlock(path: String, token: String) =
        expect(204, "UNLOCK $path", "Lock-Token: <$token>")

    /** What happens when a program writes a new file. */
    private fun ClientTestScope.create(path: String, content: String): String {
        val token = lock(201, path)
        return upload(path, content, etag(path), token).also { unlock(path, token) }
    }

    @Test
    fun `mount and list`() = session {
        directory.resolve("a é.txt").writeText("hello")
        directory.resolve("dir").createDirectory()
        val options = expect(200, "OPTIONS /", "Keep-Alive: ")
        assertContains(options.list("DAV"), "2") // without it, davfs2 doesn't lock

        val members = list("/")
        assertEquals(setOf("/", "/a%20%C3%A9.txt", "/dir/"), members.hrefs.toSet())
        assertEquals("5", members.value("/a%20%C3%A9.txt", "getcontentlength"))
        assertEquals(expect(200, "HEAD /a%20%c3%a9.txt")["ETag"], members.value("/a%20%C3%A9.txt", "getetag"))
        assertEquals(setOf(executable), members.properties("/a%20%C3%A9.txt", 404).keys)
        for ((href, types) in mapOf("/dir/" to listOf(dav("collection")), "/a%20%C3%A9.txt" to emptyList())) {
            val type = members.properties(href).getValue(dav("resourcetype"))
            assertEquals(types, type.childElements.map { it.qName }, href)
        }
    }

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

    @Test
    fun `a file that something else has changed`() = session {
        val etag = create("/a.txt", "hello\n")
        directory.resolve("a.txt").writeText("from another program\n")
        val token = lock(200, "/a.txt")
        expect(412, "PUT /a.txt", "If-Match: $etag", "If: <$server/a.txt> (<$token>)", body = "x")
        unlock("/a.txt", token)
        assertEquals("from another program\n", directory.resolve("a.txt").readText())
    }

    @Test
    fun `an empty file`() = session {
        val token = lock(201, "/empty")
        expect(204, "PUT /empty", "If-Match: ${etag("/empty")}", "If: <$server/empty> (<$token>)", body = "")
        etag("/empty")
        unlock("/empty", token)
        assertEquals("", directory.resolve("empty").readText())
    }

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

    /** Many editors write a new file, and give it the name of the old one as soon as they have closed it. */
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

    @Test
    fun `make a file executable and open it again`() = session {
        val etag = create("/doc", "v2\n")
        val modified = expect(200, "HEAD /doc")["Last-Modified"]
        val change = expect(
            207, "PROPPATCH /doc", "Content-Type: application/xml",
            body = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n<D:propertyupdate xmlns:D=\"DAV:\"><D:set><D:prop>" +
                "<executable xmlns=\"${executable.namespaceURI}\">T</executable></D:prop></D:set>\n" +
                "</D:propertyupdate>\n",
        ).multiStatus
        assertEquals(setOf(executable), change.properties("/doc").keys)
        assertEquals("T", list("/").properties("/doc").getValue(executable).textContent)

        // davfs2 still has the content, and it has not changed.
        val token = lock(200, "/doc")
        expect(304, "GET /doc", "If-None-Match: $etag", "If-Modified-Since: $modified")
        upload("/doc", "v3\n", etag, token)
        unlock("/doc", token)
    }
}
