package io.bouckaert.kdav.authentication

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.DigestClient
import io.bouckaert.kdav.LoginMethod
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** The details of Digest, from RFC 7616. */
class AuthenticationTest {
    private var now = Instant.now()
    private val alice = Account(User("alice"), PasswordHash.of("alice", "s\u00e9cret"))
    private val digest = DigestClient("alice", "s\u00e9cret")

    private fun test(vararg accounts: Account = arrayOf(alice), test: suspend WebDavTestScope.() -> Unit) =
        webDavTest(authentication = Authentication(accounts.toList(), clock = { now }), test = test)

    private suspend fun WebDavTestScope.request(
        authorization: String?,
        method: String = "PROPFIND",
        path: String = "/",
    ) = send(method, path) { if (authorization != null) headers["Authorization"] = authorization }

    private val HttpResponse.isStale: Boolean
        get() = headers.getAll("WWW-Authenticate").orEmpty().any { "stale=true" in it }

    @Test
    fun `either algorithm works, and SHA-256 is offered first`() = test {
        val refusal = request(null)
        assertEquals(401, refusal.status.value)
        val offers = refusal.headers.getAll("WWW-Authenticate")!!
        assertEquals(listOf("SHA-256", "MD5"), offers.map { it.substringAfter("algorithm=").substringBefore(',') })
        for (algorithm in listOf("SHA-256", "MD5")) {
            val digest = DigestClient("alice", "s\u00e9cret", algorithm)
            val header = digest.authorization(digest.challenge(refusal), "PROPFIND", "/")
            assertEquals(207, request(header).status.value, algorithm)
        }
    }

    @Test
    fun `an account without an MD5 hash refuses MD5`() {
        val hash = PasswordHash(PasswordHash.of("bob", "x").sha256, md5 = null)
        test(alice, Account(User("bob"), hash)) {
            val md5 = DigestClient("bob", "x", "MD5")
            assertEquals(401, request(md5.authorization(md5.challenge(request(null)), "PROPFIND", "/")).status.value)
        }
        test(Account(User("bob"), hash)) { assertEquals(1, request(null).headers.getAll("WWW-Authenticate")!!.size) }
    }

    @Test
    fun `a login that is wrong is refused`() = test {
        val challenge = digest.challenge(request(null))
        val headers = listOf(
            DigestClient("alice", "wrong").authorization(challenge, "PROPFIND", "/"),
            DigestClient("nobody", "s\u00e9cret").authorization(challenge, "PROPFIND", "/"),
            DigestClient("nobody", "").authorization(challenge, "PROPFIND", "/"),
            digest.authorization(challenge, "GET", "/"), // for another method
            digest.authorization(challenge, "PROPFIND", "/", changes = mapOf("nc" to "00000002")),
            digest.authorization(challenge, "PROPFIND", "/", changes = mapOf("algorithm" to "SHA-512-256")),
            digest.authorization(challenge, "PROPFIND", "/", changes = mapOf("realm" to "\"other\"")),
            "Digest", "Digest username=", "Digest username=\"alice", "Basic", "Basic !", "Bearer x", ",", "",
        )
        for (header in headers) {
            val response = request(header)
            assertEquals(401, response.status.value, header)
            assertEquals(false, response.isStale, header)
        }
        for (name in listOf("username", "realm", "nonce", "uri", "response", "qop", "nc", "cnonce")) {
            val header = digest.authorization(challenge, "PROPFIND", "/", changes = mapOf(name to null))
            assertEquals(401, request(header).status.value, "without $name")
        }
        // None of that used up the challenge.
        assertEquals(207, request(digest.authorization(challenge, "PROPFIND", "/")).status.value)
    }

    @Test
    fun `a login for another URL is a bad request`() = test {
        val challenge = digest.challenge(request(null))
        assertEquals(400, request(digest.authorization(challenge, "PROPFIND", "/other")).status.value)
        val absolute = digest.authorization(challenge, "OPTIONS", "http://localhost/a?b=c")
        assertEquals(400, request(absolute, "OPTIONS", "/a?b=d").status.value)
        assertEquals(200, request(absolute, "OPTIONS", "/a?b=c").status.value)
    }

    @Test
    fun `a request cannot be repeated`() = test {
        val challenge = digest.challenge(request(null))
        // Requests on several connections can arrive in any order.
        for (count in listOf(1, 3, 2, 65_535)) {
            val header = digest.authorization(challenge, "PROPFIND", "/", count)
            assertEquals(207, request(header).status.value, "$count")
            val repeated = request(header)
            assertEquals(401, repeated.status.value, "$count again")
            assertEquals(true, repeated.isStale)
        }
    }

