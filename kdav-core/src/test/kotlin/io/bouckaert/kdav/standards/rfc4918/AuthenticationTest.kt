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

class AuthenticationTest {
    private val users = listOf(
        Account(User("digest"), PasswordHash.of("digest", "x"), setOf(LoginMethod.Digest)),
        Account(User("basic"), PasswordHash.of("basic", "x"), setOf(LoginMethod.Basic)),
    )

    private suspend fun WebDavTestScope.schemes() =
        send("GET", "/").headers.getAll("WWW-Authenticate")!!.map { it.substringBefore(' ') }.toSet()

    private suspend fun WebDavTestScope.basic(user: String, password: String): Int {
        val credentials = Base64.getEncoder().encodeToString("$user:$password".toByteArray())
        return status("PROPFIND", "/", "Authorization" to "Basic $credentials")
    }

    @Test
    fun `20_1 Digest is supported`() = webDavTest(authentication = Authentication(users)) {
        val client = DigestClient("digest", "x")
        val refusal = send("PROPFIND", "/")
        assertEquals(401, refusal.status.value)
        val header = client.authorization(client.challenge(refusal), "PROPFIND", "/")
        assertEquals(207, status("PROPFIND", "/", "Authorization" to header))
    }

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
