package io.bouckaert.kdav.fuse.standards.rfc7617

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Basic (RFC 7617), which sends the password as it is. The client uses it only with HTTPS, and if the server has
 * nothing better. That is in the tests of RFC 4918 and 7616. Here it believes that the connection is secure.
 */
class BasicTest {
    /** The `Authorization` headers of the requests that ask for [paths], from a server with this [challenge]. */
    private fun logins(user: String, password: String, challenge: String, vararg paths: String): List<String?> =
        FakeServer.answering {
            if (it["Authorization"] == null) FakeServer.empty(401, "WWW-Authenticate: $challenge")
            else FakeServer.found(it.target)
        }.use { server ->
            val client = WebDavClient(server.url, Login(user, password, isSecure = true))
            for (path in paths) client.find(path)
            server.requests.map { it["Authorization"] }
        }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2):
     *
     * > If the user agent wishes to send the user-id "Aladdin" and password "open sesame", it would use the following
     * > header field: Authorization: Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ==
     *
     * The first request goes without, because the client does not know yet what the server wants.
     */
    @Test
    fun `2 the header is that of the example`() = assertEquals(
        listOf(null, "Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ=="),
        logins("Aladdin", "open sesame", "Basic realm=\"WallyWorld\"", "/"),
    )

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2):
     *
     * > unknown parameters MUST be ignored by recipients ... Note that both scheme and parameter names are matched
     * > case-insensitively.
     *
     * There is an unknown one before the realm and one after it, and everything is in other letters than usual.
     */
    @Test
    fun `2 what is unknown in the challenge does not matter`() = assertEquals(
        listOf(null, "Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ=="),
        logins("Aladdin", "open sesame", "bASIC a=b, REALM=\"WallyWorld\", c=\"d, e\"", "/"),
    )

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2):
     *
     * > The user-id and password MUST NOT contain any control characters (see "CTL" in Appendix B.1 of \[RFC5234\]).
     * > Furthermore, a user-id containing a colon character is invalid, as the first colon in a user-pass string
     * > separates user-id and password from one another; text after the first colon is part of the password.
     *
     * For the server, `a:b` with the password `c` would be `a` with the password `b:c`. That can never be right, so the
     * client must not send it, and the program gets an error. A password can have a colon.
     */
    @Test
    fun `2 a name with a colon is not sent`() {
        for ((user, password) in listOf("a:b" to "c", "a\u0007" to "b", "a" to "b\n")) {
            FakeServer.always(FakeServer.empty(401, "WWW-Authenticate: Basic realm=\"a\"")).use {
                val client = WebDavClient(it.url, Login(user, password, isSecure = true))
                assertFails(Failure.AccessDenied) { client.find("/") }
                assertNull(it.requests.single()["Authorization"])
            }
        }
        assertEquals(listOf(null, "Basic YTpiOmM="), logins("a", "b:c", "Basic realm=\"a\"", "/"))
    }

    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc7617.html#section-2.1):
     *
     * > The user's name is "test", and the password is the string "123" followed by the Unicode character U+00A3 (POUND
     * > SIGN). ... Thus, the Authorization header field would be: Authorization: Basic dGVzdDoxMjPCow==
     *
     * The server asks for UTF-8 there. If it does not, the client uses the same, because nothing else is as likely.
     */
    @Test
    fun `2_1 other letters are in UTF-8`() {
        for (challenge in listOf("Basic realm=\"foo\", charset=\"UTF-8\"", "Basic realm=\"foo\"")) {
            assertEquals(listOf(null, "Basic dGVzdDoxMjPCow=="), logins("test", "123\u00A3", challenge, "/"))
        }
    }

    /**
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc7617.html#section-2.2):
     *
     * > A client MAY preemptively send the corresponding Authorization header field with requests for resources in that
     * > space without receipt of another challenge from the server.
     *
     * Otherwise it would have to send everything twice. Only the very first request may be refused.
     */
    @Test
    fun `2_2 the server has to ask only once`() {
        val login = "Basic QWxhZGRpbjpvcGVuIHNlc2FtZQ=="
        assertEquals(
            listOf(null, login, login, login),
            logins("Aladdin", "open sesame", "Basic realm=\"WallyWorld\"", "/", "/a", "/b/c"),
        )
    }
}
