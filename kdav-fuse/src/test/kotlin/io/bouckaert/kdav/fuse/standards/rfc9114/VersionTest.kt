package io.bouckaert.kdav.fuse.standards.rfc9114

import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.withHttpsServer
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.request.httpVersion
import io.ktor.utils.io.ExperimentalKtorApi
import java.io.IOException
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** When HTTP/3 is used (RFC 9114 section 3.1). What happens on such a connection is up to Java. */
@OptIn(ExperimentalKtorApi::class)
class VersionTest {
    /** The versions with which requests arrive at a server that has a certificate for the host [name]. */
    private fun versions(
        name: String = "localhost",
        engine: NettyApplicationEngine.Configuration.() -> Unit,
        action: (WebDavClient) -> Unit,
    ): Set<String> {
        val versions = CopyOnWriteArrayList<String>()
        withHttpsServer(name, onCall = { versions += it.request.httpVersion }, engine = engine) {
            val login = Login("alice", "secret", isSecure = true)
            WebDavClient(URI("https://localhost:${it.port}"), login).use(action)
        }
        return versions.toSet()
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc9114.html#section-3.1):
     *
     * > Connectivity problems (e.g., blocking UDP) can result in a failure to establish a QUIC connection; clients
     * > SHOULD attempt to use TCP-based versions of HTTP in this case.
     *
     * For the client, a server without HTTP/3 is the same as a network that lets no UDP through: it never gets an
     * answer there. The user must not have to know that, and not have to wait.
     */
    @Test
    fun `3_1 without HTTP 3 the client uses what there is`() {
        assertEquals(setOf("HTTP/2"), versions(engine = {}) { it.find("/") })
        assertEquals(setOf("HTTP/1.1"), versions(engine = { enableHttp2 = false }) { it.find("/") })
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc9114.html#section-3.1):
     *
     * > If the certificate cannot be verified with respect to the URI's origin server, the client MUST NOT consider the
     * > server authoritative for that origin.
     *
     * This server has HTTP/3 and HTTP/2, but the certificate of another host. No request may arrive in any version.
     */
    @Test
    fun `3_1 the certificate counts with HTTP 3 too`() = assertEquals(
        emptySet(),
        versions(name = "example.com", engine = { enableHttp3() }) { assertFailsWith<IOException> { it.find("/") } },
    )
}
