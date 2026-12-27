package io.bouckaert.kdav.fuse.standards.rfc7240

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The `Prefer` header (RFC 7240). What it means for WebDAV is in the tests of RFC 8144. */
class PreferTest {
    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > Prefer is similar in nature to the Expect header field defined by Section 6.1.2 of \[RFC7231\] with the
     * > exception that servers are allowed to ignore stated preferences.
     *
     * This server has never heard of it. It lists the properties that do not exist, and answers a PROPPATCH with a
     * multistatus. The client has to understand both like the short answers.
     */
    @Test
    fun `2 a server can ignore what the client would like`() {
        fun propstat(properties: String, status: String) =
            "<propstat><prop>$properties</prop><status>HTTP/1.1 $status</status></propstat>"
        FakeServer.answering {
            val answer = if (it.method == "PROPPATCH") propstat("<lastmodified/>", "200 OK")
            else propstat("<resourcetype/><getcontentlength>5</getcontentlength>", "200 OK") +
                propstat("<reftarget/><getetag/><executable xmlns=\"http://apache.org/dav/props/\"/>", "404 Not Found")
            FakeServer.multiStatus("<response><href>/a</href>$answer</response>")
        }.use {
            val client = WebDavClient(it.url)
            val attributes = client.find("/a")
            assertEquals(5, attributes.size)
            assertNull(attributes.target)
            assertNull(attributes.etag)
            client.setModified("/a", Instant.EPOCH)
            for (request in it.requests) assertEquals("return=minimal", request["Prefer"])
        }
    }
}
