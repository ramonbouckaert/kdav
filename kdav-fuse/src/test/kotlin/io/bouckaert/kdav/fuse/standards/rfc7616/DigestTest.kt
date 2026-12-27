package io.bouckaert.kdav.fuse.standards.rfc7616

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.Request
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Challenge
import io.bouckaert.kdav.fuse.client.DigestAlgorithm
import io.bouckaert.kdav.fuse.client.DigestLogin
import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Digest (RFC 7616), by which the client proves that it knows the password without sending it. */
class DigestTest {
    /** A server that takes any login, but wants one, and offers these [challenges]. */
    private fun server(vararg challenges: String) = FakeServer.answering {
        if (it["Authorization"] == null) FakeServer.empty(401, *challenges.map(::challenge).toTypedArray())
        else FakeServer.found(it.target)
    }

    private fun challenge(value: String) = "WWW-Authenticate: $value"

    private fun FakeServer.client(user: String = "alice", isSecure: Boolean = false) =
        WebDavClient(url, Login(user, "secret", isSecure))

    /** The `Authorization` header with which the client answers these [challenges], or null if it gives up. */
    private fun login(vararg challenges: String, user: String = "alice", isSecure: Boolean = false): String? =
        server(*challenges).use {
            runCatching { it.client(user, isSecure).find("/") }
            it.requests.last()["Authorization"]
        }

    /** The login of a request, by the names of its parameters. */
    private val Request.login get() = parse(assertNotNull(this["Authorization"]))

