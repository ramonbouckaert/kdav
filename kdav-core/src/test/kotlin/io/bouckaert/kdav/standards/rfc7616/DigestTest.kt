package io.bouckaert.kdav.standards.rfc7616

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.DigestClient
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.hostHeader
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.webDav
import io.bouckaert.kdav.webDavTest
import io.bouckaert.kdav.withTestDirectory
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import org.slf4j.Logger
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val PASSWORD = "s\u00e9cret"

/**
 * Digest, the way to log in that also works without TLS (RFC 7616). The server sends a nonce, a value that it uses only
 * once, and the client answers with a hash of that, the password and the request. So nobody on the way learns the
 * password, and nobody can use the answer for something else.
 *
 * The client in these tests is [DigestClient], which was written from the RFC and has nothing in common with kdav.
 */
class DigestTest {
    private var now = Instant.now()
    private val alice = Account(User("alice"), PasswordHash.of("alice", PASSWORD))
    private val digest = DigestClient("alice", PASSWORD)

    /** A server on which only `alice` can log in. [now] is the time there. */
    private fun test(test: suspend WebDavTestScope.() -> Unit) =
        webDavTest(authentication = Authentication(listOf(alice), clock = { now }), test = test)

    private suspend fun WebDavTestScope.request(
        authorization: String?,
        method: String = "PROPFIND",
        path: String = "/",
    ) = send(method, path) { if (authorization != null) headers["Authorization"] = authorization }

    /** What the server offers to somebody who has not logged in. */
    private suspend fun WebDavTestScope.challenge(): Map<String, String> = digest.challenge(request(null))

    private val HttpResponse.offers: List<String> get() = headers.getAll("WWW-Authenticate").orEmpty()

    /**
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.7):
     *
     * > If the server responds with multiple challenges, then each one of these challenges MUST use a different digest
     * > algorithm. The server MUST add these challenges to the response in order of preference, starting with the most
     * > preferred algorithm, followed by the less preferred algorithm.
     *
     * SHA-256 is the one that every implementation needs to have. MD5 is weak and only there for old clients, so it has
     * to come last: a client uses the first that it knows. Both must work.
     */
    @Test
    fun `3_7 SHA-256 is offered before MD5`() = test {
        val refusal = request(null)
        assertEquals(401, refusal.status.value)
        val algorithms = refusal.offers.map { it.substringAfter("algorithm=").substringBefore(',') }
        assertEquals(listOf("SHA-256", "MD5"), algorithms)
        for (algorithm in algorithms) {
            val digest = DigestClient("alice", PASSWORD, algorithm)
            val authorization = digest.authorization(digest.challenge(refusal), "PROPFIND", "/")
            assertEquals(207, request(authorization).status.value, algorithm)
        }
    }

