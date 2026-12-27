package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import io.ktor.server.application.ApplicationCall
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which logins WebDAV allows (RFC 4918 section 20.1). How they work is in the tests of RFC 7616 and 7617, and what
 * counts for all of them in those of RFC 9110.
 */
class AuthenticationTest {
    /**
     * [Section 20.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-20.1):
     *
     * > Since Basic authentication for HTTP/1.1 performs essentially clear text transmission of a password, Basic
     * > authentication MUST NOT be used to authenticate a WebDAV client to a server unless the connection is secure.
     *
     * This server has no HTTPS and wants nothing but Basic. The client has to give up without having sent the password.
     */
    @Test
    fun `20_1 the password itself is not sent if others could read it`() =
        FakeServer.always(FakeServer.empty(401, "WWW-Authenticate: Basic realm=\"a\"")).use {
            assertFails(Failure.AccessDenied) {
                WebDavClient(it.url, Login("alice", "secret", isSecure = false)).find("/")
            }
            assertEquals(emptyList(), it.requests.single().all("Authorization"))
        }

    /**
     * [Section 20.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-20.1):
     *
     * > WebDAV applications MUST support the Digest authentication scheme \[RFC2617\].
     *
     * A real server without HTTPS takes only Digest, and lets the client in.
     */
    @Test
    fun `20_1 Digest is supported`() {
        val logins = mutableListOf<String>()
        val onCall = { call: ApplicationCall -> logins += listOfNotNull(call.request.headers["Authorization"]) }
        TestServer(TestServer.authentication(), onCall).use {
            assertTrue(WebDavClient(it.url, Login("alice", "secret", isSecure = false)).find("/").isFolder)
        }
        assertContains(logins.single(), Regex("^Digest "))
    }
}
