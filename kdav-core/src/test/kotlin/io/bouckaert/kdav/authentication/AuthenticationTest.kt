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

/** What logging in has to withstand. RFC conformance is tested in `standards`. */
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

    /**
     * Some programs, like PhotoSync, give up if the first offer is not Basic, even if that is among the others. So a
     * user can say which program they use, and that is offered only what they can log in with.
     */
    @Test
    fun `a program is offered only what its users can log in with`() {
        fun account(name: String, method: LoginMethod, userAgent: String? = null, hasMd5: Boolean = true): Account {
            val hash = PasswordHash.of(name, "x")
            val password = if (hasMd5) hash else PasswordHash(hash.sha256, md5 = null)
            return Account(User(name), password, setOf(method), userAgent?.toRegex())
        }

        suspend fun WebDavTestScope.offers(userAgent: String, authorization: String? = null): List<String> {
            val response = send("PROPFIND", "/") {
                headers["User-Agent"] = userAgent
                if (authorization != null) headers["Authorization"] = authorization
            }
            assertEquals(401, response.status.value)
            return response.headers.getAll("WWW-Authenticate").orEmpty()
                .map { Regex("algorithm=([^,]+)").find(it)?.groupValues?.get(1) ?: it.substringBefore(' ') }
        }

        val all = listOf("SHA-256", "MD5", "Basic")
        val accounts = listOf(
            alice,
            account("bob", LoginMethod.Basic, "Photos?/.*"),
            account("carol", LoginMethod.Digest, "Photos/.*|Player", hasMd5 = false),
        )
        val bob = "Basic " + Base64.getEncoder().encodeToString("bob:x".toByteArray())
        webDavTest(authentication = Authentication(accounts, isSecure = true)) {
            assertEquals(listOf("Basic"), offers("Photo/1.0 (phone)"))
            assertEquals(listOf("Basic"), offers("Photo/1.0", "Basic !")) // also after a wrong password
            assertEquals(listOf("SHA-256"), offers("Player"))
            assertEquals(listOf("SHA-256", "Basic"), offers("Photos/2"), "It has two users")
            for (other in listOf("Firefox", "photo/1.0", "My Photo/1.0", "Player 2", "")) {
                assertEquals(all, offers(other), other)
            }
            assertEquals(listOf("Basic"), offers("Photo/" + "x".repeat(5000)))

            // It changes only the offers. Everybody can log in as before, with any program.
            for (program in listOf("Photo/1.0", "Player", "Firefox")) {
                val challenge = digest.challenge(request(null))
                val login = digest.authorization(challenge, "PROPFIND", "/")
                assertEquals(207, status("PROPFIND", "/", "User-Agent" to program, "Authorization" to login))
                assertEquals(207, status("PROPFIND", "/", "User-Agent" to program, "Authorization" to bob))
            }
            val alice = "Basic " + Base64.getEncoder().encodeToString("alice:s\u00e9cret".toByteArray())
            assertEquals(401, status("PROPFIND", "/", "User-Agent" to "Photo/1.0", "Authorization" to alice))
        }
        // Basic is not secure here, so there would be no offer at all.
        webDavTest(authentication = Authentication(accounts)) { assertEquals(all - "Basic", offers("Photo/1.0")) }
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