    /**
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.7):
     *
     * > This specification defines the following algorithms: ... SHA2-512/256 (as a backup algorithm)
     */
    @Ignore(
        "kdav does not have this algorithm. It is meant for the day when SHA-256 is broken. Until then it would only " +
            "be a third hash that has to be made and stored for every password, while hardly any client knows it.",
    )
    @Test
    fun `3_7 SHA-512-256 is offered`() = test {
        assertTrue(request(null).offers.any { "algorithm=SHA-512-256" in it })
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3):
     *
     * > For historical reasons, a sender MUST only generate the quoted string syntax values for the following
     * > parameters: realm, domain, nonce, opaque, and qop.
     *
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3):
     *
     * > For historical reasons, a sender MUST NOT generate the quoted string syntax values for the following
     * > parameters: stale and algorithm.
     *
     * Some clients understand only this one way. The second answer is for a nonce that is too old, because only then
     * there is a `stale`.
     */
    @Test
    fun `3_3 only some parameters are in quotes`() = test {
        val authorization = digest.authorization(challenge(), "PROPFIND", "/")
        now += Duration.ofDays(1)
        for (offer in request(null).offers + request(authorization).offers) {
            for (name in listOf("realm", "nonce", "qop")) assertContains(offer, Regex(" $name=\"[^\"]+\""))
            assertContains(offer, Regex(" algorithm=[\\w-]+"))
            assertFalse(Regex("(stale|algorithm)=\"").containsMatchIn(offer), offer)
        }
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3):
     *
     * > This string should contain at least the name of the host performing the authentication
     *
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc7616.html#section-5.2):
     *
     * > In particular, a realm string SHOULD include the name of the host doing the authentication.
     *
     * The realm is the name that a client shows when it asks for the password.
     */
    @Ignore(
        "The realm is always \"kdav\". It is a part of what is hashed, and the configuration has only the hashes of " +
            "the passwords. So it has to be known when a password is set, and must never change after that. The name " +
            "of the host does change, and one server can have several, which would each need their own hash. What " +
            "this is for is that a hash stolen from one server does not work on another. Therefore nobody should use " +
            "the same password for two of them, which is good advice anyway.",
    )
    @Test
    fun `3_3 the realm has the name of the host`() = test {
        assertContains(challenge().getValue("realm"), "localhost")
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3):
     *
     * > A server-specified string which should be uniquely generated each time a 401 response is made.
     */
    @Test
    fun `3_3 every challenge has another nonce`() = test {
        val nonces = List(10) { challenge().getValue("nonce") }
        assertEquals(nonces.distinct(), nonces)
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3):
     *
     * > If stale is true, the client may wish to simply retry the request with a new encrypted response, without
     * > re-prompting the user for a new username and password. The server SHOULD only set stale to true if it receives
     * > a request for which the nonce is invalid.
     *
     * The login works at first, and with the same nonce no longer a day later. The answer has to say that only the
     * nonce was wrong. Then the client uses the new one, and nobody has to type the password again. But if it is the
     * password that is wrong, there must be no `stale`, or the client would try it forever.
     */
    @Test
    fun `3_3 a client gets a new nonce without asking for the password`() = test {
        val challenge = challenge()
        assertEquals(207, request(digest.authorization(challenge, "PROPFIND", "/")).status.value)
        now += Duration.ofDays(1)
        val expired = request(digest.authorization(challenge, "PROPFIND", "/", count = 2))
        assertEquals(401, expired.status.value)
        assertTrue(expired.offers.all { "stale=true" in it })
        val next = digest.challenge(expired)
        assertNotEquals(challenge["nonce"], next["nonce"])
        assertEquals(207, request(digest.authorization(next, "PROPFIND", "/")).status.value)

        val wrong = request(DigestClient("alice", "wrong").authorization(next, "PROPFIND", "/", count = 2))
        assertEquals(401, wrong.status.value)
        assertTrue(wrong.offers.none { "stale" in it })
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4):
     *
     * > if the same nc value is seen twice, then the request is a replay.
     *
     * Somebody who has recorded a request could send it again, for example to delete a file that was made a second
     * time. The number of the request makes each of them different, and is part of the hash. Requests on several
     * connections can arrive in any order, so 2 must still work after 3.
     */
    @Test
    fun `3_4 a request cannot be repeated`() = test {
        val challenge = challenge()
        for (count in listOf(1, 3, 2)) {
            val authorization = digest.authorization(challenge, "PROPFIND", "/", count)
            assertEquals(207, request(authorization).status.value, "$count")
            assertEquals(401, request(authorization).status.value, "$count again")
        }
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4):
     *
     * > Sending both username and username\* in the same header option MUST be treated as an error.
     *
     * The names could be different, and then two parts of a server could take the request for that of two users. Here
     * both are the same, so there is no other reason to refuse it.
     */
    @Test
    fun `3_4 two names are an error`() = test {
        val challenge = challenge()
        val twice = digest.authorization(challenge, "PROPFIND", "/", changes = mapOf("username*" to "UTF-8''alice"))
        assertEquals(401, request(twice).status.value)
        assertEquals(207, request(digest.authorization(challenge, "PROPFIND", "/")).status.value)
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4):
     *
     * > If a parameter or its value is improper, or required parameters are missing, the proper response is a 4xx error
     * > code.
     *
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4):
     *
     * > Its value MUST be one of the alternatives the server indicated it supports in the WWW-Authenticate header
     * > field.
     *
     * The last is about `qop`. A client that leaves it out follows an older RFC, in which requests have no number and
     * can be repeated. All of these have the right password. In the end, a correct request must work with the same
     * nonce, so none of the others has used it up.
     */
    @Test
    fun `3_4 a parameter that is wrong or missing is an error`() = test {
        val challenge = challenge()
        val required = listOf("username", "realm", "nonce", "uri", "response", "qop", "nc", "cnonce")
        val improper = mapOf(
            "realm" to "\"other\"", "nonce" to "\"\"", "qop" to "auth-int", "algorithm" to "SHA-512-256",
            "nc" to "1", "nc" to "0000000g",
        )
        for ((name, value) in required.map { it to null } + improper.toList()) {
            val authorization = digest.authorization(challenge, "PROPFIND", "/", changes = mapOf(name to value))
            assertEquals(401, request(authorization).status.value, "$name=$value")
        }
        assertEquals(207, request(digest.authorization(challenge, "PROPFIND", "/")).status.value)
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4):
     *
     * > If the response is invalid, then a login failure SHOULD be logged, since repeated login failures from a single
     * > client may indicate an attacker attempting to guess passwords. The server implementation SHOULD be careful with
     * > the information being logged so that it won't put a cleartext password (e.g., entered into the username field)
     * > into the log.
     *
     * Somebody types the password where the name should be. The log must say that a login has failed, and from where,
     * but not with which name. A request without a login is no failure: most clients begin with one.
     */
    @Test
    fun `3_4 a failed login is logged without the name`() {
        val messages = mutableListOf<String>()
        val log = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Logger::class.java)) { _, method, arguments ->
            if (method.name == "warn") messages += arguments.joinToString()
            if (method.returnType == Boolean::class.java) false else null
        } as Logger
        withTestDirectory { directory ->
            testApplication {
                environment { this.log = log }
                routing { webDav(testStore(directory), Authentication(listOf(alice))) }
                val client = createClient { install(hostHeader) }
                val challenge = digest.challenge(client.get("/"))
                assertEquals(emptyList(), messages)
                val mistaken = DigestClient("my-password", "").authorization(challenge, "GET", "/")
                assertEquals(401, client.get("/") { header("Authorization", mistaken) }.status.value)
            }
        }
        assertContains(messages.single(), "Failed login from")
        assertFalse("my-password" in messages.single(), messages.single())
    }

    /**
     * [Section 3.4.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4.4):
     *
     * > To protect the transport of the username from the client to the server, the server SHOULD set the userhash
     * > parameter with the value of "true" in the WWW-Authentication header field.
     *
     * With this, clients send a hash of the name instead of the name.
     */
    @Ignore(
        "kdav does not offer this, so clients send the name as it is. The hash is always the same, so it can still " +
            "be seen which requests come from the same user, and who guesses a name can check it. What else is in " +
            "the requests, like the paths of files, says more about a user than the name, and needs TLS to stay " +
            "private. TLS hides the name too. Hardly any client knows this parameter.",
    )
    @Test
    fun `3_4_4 the name can be hashed`() = test {
        assertContains(request(null).offers.first(), "userhash=true")
    }

    /**
     * [Section 3.4.6](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4.6):
     *
     * > The authenticating server MUST assure that the resource designated by the "uri" parameter is the same as the
     * > resource specified in the Request-Line; if they are not, the server SHOULD return a 400 Bad Request error.
     *
     * [Section 3.4.6](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4.6):
     *
     * > This MAY be "\*", an "absolute-URI", or an "absolute-path"
     *
     * Otherwise somebody on the way could use the login for another file. The query counts too, but not whether the
     * client gives the whole URL or only the path.
     */
    @Test
    fun `3_4_6 a login is only for the URL that it was made for`() = test {
        val challenge = challenge()
        val whole = digest.authorization(challenge, "OPTIONS", "http://localhost/a?b=c")
        assertEquals(400, request(whole, "OPTIONS", "/b?b=c").status.value)
        assertEquals(400, request(whole, "OPTIONS", "/a?b=d").status.value)
        assertEquals(400, request(whole, "OPTIONS", "/a").status.value)
        assertEquals(200, request(whole, "OPTIONS", "/a?b=c").status.value)
        val path = digest.authorization(challenge, "OPTIONS", "/a?b=c", count = 2)
        assertEquals(200, request(path, "OPTIONS", "/a?b=c").status.value)
    }

    /**
     * [Section 3.4.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4.3):
     *
     * > A2 = Method ":" request-uri
     *
     * The method is part of the hash too. So a login for reading a file cannot be used to delete it.
     */
    @Test
    fun `3_4_3 a login is only for the method that it was made for`() = test {
        val challenge = challenge()
        directory.resolve("a").toFile().writeText("x")
        assertEquals(401, request(digest.authorization(challenge, "GET", "/a"), "DELETE", "/a").status.value)
        assertEquals(200, request(digest.authorization(challenge, "GET", "/a"), "GET", "/a").status.value)
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3):
     *
     * > the value "auth-int" indicates authentication with integrity protection.
     *
     * With this, the content of the request is part of the hash, so nobody on the way can change it.
     */
    @Ignore(
        "kdav offers only \"auth\". For this, the hash of the content comes before the content, so a client has to " +
            "read a file twice to upload it, and the server knows only at the end of it whether the user has logged " +
            "in. Only the content is protected, but neither the other headers nor what the server answers. Whoever " +
            "needs any of this uses TLS, which protects all of it. Hardly any client supports this option.",
    )
    @Test
    fun `3_3 the content can be protected`() = test {
        assertContains(request(null).offers.first(), Regex("qop=\"[^\"]*auth-int"))
    }

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.5):
     *
     * > The Digest Authentication scheme MAY add the Authentication-Info header field in the confirmation request
     *
     * It can have a new nonce for the next request, and a hash which shows that the server knows the password as well.
     */
    @Ignore(
        "kdav does not send this header. It does not need it for a new nonce: requests have numbers, so one nonce is " +
            "good for many of them, and when it is too old, the client gets another with stale=true. That the server " +
            "knows the password would be worth something only if clients insisted on it. They do not, because the " +
            "header is optional.",
    )
    @Test
    fun `3_5 the server shows that it knows the password`() = test {
        val response = request(digest.authorization(challenge(), "PROPFIND", "/"))
        assertContains(response.headers["Authentication-Info"].orEmpty(), "rspauth=")
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc7616.html#section-4):
     *
     * > In challenges, servers SHOULD use the "charset" authentication parameter (case-insensitive) to express the
     * > character encoding they expect the user agent to use when generating A1
     *
     * [Section 4](https://www.rfc-editor.org/rfc/rfc7616.html#section-4):
     *
     * > It indicates that the server expects the username and password to be converted to Unicode Normalization Form C
     *
     * The password has an `é`, which can also be written as an `e` with an accent after it. Some keyboards produce
     * that. The administrator has typed it like this here. The client sends the short form, and must still be let in.
     */
    @Test
    fun `4 a password with accents works however it was typed`() {
        val typed = Account(User("alice"), PasswordHash.of("alice", "se\u0301cret"))
        webDavTest(authentication = Authentication(listOf(typed))) {
            val refusal = request(null)
            for (offer in refusal.offers) assertContains(offer, Regex("charset=\"?UTF-8", RegexOption.IGNORE_CASE))
            val authorization = digest.authorization(digest.challenge(refusal), "PROPFIND", "/")
            assertEquals(207, request(authorization).status.value)
        }
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc7616.html#section-4):
     *
     * > For the username, recipients MUST support all characters defined in the "UsernameCasePreserved" profile defined
     * > in Section 3.3 of \[RFC7613\], with the exception of the colon (":") character.
     *
     * These are nearly all letters and digits of any language.
     */
    @Ignore(
        "Names of accounts can only have the letters, digits and signs of ASCII that Linux allows for its users and " +
            "that e-mail addresses usually have. The administrator chooses them and gets an error for any other. In " +
            "headers, clients encode other letters in different ways or not at all, so such a name would work with " +
            "some of them and not with others. Passwords have no such limit, because only their hash is sent.",
    )
    @Test
    fun `4 a name can have any letters`() {
        val name = "J\u00e4s\u00f8n"
        val account = Account(User(name), PasswordHash.of(name, PASSWORD))
        webDavTest(authentication = Authentication(listOf(account))) {
            val digest = DigestClient(name, PASSWORD)
            val changes = mapOf("username" to null, "username*" to "UTF-8''J%C3%A4s%C3%B8n")
            val authorization = digest.authorization(digest.challenge(request(null)), "PROPFIND", "/", 1, changes)
            assertEquals(207, request(authorization).status.value)
        }
    }
}