    private fun parse(header: String): Challenge = Challenge.parse(listOf(header)).single()

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3) about the algorithm:
     *
     * > If this is not present, it is assumed to be "MD5". If the algorithm is not understood, the challenge SHOULD be
     * > ignored (and a different one used, if there is more than one).
     *
     * If no challenge is left, the client must give up without having sent anything.
     */
    @Test
    fun `3_3 a challenge with an unknown algorithm is ignored`() {
        val unknown = "$DIGEST, algorithm=SHA3-512"
        assertEquals("MD5", parse(login(DIGEST)!!)["algorithm"])
        assertEquals("MD5", parse(login(unknown, DIGEST)!!)["algorithm"])
        assertEquals("SHA-256", parse(login(unknown, "$DIGEST, algorithm=sha-256")!!)["algorithm"])
        assertNull(login(unknown))
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3) about `qop`, and [section
     * 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4) about what the client says of it:
     *
     * > It is a quoted string of one or more tokens indicating the "quality of protection" values supported by the
     * > server. ... Unrecognized options MUST be ignored.
     *
     * > Its value MUST be one of the alternatives the server indicated it supports in the WWW-Authenticate header
     * > field.
     *
     * The client knows only `auth`. It must find that between others, and must not use it if it is not there.
     */
    @Test
    fun `3_3 only a protection that the server has is used`() {
        for (qop in listOf("auth", "auth-int,auth", "new, auth ,auth-int")) {
            assertEquals("auth", parse(login("Digest realm=\"a\", nonce=\"b\", qop=\"$qop\"")!!)["qop"], qop)
        }
        assertNull(login("Digest realm=\"a\", nonce=\"b\", qop=\"new, auth-int\""))
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3) about `opaque`:
     *
     * > A string of data, specified by the server, that SHOULD be returned by the client unchanged in the Authorization
     * > header field of subsequent requests with URIs in the same protection space.
     *
     * It has characters in it that have to be escaped, also in the answer.
     */
    @Test
    fun `3_3 the server gets back what only it understands`() = server("$DIGEST, opaque=\"a\\\"b\\\\c=, d\"").use {
        val client = it.client()
        client.find("/")
        client.find("/a")
        for (request in it.requests.drop(1)) {
            assertEquals("a\"b\\c=, d", request.login["opaque"])
            assertContains(request["Authorization"]!!, "opaque=\"a\\\"b\\\\c=, d\"")
        }
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.3) about `stale`:
     *
     * > If stale is true, the client may wish to simply retry the request with a new encrypted response, without
     * > re-prompting the user for a new username and password. ... If stale is false, or anything other than true, or
     * > the stale parameter is not present, the username and/or password are invalid, and new values MUST be obtained.
     *
     * The server refuses the first nonce. If it says that this is only because of its age, the program must not notice
     * anything. Otherwise the password is wrong, and to send it once more would only bring the user closer to being
     * locked out.
     */
    @Test
    fun `3_3 a login is only repeated if it was too old`() {
        fun server(stale: String) = FakeServer.answering {
            when (it["Authorization"]?.let(::parse)?.get("nonce")) {
                null -> FakeServer.empty(401, challenge(DIGEST))
                "b" -> FakeServer.empty(401, challenge("Digest realm=\"a\", nonce=\"new\", qop=\"auth\"$stale"))
                else -> FakeServer.found(it.target)
            }
        }
        for (stale in listOf(", stale=true", ", stale=TRUE")) {
            server(stale).use {
                it.client().find("/")
                assertEquals(listOf("b", "new"), it.requests.drop(1).map { sent -> sent.login["nonce"] })
            }
        }
        for (stale in listOf("", ", stale=false", ", stale=maybe")) {
            server(stale).use {
                assertFails(Failure.AccessDenied) { it.client().find("/") }
                assertEquals(2, it.requests.size, stale)
            }
        }
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4):
     *
     * > For historical reasons, a sender MUST only generate the quoted string syntax for the following parameters:
     * > username, realm, nonce, uri, response, cnonce, and opaque.
     *
     * > For historical reasons, a sender MUST NOT generate the quoted string syntax for the following parameters:
     * > algorithm, qop, and nc.
     */
    @Test
    fun `3_4 parameters are quoted as servers expect it`() {
        val header = login("$DIGEST, algorithm=\"SHA-256\", opaque=\"x\"")!!
        for (name in listOf("username", "realm", "nonce", "uri", "response", "cnonce", "opaque")) {
            assertContains(header, Regex("[ ,]$name=\"[^\"]+\""))
        }
        for (name in listOf("algorithm", "qop", "nc")) assertContains(header, Regex(" $name=[^\", ]+,"))
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4) about `nc`:
     *
     * > The nc value is the hexadecimal count of the number of requests (including the current request) that the client
     * > has sent with the nonce value in this request. For example, in the first request sent in response to a given
     * > nonce value, the client sends "nc=00000001".
     *
     * If a number were missing or came twice, the server could take that for somebody who repeats what they have heard.
     * It has eight digits, of which the letters show only after nine requests.
     */
    @Test
    fun `3_4 requests are counted`() = server(DIGEST).use {
        val client = it.client()
        repeat(17) { client.find("/") }
        assertEquals(
            (1..17).map { number -> "%08x".format(number) },
            it.requests.drop(1).map { request -> request.login["nc"] },
        )
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4) about `uri`:
     *
     * > The Effective Request URI (Section 5.5 of \[RFC7230\]) of the HTTP request; duplicated here because proxies are
     * > allowed to change the request target ("request-target", Section 3.1.1 of \[RFC7230\]) in transit.
     *
     * A server compares it with the one in the request, so both have to be the same to the last character, whatever is
     * in the name.
     */
    @Test
    fun `3_4 the login is for exactly this URL`() = server(DIGEST).use {
        val client = it.client()
        client.find("/a b/ü%\"")
        client.list("/x") { _, _ -> }
        for (request in it.requests.drop(1)) assertEquals(request.target, request.login["uri"])
        assertEquals("/a%20b/%C3%BC%25%22", it.requests[1].target)
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4) about `username*`:
     *
     * > If the userhash parameter value is set "false" and the username contains characters not allowed inside the ABNF
     * > quoted-string production, the user's name can be sent with this parameter, using the extended notation defined
     * > in \[RFC5987\].
     *
     * The name and how it is written are from the example in [section
     * 3.9.2](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.9.2):
     *
     * > username\*=UTF-8''J%C3%A4s%C3%B8n%20Doe
     *
     * A name with quotes in it can still have its usual place. There must never be both.
     */
    @Test
    fun `3_4 a name can have any letters`() {
        val special = login(DIGEST, user = "J\u00E4s\u00F8n Doe")!!
        assertContains(special, "username*=UTF-8''J%C3%A4s%C3%B8n%20Doe,")
        assertFalse("username=" in special)
        val quoted = login(DIGEST, user = "Jason \"J\" Doe")!!
        assertContains(quoted, "username=\"Jason \\\"J\\\" Doe\"")
        assertFalse("username*" in quoted)
    }

    /**
     * [Section 3.4.4](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.4.4):
     *
     * > If the client supports the userhash parameter, and the userhash parameter value in the WWW-Authentication
     * > header field is set to "true", then the client MUST calculate a hash of the username after any other hash
     * > calculation and include the userhash parameter with the value of "true" in the Authorization header field.
     */
    @Ignore(
        "This is optional, and kdav never asks for it. A server has to try the names of all its users to find out " +
            "whose hash it got. Whoever can listen would still see which files are used, and could try likely names " +
            "until one has the same hash. HTTPS hides all of that.",
    )
    @Test
    fun `3_4_4 the name is hashed if the server wants that`() {
        val login = parse(login("$DIGEST, algorithm=SHA-256, userhash=true")!!)
        assertEquals(DigestAlgorithm.Sha256.hash("alice:a"), login["username"])
        assertEquals("true", login["userhash"])
    }

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.5):
     *
     * > If the nextnonce field is present, the client SHOULD use it when constructing the Authorization header field
     * > for its next request. Failure of the client to do so MAY result in a request to re-authenticate from the server
     * > with the "stale=true".
     */
    @Ignore(
        "kdav never sends an Authentication-Info header. It keeps a nonce for some time and then answers with " +
            "stale=true, and kdav-fuse handles that. The RFC itself warns that a new nonce with each answer keeps a " +
            "client from sending several requests at once, which kdav-fuse does all the time: two of them could each " +
            "get another nonce, and nothing says which one is the next.",
    )
    @Test
    fun `3_5 the server can give out the next nonce`() = FakeServer.answering {
        if (it["Authorization"] == null) FakeServer.empty(401, challenge(DIGEST))
        else FakeServer.empty(204, "Authentication-Info: nextnonce=\"next\"")
    }.use {
        val client = it.client()
        client.delete("/a")
        client.delete("/b")
        assertEquals("next", it.requests.last().login["nonce"])
    }

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.5):
     *
     * > The optional response digest in the rspauth parameter supports mutual authentication -- the server proves that
     * > it knows the user's secret, and with qop=auth-int also provides limited integrity protection of the response.
     *
     * The server proves nothing here, and sends a digest that is wrong.
     */
    @Ignore(
        "This is optional, and kdav does not send it. Without HTTPS, whoever can change an answer could also leave " +
            "out the header, and because most servers do not have it, a client cannot insist on it. It would not say " +
            "anything about the content either. A certificate proves who the server is, and kdav-fuse checks that.",
    )
    @Test
    fun `3_5 the server has to know the password too`() = FakeServer.answering {
        if (it["Authorization"] == null) FakeServer.empty(401, challenge(DIGEST))
        else FakeServer.empty(204, "Authentication-Info: rspauth=\"${"0".repeat(32)}\", qop=auth")
    }.use {
        assertFails(Failure.InputOutput) { it.client().delete("/a") }
    }

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.6):
     *
     * > The authentication session lasts until the client receives another WWW-Authenticate challenge from any server
     * > in the protection space. A client SHOULD remember the username, password, nonce, nonce count, and opaque values
     * > associated with an authentication session to use to construct the Authorization header field in future requests
     * > within that protection space.
     *
     * Only the first request may be refused. After that, requests with other methods and for other files go on with the
     * same nonce, but never with the same answer.
     */
    @Test
    fun `3_6 the server has to ask only once`() = server(DIGEST).use {
        val client = it.client()
        client.find("/")
        client.find("/a")
        client.find("/b/c")
        assertNull(it.requests.first()["Authorization"])
        val logins = it.requests.drop(1).map { request -> request.login }
        assertEquals(listOf("b", "b", "b"), logins.map { login -> login["nonce"] })
        assertEquals(3, logins.map { login -> login["response"] }.toSet().size)
    }

    /**
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.7) and [section
     * 5.8](https://www.rfc-editor.org/rfc/rfc7616.html#section-5.8):
     *
     * > When the client receives the first challenge, it SHOULD use the first challenge it supports, unless a local
     * > policy dictates otherwise.
     *
     * > For this reason, the client SHOULD always use the strongest scheme that it understands from the choices
     * > offered.
     *
     * The policy of the client is the second one. A good server has the strongest one first, so that both mean the
     * same, but here they are in all orders. The connection is secure, so that Basic would be possible too.
     */
    @Test
    fun `3_7 and 5_8 the strongest login is used`() {
        val sha256 = "$DIGEST, algorithm=SHA-256"
        val basic = "Basic realm=\"a\""
        fun isUsed(algorithm: String, vararg challenges: String) {
            for (offer in listOf(challenges, challenges.reversedArray())) {
                assertEquals(algorithm, parse(login(*offer, isSecure = true)!!)["algorithm"])
            }
        }
        isUsed("SHA-256", sha256, DIGEST, basic)
        isUsed("SHA-256", DIGEST, sha256, basic)
        isUsed("MD5", DIGEST, basic)
    }

    /**
     * [Section 3.9.1](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.9.1), where the server offers both
     * algorithms, and the user is Mufasa with the password "Circle of Life":
     *
     * > response="8ca523f5e9506fed4657c9700eebdbec"
     *
     * > response="753927fa0e85d155564e2e272a28d1802ca10daf449 6794697cf8db5856cb6c1"
     *
     * The first one is for MD5 and the second one for SHA-256. All the other parameters have to be there too.
     */
    @Test
    fun `3_9_1 the answers are those of the example`() {
        val nonce = "7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v"
        val clientNonce = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ"
        val opaque = "FQhe/qaU925kfnzjCev0ciny7QMkPqMAFRtzCUYo5tdS"
        for ((algorithm, response) in listOf(
            DigestAlgorithm.Md5 to "8ca523f5e9506fed4657c9700eebdbec",
            DigestAlgorithm.Sha256 to "753927fa0e85d155564e2e272a28d1802ca10daf4496794697cf8db5856cb6c1",
        )) {
            val challenge = parse(
                "Digest realm=\"http-auth@example.org\", qop=\"auth, auth-int\", algorithm=${algorithm.label}, " +
                    "nonce=\"$nonce\", opaque=\"$opaque\"",
            )
            assertTrue(algorithm.isFor(challenge))
            val login = DigestLogin("Mufasa", "Circle of Life", algorithm, challenge, clientNonce)
            assertEquals(
                "Digest username=\"Mufasa\", realm=\"http-auth@example.org\", nonce=\"$nonce\", " +
                    "uri=\"/dir/index.html\", algorithm=${algorithm.label}, qop=auth, nc=00000001, " +
                    "cnonce=\"$clientNonce\", response=\"$response\", opaque=\"$opaque\"",
                login.authorize("GET", "/dir/index.html"),
            )
        }
    }

    /**
     * [Section 3.9.2](https://www.rfc-editor.org/rfc/rfc7616.html#section-3.9.2):
     *
     * > Both client and server know the userhash of the username, support the UTF-8 character encoding scheme, and use
     * > the SHA-512-256 algorithm.
     *
     * This server offers nothing else.
     */
    @Ignore(
        "No server has to offer SHA-512-256, and no client has to know it. kdav has SHA-256, which is as long and no " +
            "less safe for this, and MD5 for clients that know nothing better. A server that offers only this one " +
            "would keep out nearly every other client too.",
    )
    @Test
    fun `3_9_2 SHA-512-256 is supported`() =
        assertEquals("SHA-512-256", parse(login("$DIGEST, algorithm=SHA-512-256")!!)["algorithm"])

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc7616.html#section-4) about `charset`:
     *
     * > It indicates that the server expects the username and password to be converted to Unicode Normalization Form C
     * > ("NFC", see Section 3 of \[RFC5198\]) and to be encoded into octets using the UTF-8 character encoding scheme
     *
     * An `ä` can be one character, or an `a` and a sign for the two dots. That depends on the keyboard and the editor,
     * and nobody can see it. A real server has to take both for the same password, although it only knows a hash.
     */
    @Test
    fun `4 it does not matter how a letter was typed`() {
        val (short, long) = "p\u00E4ss\u00A3" to "pa\u0308ss\u00A3"
        assertNotEquals(short, long)
        TestServer(Authentication(listOf(Account(User("alice"), PasswordHash.of("alice", short))))).use {
            for (password in listOf(short, long)) {
                assertTrue(WebDavClient(it.url, Login("alice", password, isSecure = false)).find("/").isFolder)
            }
            val wrong = WebDavClient(it.url, Login("alice", "pass\u00A3", isSecure = false))
            assertFails(Failure.AccessDenied) { wrong.find("/") }
        }
    }

    private companion object {
        /** For MD5, as it says no algorithm. */
        const val DIGEST = "Digest realm=\"a\", nonce=\"b\", qop=\"auth\""
    }
}
