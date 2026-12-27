package io.bouckaert.kdav.fuse.standards.rfc9113

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.withHttpsServer
import io.ktor.server.request.httpVersion
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** When HTTP/2 is used (RFC 9113). What happens on such a connection is up to Java. */
class VersionTest {
    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc9113.html#section-3.1):
     *
     * > The "h2c" string was previously used as a token for use in the HTTP Upgrade mechanism's Upgrade header field
     * > (Section 7.8 of \[HTTP\]). This usage was never widely deployed and is deprecated by this document. The same
     * > applies to the HTTP2-Settings header field, which was used with the upgrade to "h2c".
     *
     * Java does this by default if there is no HTTPS. The client must simply use HTTP/1.1 then.
     */
    @Test
    fun `3_1 the client does not ask for an upgrade`() = FakeServer.agreeing().use {
        WebDavClient(it.url).find("/")
        val request = it.requests.single()
        assertEquals("PROPFIND / HTTP/1.1", request.head.lines().first())
        for (name in listOf("Upgrade", "HTTP2-Settings", "Connection")) assertNull(request[name], name)
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc9113.html#section-3.2):
     *
     * > A client that makes a request to an "https" URI uses TLS \[TLS13\] with the ALPN extension \[TLS-ALPN\].
     *
     * By this, both sides agree on HTTP/2 before the first request. One server has it, and the other only HTTP/1.1.
     */
    @Test
    fun `3_2 HTTP 2 is used with HTTPS if the server has it`() {
        for ((hasHttp2, version) in listOf(true to "HTTP/2", false to "HTTP/1.1")) {
            val versions = CopyOnWriteArrayList<String>()
            withHttpsServer(onCall = { versions += it.request.httpVersion }, engine = { enableHttp2 = hasHttp2 }) {
                // Without a login, the server refuses this, but by then it has been sent.
                runCatching { WebDavClient(URI("https://localhost:${it.port}")).find("/") }
            }
            assertEquals(listOf(version), versions.toList())
        }
    }
}
