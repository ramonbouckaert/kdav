package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.DigestClient
import io.bouckaert.kdav.LoginMethod
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What RFC 4918 [section 20.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-20.1) asks of logging in. The server
 * in these tests has two accounts, each of which may use only one of the methods.
 *
 * Everything else about logging in follows the RFCs on HTTP authentication, and is tested with those: RFC 7616 for
 * Digest, and RFC 7617 for Basic.
 */
class AuthenticationTest {
    /** Two users with the password `x`. Each is named after the only method that it may log in with. */
    private val users = listOf(
        Account(User("digest"), PasswordHash.of("digest", "x"), setOf(LoginMethod.Digest)),
        Account(User("basic"), PasswordHash.of("basic", "x"), setOf(LoginMethod.Basic)),
    )

    /** The methods that the server offers to somebody who has not logged in. */
    private suspend fun WebDavTestScope.schemes() =
        send("GET", "/").headers.getAll("WWW-Authenticate")!!.map { it.substringBefore(' ') }.toSet()

    /** The status that a PROPFIND gets with Basic authentication. */
    private suspend fun WebDavTestScope.basic(user: String, password: String): Int {
        val credentials = Base64.getEncoder().encodeToString("$user:$password".toByteArray())
        return status("PROPFIND", "/", "Authorization" to "Basic $credentials")
    }

    /**
     * [Section 20.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-20.1):
     *
     * > WebDAV applications MUST support the Digest authentication scheme
     *
     * A request without a password gets 401 and a challenge. The test answers it as RFC 7616 describes, with a hash
     * made from the password and the challenge, and then the same request succeeds. The password itself is never sent,
     * so this is safe without TLS too.
     */
    @Test
    fun `20_1 Digest is supported`() = webDavTest(authentication = Authentication(users)) {
        val client = DigestClient("digest", "x")
        val refusal = send("PROPFIND", "/")
        assertEquals(401, refusal.status.value)
        val header = client.authorization(client.challenge(refusal), "PROPFIND", "/")
        assertEquals(207, status("PROPFIND", "/", "Authorization" to header))
    }

    /**
     * [Section 20.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-20.1):
     *
     * > Basic authentication MUST NOT be used to authenticate a WebDAV client to a server unless the connection is
     * > secure. Furthermore, a WebDAV server MUST NOT send a Basic authentication challenge in a WWW-Authenticate
     * > header unless the connection is secure.
     *
     * Basic sends the password as it is, so anybody on the way can read it. There are two requirements here, and the
     * first server is tested for both. It must not offer Basic, and must refuse it even with the right password.
     * Accepting it would encourage clients that send it without being asked.
     *
     * The second server is told that its connections are secure. It offers both methods, and Basic works. A wrong
     * password, an unknown user, and a user who may only use Digest all get the same 401, so the answer does not reveal
     * which of these it was.
     */
    @Test
    fun `20_1 Basic is not offered or used unless the connection is secure`() {
        webDavTest(authentication = Authentication(users)) {
            assertEquals(setOf("Digest"), schemes())
            assertEquals(401, basic("basic", "x"))
        }
        webDavTest(authentication = Authentication(users, isSecure = true)) {
            assertEquals(setOf("Digest", "Basic"), schemes())
            assertEquals(207, basic("basic", "x"))
            assertEquals(401, basic("basic", "wrong"))
            assertEquals(401, basic("nobody", "x"))
            assertEquals(401, basic("digest", "x")) // may only use Digest
        }
    }
}
