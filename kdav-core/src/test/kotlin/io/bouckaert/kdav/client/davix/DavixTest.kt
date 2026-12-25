package io.bouckaert.kdav.client.davix

import io.bouckaert.kdav.client.clientTest
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** davix, which scientific computing centres use to move files. Recorded from davix 0.8.10 in December 2026. */
class DavixTest {
    @Test
    fun `a session`() = clientTest("User-Agent: libdavix/0.8.10 neon/0.0.29", "Keep-Alive: ", "TE: trailers") {
        expect(201, "MKCOL /d")
        expect(201, "PUT /d/a.txt", "Expect: 100-continue", body = "hello\n")
        assertEquals("hello\n", directory.resolve("d/a.txt").readText())

        // A property in a request should be empty, but resourcetype isn't. There is no Content-Type either.
        val members = expect(
            207, "PROPFIND /d", "Depth: 1",
            body = "<?xml version=\"1.0\" encoding=\"utf-8\" ?><D:propfind xmlns:D=\"DAV:\" xmlns:L=\"LCGDM:\">" +
                "<D:prop><D:displayname/><D:getlastmodified/><D:creationdate/><D:getcontentlength/>" +
                "<D:quota-used-bytes/><D:resourcetype><D:collection/></D:resourcetype><L:mode/><D:owner></D:owner>" +
                "<D:group></D:group></D:prop></D:propfind>",
        ).multiStatus
        assertEquals(setOf("/d/", "/d/a.txt"), members.hrefs.toSet())
        assertEquals("6", members.value("/d/a.txt", "getcontentlength"))

        expect(207, "PROPFIND /d/a.txt", "Depth: 0")
        assertEquals("hello\n", expect(200, "GET /d/a.txt").text)
        expect(201, "MOVE /d/a.txt", "Destination: $server/d/b.txt")
        expect(204, "DELETE /d/b.txt")
        assertFalse(directory.resolve("d/b.txt").exists())
    }
}
