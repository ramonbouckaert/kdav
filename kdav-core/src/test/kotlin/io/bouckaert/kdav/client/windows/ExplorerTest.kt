package io.bouckaert.kdav.client.windows

import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.dav
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Network drives in Windows Explorer, which the "mini-redirector" (the WebClient service) connects.
 *
 * Not recorded from Windows, but put together from what others have published:
 *
 * - the order of the requests: [webdav-provider](https://github.com/alexbakker/webdav-provider/issues/14) and
 *   [iris](https://github.com/kataras/iris/issues/1866), which has their headers too
 * - LOCK and PROPPATCH: the [Coils wiki](https://sourceforge.net/p/coils/wiki/MSRedirector/)
 * - what Windows needs from the answers: Julian Reschke's
 *   [list of problems](https://greenbytes.de/tech/webdav/webdav-redirector-list.html) and
 *   [MS-WDVSE](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-wdvse/)
 *
 * Every program on Windows can use such a drive. What Microsoft Office does with it is in
 * [OfficeTest][io.bouckaert.kdav.client.office.OfficeTest].
 */
class ExplorerTest {
    /**
     * A [test] with the headers that the drive sends every time. `translate: f` asks a Microsoft server for the file
     * itself, and not for what a script in it would show.
     */
    private fun session(test: ClientTestScope.() -> Unit) = clientTest(
        "Connection: Keep-Alive", "User-Agent: Microsoft-WebDAV-MiniRedir/10.0.19042", "translate: f", test = test,
    )

    /** Windows asks for properties without a body, which means all of them. */
    private fun ClientTestScope.propfind(status: Int, path: String, depth: Int = 0) =
        expect(status, "PROPFIND $path", "Depth: $depth", "Content-Length: 0")

    /** Locks a file for an hour and returns the token. */
    private fun ClientTestScope.lock(path: String): String {
        val answer = expect(
            200, "LOCK $path", "Cache-Control: no-cache", "Pragma: no-cache",
            "Content-Type: text/xml; charset=\"utf-8\"", "Timeout: Second-3600",
            body = "<?xml version=\"1.0\" encoding=\"utf-8\" ?><D:lockinfo xmlns:D=\"DAV:\">" +
                "<D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype>" +
                "<D:owner><D:href>alice</D:href></D:owner></D:lockinfo>",
        )
        assertEquals(3600, answer.lock.seconds)
        return answer.lockToken
    }

    /**
     * Sets the times and attributes that a file had on the Windows disk, in four properties of Microsoft's.
     *
     * Explorer says that the copy failed if this is refused.
     */
    private fun ClientTestScope.setTimes(path: String, token: String) {
        val answer = expect(
            207, "PROPPATCH $path", "Cache-Control: no-cache", "Pragma: no-cache",
            "Content-Type: text/xml; charset=\"utf-8\"", "If: (<$token>)",
            body = "<?xml version=\"1.0\" encoding=\"utf-8\" ?><D:propertyupdate xmlns:D=\"DAV:\" " +
                "xmlns:Z=\"urn:schemas-microsoft-com:\"><D:set><D:prop>" +
                "<Z:Win32CreationTime>Mon, 26 Nov 2012 22:48:16 GMT</Z:Win32CreationTime>" +
                "<Z:Win32LastAccessTime>Mon, 26 Nov 2012 22:48:16 GMT</Z:Win32LastAccessTime>" +
                "<Z:Win32LastModifiedTime>Mon, 26 Nov 2012 22:48:16 GMT</Z:Win32LastModifiedTime>" +
                "<Z:Win32FileAttributes>00000020</Z:Win32FileAttributes></D:prop></D:set></D:propertyupdate>",
        ).multiStatus
        assertEquals(4, answer.properties(answer.hrefs.single()).size)
    }

    /**
     * What happens when a file is copied to the drive: it is created empty, locked, given its times, filled, given its
     * times again, and unlocked.
     */
    private fun ClientTestScope.copyIn(path: String, content: String) {
        propfind(404, path)
        expect(201, "PUT $path", "Content-Length: 0")
        val token = lock(path)
        setTimes(path, token)
        expect(200, "HEAD $path")
        expect(204, "PUT $path", "If: (<$token>)", body = content)
        setTimes(path, token)
        expect(204, "UNLOCK $path", "Lock-Token: <$token>")
    }

    /**
     * `net use`, and then a look into a folder in Explorer.
     *
     * - `OPTIONS` must have class 2. Without it, the drive is read-only.
     * - `MS-Author-Via: DAV` tells Microsoft's programs to use WebDAV, and not an older protocol of their own.
     * - Windows looks for `desktop.ini` in every folder and needs a clear 404.
     * - It leaves out the slash at the end of a folder, and must not be sent elsewhere for that.
     * - The four properties at the end are what Explorer shows of a file.
     */
    @Test
    fun `map a drive and open a folder`() = session {
        directory.resolve("Neuer Ordner").createDirectory().resolve("ä.txt").writeText("hello")
        val options = expect(200, "OPTIONS /")
        assertContains(options.list("DAV"), "1")
        assertContains(options.list("DAV"), "2") // otherwise the drive is read-only
        assertEquals("DAV", options["MS-Author-Via"])

        propfind(207, "/")
        assertEquals(setOf("/", "/Neuer%20Ordner/"), propfind(207, "/", 1).multiStatus.hrefs.toSet())
        propfind(404, "/desktop.ini")
        // It leaves out the slash at the end.
        propfind(207, "/Neuer%20Ordner")
        val members = propfind(207, "/Neuer%20Ordner", 1).multiStatus
        assertEquals(setOf("/Neuer%20Ordner/", "/Neuer%20Ordner/%C3%A4.txt"), members.hrefs.toSet())
        val file = "/Neuer%20Ordner/%C3%A4.txt"
        for (name in listOf("getcontentlength", "getlastmodified", "creationdate", "resourcetype")) {
            assertTrue(members.value(file, name) != null, name)
        }
        assertEquals("hello", expect(200, "GET $file").text)
    }

    /**
     * A file is copied to the drive, with an accent and a space in its name.
     *
     * Afterwards the four properties must be in the answers to a request for all of them. The modification time is also
     * that of the file itself, so every other client sees it as well. The upload comes between the two times that it is
     * set, so the second one counts.
     */
    @Test
    fun `copy a file to the drive`() = session {
        copyIn("/Test%20%C3%A4.txt", "hello")
        assertEquals("hello", directory.resolve("Test ä.txt").readText())
        // The attributes that Windows has stored are in the answers from now on.
        val file = propfind(207, "/", 1).multiStatus.properties("/Test%20%C3%A4.txt")
        assertEquals(4, file.keys.count { it.namespaceURI == "urn:schemas-microsoft-com:" })
        assertEquals("Mon, 26 Nov 2012 22:48:16 GMT", file[dav("getlastmodified")]?.textContent)
    }

    /**
     * Windows doesn't understand elements in the `DAV:` namespace without a prefix.
     *
     * An answer with `xmlns="DAV:"` means the same to any XML parser, but the drive would seem to be empty. Windows XP
     * can't read white space between elements either. The test looks at the text of the answers for this reason, for a
     * folder and for a file with a lock and with Microsoft's properties.
     */
    @Test
    fun `what Windows needs from the XML`() = session {
        copyIn("/a.txt", "hello")
        val token = lock("/a.txt")
        for (answer in listOf(propfind(207, "/", 1), propfind(207, "/a.txt"))) {
            assertContains(answer.text, "xmlns:D=\"DAV:\"")
            assertFalse(Regex("xmlns=[\"']DAV:").containsMatchIn(answer.text), answer.text)
            assertFalse(Regex(">\\s+<").containsMatchIn(answer.text), "Windows XP can't read white space")
            assertContains(answer["Content-Type"]!!, "xml")
        }
        expect(204, "UNLOCK /a.txt", "Lock-Token: <$token>")
    }

    /**
     * The headers here are a guess, because nobody seems to have published them. So this tries every way in which a
     * client can say whether to overwrite.
     *
     * A file is moved into a new folder, and the folder is renamed and deleted with everything in it. The new names are
     * free, so all three ways must have the same result.
     */
    @Test
    fun `rename, make a folder, and delete`() = session {
        for (overwrite in listOf(emptyArray(), arrayOf("Overwrite: F"), arrayOf("Overwrite: T"))) {
            copyIn("/a.txt", "hello")
            propfind(404, "/New%20folder")
            expect(201, "MKCOL /New%20folder", "Content-Length: 0")
            expect(201, "MOVE /a.txt", "Destination: $server/New%20folder/b.txt", "Content-Length: 0", *overwrite)
            assertEquals("hello", directory.resolve("New folder/b.txt").readText())
            expect(201, "MOVE /New%20folder", "Destination: $server/Data", "Content-Length: 0", *overwrite)
            assertEquals("hello", directory.resolve("Data/b.txt").readText())
            expect(204, "DELETE /Data")
            assertEquals(emptyList(), directory.listDirectoryEntries())
        }
    }

    /**
     * Windows XP leaves out the angle brackets, and is the only one that does.
     *
     * RFC 4918 section 10.5 requires them, and kdav does not make an exception for a system this old. The request gets
     * 400, and the lock must still be there: the second request, which is correct, removes it.
     */
    @Test
    fun `an UNLOCK without angle brackets`() = session {
        copyIn("/a.txt", "hello")
        val token = lock("/a.txt")
        expect(400, "UNLOCK /a.txt", "Lock-Token: $token")
        expect(204, "UNLOCK /a.txt", "Lock-Token: <$token>")
    }
}