    @Test
    fun `a client gets a new nonce without asking for the password again`() = test {
        val challenge = digest.challenge(request(null))
        assertEquals(true, request(digest.authorization(challenge, "PROPFIND", "/", 65_536)).isStale)
        assertEquals(207, request(digest.authorization(challenge, "PROPFIND", "/", 1)).status.value)
        now += Duration.ofMinutes(59)
        assertEquals(207, request(digest.authorization(challenge, "PROPFIND", "/", 2)).status.value)
        now += Duration.ofMinutes(1)
        val expired = request(digest.authorization(challenge, "PROPFIND", "/", 3))
        assertEquals(401, expired.status.value)
        assertEquals(true, expired.isStale)
        val next = digest.challenge(expired)
        assertNotEquals(challenge["nonce"], next["nonce"])
        assertEquals(207, request(digest.authorization(next, "PROPFIND", "/")).status.value)
    }

    @Test
    fun `a nonce must come from the server`() = test {
        val challenge = digest.challenge(request(null))
        val nonce = challenge.getValue("nonce")
        val altered = nonce.replaceFirstChar { if (it == 'A') 'B' else 'A' }
        for (forged in listOf("", "!", "AAAA", altered, nonce.dropLast(4))) {
            val response = request(digest.authorization(challenge + ("nonce" to forged), "PROPFIND", "/"))
            assertEquals(401, response.status.value, forged)
        }
    }

    @Test
    fun `nothing is served to someone who is not logged in`() = test {
        directory.resolve("a").toFile().writeText("secret")
        for (method in listOf("OPTIONS", "GET", "HEAD", "PUT", "POST", "DELETE", "MKCOL", "PROPFIND", "LOCK", "NOPE")) {
            val response = request(null, method, "/a")
            assertEquals(401, response.status.value, method)
            assertNull(response.headers["ETag"], method)
        }
        assertEquals("secret", directory.resolve("a").toFile().readText())
    }

    @Test
    fun `it does not matter how a password with accents was typed`() {
        assertEquals(alice.password.sha256, PasswordHash.of("alice", "se\u0301cret").sha256)
    }

    @Test
    fun `accounts must make sense`() {
        for (name in listOf("", "a:b", "a\"b", "a b", "\u00e9")) {
            assertFailsWith<IllegalArgumentException>(name) { Account(User(name), PasswordHash.of(name, "x")) }
        }
        assertFailsWith<IllegalArgumentException> { Authentication(listOf(alice, alice)) }
        assertFailsWith<IllegalArgumentException> { PasswordHash("password", null) }
    }

    @Test
    fun `Basic works only where nobody can overhear it`() {
        val basic = Account(User("bob"), PasswordHash.of("bob", "x:y"), setOf(LoginMethod.Basic))
        fun authorization(credentials: String) =
            "Basic " + Base64.getEncoder().encodeToString(credentials.toByteArray())

        suspend fun WebDavTestScope.offers() = request(null).headers.getAll("WWW-Authenticate").orEmpty()
        fun secureTest(vararg accounts: Account, test: suspend WebDavTestScope.() -> Unit) = webDavTest(
            authentication = Authentication(accounts.toList(), isSecure = true, clock = { now }),
            test = test,
        )
        secureTest(alice, basic) {
            assertEquals(1, offers().count { it.startsWith("Basic ") })
            assertEquals(207, request(authorization("bob:x:y")).status.value)
            val wrong = listOf("bob:x", "bob", "", "nobody:x:y", "alice:s\u00e9cret").map { authorization(it) }
            for (header in wrong + "Basic !") assertEquals(401, request(header).status.value, header)
        }
        secureTest(alice) { assertEquals(0, offers().count { it.startsWith("Basic ") }) }
        test(alice, basic) {
            assertEquals(0, offers().count { it.startsWith("Basic ") })
            assertEquals(401, request(authorization("bob:x:y")).status.value)
        }
    }

    @Test
    fun `the count of a request must be a number from 1`() = test {
        val challenge = digest.challenge(request(null))
        for (count in listOf("0000000g", "1", "\"\"")) {
            val header = digest.authorization(challenge, "PROPFIND", "/", changes = mapOf("nc" to count))
            assertEquals(401, request(header).status.value, count)
        }
        assertEquals(401, request(digest.authorization(challenge, "PROPFIND", "/", count = 0)).status.value)
    }

    @Test
    fun `an MD5 hash has 32 characters`() {
        assertFailsWith<IllegalArgumentException> { PasswordHash(alice.password.sha256, "secret") }
        assertEquals(null, PasswordHash(alice.password.sha256, null).md5)
    }
}
