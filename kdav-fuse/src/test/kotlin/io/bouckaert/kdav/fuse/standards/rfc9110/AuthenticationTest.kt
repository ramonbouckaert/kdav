package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Challenge
import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * How a server asks for a login (RFC 9110 section 11). The two ways to do that have RFCs of their own, 7616 and 7617.
 */
class AuthenticationTest {
    /**
     * [Section 11.6.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-11.6.1):
     *
     * > User agents are advised to take special care in parsing the field value, as it might contain more than one
     * > challenge, and each challenge can contain a comma-separated list of authentication parameters. Furthermore, the
     * > header field itself can occur multiple times. For instance: WWW-Authenticate: Basic realm="simple", Newauth
     * > realm="apps", type=1, title="Login to \"apps\""
     *
     * > This header field contains two challenges, one for the "Basic" scheme with a realm value of "simple" and
     * > another for the "Newauth" scheme with a realm value of "apps". It also contains two additional parameters,
     * > "type" and "title".
     */
    @Test
    fun `11_6_1 the example is understood`() {
        val header = "Basic realm=\"simple\", Newauth realm=\"apps\", type=1, title=\"Login to \\\"apps\\\"\""
        val (basic, new) = Challenge.parse(listOf(header))
        assertTrue(basic.isFor("Basic"))
        assertEquals("simple", basic["realm"])
        assertEquals(null, basic["type"])
        assertTrue(new.isFor("Newauth"))
        assertEquals("apps", new["realm"])
        assertEquals("1", new["type"])
        assertEquals("Login to \"apps\"", new["title"])
    }

    /**
     * [Section 11.6.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-11.6.1):
     *
     * > Furthermore, the header field itself can occur multiple times.
     *
     * The one that the client knows is found wherever it is. A scheme that is unknown can also have nothing but a name,
     * or a single long value.
     */
    @Test
    fun `11_6_1 the right challenge is found between others`() {
        val digest = "Digest realm=\"a, Basic b=\\\"c\", nonce=\"d\", qop=\"auth\""
        for (headers in listOf(
            listOf("Negotiate", digest), listOf("Negotiate, $digest"), listOf(digest, "Newauth abc=="),
            listOf("Newauth e=f, $digest, Negotiate"), listOf("Newauth abc==, $digest"),
        )) {
            FakeServer.answering {
                if (it["Authorization"] != null) FakeServer.found("/")
                else FakeServer.empty(401, *headers.map { header -> "WWW-Authenticate: $header" }.toTypedArray())
            }.use {
                WebDavClient(it.url, Login("alice", "secret", isSecure = false)).find("/")
                assertContains(it.requests.last()["Authorization"]!!, "realm=\"a, Basic b=\\\"c\", nonce=\"d\"")
            }
        }
    }

    /**
     * [Section 15.5.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.2):
     *
     * > If the request included authentication credentials, then the 401 response indicates that authorization has been
     * > refused for those credentials.
     *
     * To send the same again would not help, and some servers lock out whoever does that too often. So there is one
     * request without a login, one with it, and then an error. If there is nothing to log in with, one is enough.
     */
    @Test
    fun `15_5_2 a login that is refused is not sent again`() {
        for ((challenge, isSecure) in listOf(
            "Digest realm=\"a\", nonce=\"b\", qop=\"auth\"" to false, "Basic realm=\"a\"" to true,
        )) {
            FakeServer.always(FakeServer.empty(401, "WWW-Authenticate: $challenge")).use {
                val client = WebDavClient(it.url, Login("alice", "wrong", isSecure))
                assertFails(Failure.AccessDenied) { client.find("/") }
                assertEquals(2, it.requests.size)
                assertFails(Failure.AccessDenied) { WebDavClient(it.url).find("/") }
                assertEquals(3, it.requests.size)
            }
        }
    }
}
