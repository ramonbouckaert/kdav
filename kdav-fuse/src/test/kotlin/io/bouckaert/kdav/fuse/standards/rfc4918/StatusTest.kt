package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import io.bouckaert.kdav.fuse.file.RemoteFiles
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the status codes of WebDAV mean for a program (RFC 4918 sections 11 and 13). */
class StatusTest {
    /**
     * [Section 11.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-11.3):
     *
     * > The 423 (Locked) status code means the source or destination resource of a method is locked.
     *
     * Linux has no such reason for files in general. "Device or resource busy" is what comes closest, because it goes
     * away when the other one is done.
     */
    @Test
    fun `11_3 a file that is locked is busy`() = FakeServer.always(FakeServer.empty(423)).use {
        val client = WebDavClient(it.url)
        assertFails(Failure.Busy) { client.write("/a", Place.At(0), ByteBuffer.allocate(1), null) }
        assertFails(Failure.Busy) { client.delete("/a") }
    }

    /**
     * [Section 11.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-11.5):
     *
     * > If the request that received this status code was the result of a user action, the request MUST NOT be repeated
     * > until it is requested by a separate user action.
     *
     * A program writes to a file, and the server has no room for it. The program has to hear that when it closes the
     * file at the latest, and the client must not try again by itself, although it would do so if the connection were
     * lost.
     */
    @Test
    fun `11_5 what does not fit is not sent again`() = TestServer().use {
        it.intercept = { request -> if (request == "PATCH /a") 507 else null }
        val files = RemoteFiles(it.client())
        val file = files.create("/a", isExecutable = false, isExclusive = true, isWritable = true)
        val requests = it.requestsOf {
            file.write(ByteBuffer.wrap("hello".toByteArray()), Place.At(0))
            assertFails(Failure.NoSpace) { files.close(file) }
            files.close()
        }
        assertEquals(listOf("PATCH /a"), requests)
    }

    /**
     * [Section 13](https://www.rfc-editor.org/rfc/rfc4918.html#section-13):
     *
     * > Although '207' is used as the overall response status code, the recipient needs to consult the contents of the
     * > multistatus response body for further information about the success or failure of the method execution. ...
     * > However, clients MUST be able to handle other status codes, using the generic rules defined in Section 10 of
     * > \[RFC2616\].
     *
     * The generic rules are that the first digit counts if the rest is unknown. So a request has worked only if each
     * status in the answer starts with a 2, whichever resource it is for and whether it is for a property or for all.
     */
    @Test
    fun `13 a request has only worked if all its parts have`() {
        fun whole(status: Int) = "<response><href>/b</href><status>HTTP/1.1 $status Text</status></response>"
        fun property(status: Int) = "<response><href>/a</href><propstat><prop><x/></prop>" +
            "<status>HTTP/1.1 $status Text</status></propstat></response>"
        fun answer(vararg responses: String, action: (WebDavClient) -> Unit) =
            FakeServer.always(FakeServer.multiStatus(*responses)).use { action(WebDavClient(it.url)) }
        for (success in listOf(200, 204, 299)) {
            answer(whole(success), property(success)) { it.delete("/a") }
            answer(whole(success), property(507)) { assertFails(Failure.NoSpace) { it.setExecutable("/a", true) } }
            answer(property(success), whole(403)) { assertFails(Failure.AccessDenied) { it.delete("/a") } }
        }
        for (failure in listOf(300, 399, 424, 471, 500, 599)) {
            answer(whole(failure)) { assertFails(Failure.InputOutput) { it.delete("/a") } }
        }
    }
}
