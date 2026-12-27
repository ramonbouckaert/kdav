package io.bouckaert.kdav.client.webdavfs

import io.bouckaert.kdav.client.Answer
import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * [webdavfs](https://github.com/miquels/webdavfs), which mounts a server as a file system on Linux.
 *
 * Recorded from webdavfs 1.0 in December 2026. Unlike davfs2, it keeps no copies of files: each time a program writes
 * something, it sends only that, with PATCH in the format of SabreDAV. Without that, it only lets programs read.
 */
class WebdavfsTest {
    /** A [test] with the header that webdavfs sends every time. */
    private fun session(test: ClientTestScope.() -> Unit) =
        clientTest("User-Agent: fuse-webdavfs/1.0 (Go) linux (arm64)", test = test)

    /** What webdavfs asks when a program looks for a file, and again when it has created one. */
    private fun ClientTestScope.find(status: Int, path: String): Answer = expect(
        status, "PROPFIND $path", "Apply-To-Redirect-Ref: T", "Content-Type: text/xml", "Depth: 0",
        body = """<?xml version="1.0" encoding="utf-8" ?><D:propfind xmlns:D='DAV:'><D:prop>""" +
            "<D:resourcetype/><D:creationdate/><D:getlastmodified/><D:getetag/><D:getcontentlength/><D:reftarget/>" +
            "</D:prop></D:propfind>",
    )

    /** Sends [content] that a program has written after the first [start] bytes of a file, which must still exist. */
    private fun ClientTestScope.write(path: String, start: Int, content: String) = expect(
        204, "PATCH $path", "Content-Type: application/x-sabredav-partialupdate", "If-Match: *",
        "X-Update-Range: bytes=$start-", body = content,
    )

    /**
     * Creates a file that the program does not want to be emptied if somebody else has just created it. If the program
     * wants to be the only one to create it, the [condition] says so.
     */
    private fun ClientTestScope.create(status: Int, path: String, vararg condition: String) = expect(
        status, "PATCH $path", "Content-Type: application/x-sabredav-partialupdate", *condition,
        "X-Update-Range: bytes=0-", body = "",
    )

    /**
     * Mounting. The `DAV` header must have `sabredav-partialupdate`, although PATCH does not work on the folder itself.
     * Otherwise webdavfs mounts it so that nobody can change anything.
     */
    @Test
    fun `mount with permission to write`() = session {
        val options = expect(200, "OPTIONS /", "Accept: */*")
        assertContains(options.list("DAV"), "sabredav-partialupdate")
        find(207, "/")
        find(404, "/.Trash") // from the desktop
    }

    /** `echo hello > new`, then `echo world >> new`. The second one must not replace what the first one has written. */
    @Test
    fun `write a file and add to it`() = session {
        find(404, "/new")
        expect(201, "PUT /new", body = "")
        find(207, "/new")
        write("/new", 0, "hello\n")
        write("/new", 6, "world\n")
        assertEquals("hello\nworld\n", directory.resolve("new").readText())
        assertEquals("world\n", expect(206, "GET /new", "Range: bytes=6-11").text)
    }

    /**
     * `echo first >> log` when there is no such file, and `mktemp`. Both create the file with PATCH, and the answer
     * must be 201 for that. If the file is there already, the first one must leave it as it is, and the second one must
     * fail.
     */
    @Test
    fun `create a file without emptying it`() = session {
        find(404, "/log")
        create(201, "/log")
        find(207, "/log")
        write("/log", 0, "first\n")
        create(204, "/log")
        create(201, "/tmp.S6ykEi", "If-None-Match: *")
        create(412, "/log", "If-None-Match: *")
        assertEquals("first\n", directory.resolve("log").readText())
    }

    /**
     * `dd conv=notrunc`, `truncate -s 20` and `truncate -s 0`. A file grows by a zero at its new end, and what comes
     * before that must be zeros too. The entity tag must change every time, because webdavfs goes by that and the time.
     */
    @Test
    fun `change a file in the middle and set its length`() = session {
        directory.resolve("new").writeText("hello\nworld\n")
        val etags = mutableListOf(expect(200, "HEAD /new")["ETag"])
        etags += write("/new", 2, "X")["ETag"]
        etags += write("/new", 3, "Y")["ETag"]
        etags += write("/new", 19, "\u0000")["ETag"]
        assertEquals("heXYo\nworld\n" + "\u0000".repeat(8), directory.resolve("new").readText())
        etags += expect(204, "PUT /new", "If-Match: *", body = "")["ETag"]
        assertEquals("", directory.resolve("new").readText())
        for ((old, new) in etags.zipWithNext()) assertNotEquals(old, new)
        assertEquals(etags.last(), expect(200, "HEAD /new")["ETag"])
    }
}
