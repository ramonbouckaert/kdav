package io.bouckaert.kdav.fuse.standards.rfc8144

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.time.Instant
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Shorter answers with `Prefer` (RFC 8144). That a server can also ignore it is in the test of RFC 7240. */
class PreferTest {
    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.1):
     *
     * > If the omission of such a DAV:propstat element would result in a DAV:response XML element containing zero
     * > DAV:propstat elements, the server MUST substitute one of the following in its place: o a DAV:propstat element
     * > consisting of an empty DAV:prop element and a DAV:status element of value 200 (OK) \[RFC7231\] o a DAV:status
     * > element of value 200 (OK)
     *
     * So the client has to ask for this, and to understand both. They mean that the file exists, but has none of the
     * properties. If it is in a folder, it must not be missing there.
     */
    @Test
    fun `2_1 a file without any of the properties exists`() {
        for (substitute in listOf(
            "<propstat><prop/><status>HTTP/1.1 200 OK</status></propstat>", "<status>HTTP/1.1 200 OK</status>",
        )) {
            FakeServer.always(FakeServer.multiStatus("<response><href>/a</href>$substitute</response>")).use {
                val client = WebDavClient(it.url)
                assertTrue(client.find("/a").isFile)
                assertEquals(listOf("a"), buildList { client.list("/") { name, _ -> add(name) } })
                for (request in it.requests) assertEquals("return=minimal", request["Prefer"])
            }
        }
    }

    /**
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc8144.html#section-2.2):
     *
     * > When a PROPPATCH \[RFC4918\] request contains a Prefer header field with a preference of "return=minimal", and
     * > all instructions are processed successfully, the server SHOULD return one of the following responses rather
     * > than a 207 (Multi-Status) response: o 204 (No Content) \[RFC7231\] o 200 (OK) \[RFC7231\] (preferably with a
     * > zero-length message body)
     *
     * Both are a success, also if the 200 has a body, which does not have to be XML.
     */
    @Test
    fun `2_2 a change of properties can have an empty answer`() {
        val withBody = "HTTP/1.1 200 OK\nContent-Length: 4\n\ndone"
        for (answer in listOf(FakeServer.empty(204), FakeServer.empty(200), withBody)) {
            FakeServer.always(answer).use {
                WebDavClient(it.url).setModified("/a", Instant.EPOCH)
                assertEquals("return=minimal", it.requests.single()["Prefer"])
            }
        }
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc8144.html#section-4):
     *
     * > The "depth-noroot" preference indicates that the client wishes for the server to exclude the target (root)
     * > resource from processing by the HTTP method and only apply the HTTP method to the target resource's subordinate
     * > resources.
     *
     * When the client asks what is in a folder, it does not need the folder itself.
     */
    @Ignore(
        "This is optional, and would save one entry in each list, which is about 200 bytes. As a server can ignore " +
            "it, kdav-fuse would have to be able to leave out the folder itself nevertheless. So it would only be " +
            "one more header to send, and nothing would become simpler.",
    )
    @Test
    fun `4 a list does not have the folder itself`() = FakeServer.agreeing().use {
        WebDavClient(it.url).list("/a") { _, _ -> }
        assertContains(it.requests.single().all("Prefer").joinToString(), "depth-noroot")
    }
}
