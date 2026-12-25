package io.bouckaert.kdav.standards.rfc5397

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.DigestClient
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.pretendUsersTest
import io.bouckaert.kdav.propfindAs
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.webDavTest
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The property that this RFC defines. */
private val NAME = davName("current-user-principal")
/** What a client puts into its PROPFIND to find out who it is logged in as. */
private const val REQUEST = "<prop><current-user-principal/></prop>"

/**
 * The property `DAV:current-user-principal` (RFC 5397). By it a client that has just logged in can find out which
 * principal it is, wherever on the server it starts. Clients for calendars and contacts use it for their setup.
 *
 * Principals themselves are defined by RFC 3744, and tested in `standards/rfc3744`.
 */
class CurrentUserPrincipalTest {
    /**
     * The only element in the property, for a [user], or for somebody who has not logged in.
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5397.html#section-3):
     *
     * > A single DAV:href or DAV:unauthenticated element.
     */
    private suspend fun WebDavTestScope.value(user: String?, path: String): Element =
        propfindAs(user, path, REQUEST).properties(path).getValue(NAME).childElements.single()

    /** The URL in the property for a [user]. The test fails if there is something else in it. */
    private suspend fun WebDavTestScope.href(user: String, path: String): String {
        val value = value(user, path)
        assertEquals(davName("href"), value.qName)
        return value.textContent
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5397.html#section-3):
     *
     * > The DAV:href element contains a URL to a principal resource corresponding to the currently authenticated user.
     * > That URL MUST be one of the URLs in the DAV:principal-URL or DAV:alternate-URI-set properties defined on the
     * > principal resource and MUST be an http(s) scheme URL.
     *
     * For two users, the test follows the URL and looks at what is there. It must be a principal, have the same URL in
     * its own `principal-URL`, and have the name of the user. The two users must not have the same one.
     *
     * All of this is done with the library at the root of the server and at `/dav`. The URL is an absolute path in both
     * cases, so it is on the same server, and has its scheme.
     */
    @Test
    fun `3 it is the URL of the user's own principal resource`() {
        for (mount in listOf("/", "/dav")) pretendUsersTest(mount) {
            val root = "$mount/".replace("//", "/")
            for (user in listOf("alice", "bob")) {
                val href = href(user, root)
                assertTrue(href.startsWith(root), "$href is not an http URL on this server")
                val principal = propfindAs(user, href, "<prop><resourcetype/><principal-URL/><displayname/></prop>")
                    .properties(href)
                assertEquals(davName("principal"), principal[davName("resourcetype")]!!.childElements.single().qName)
                assertEquals(href, principal[davName("principal-URL")]!!.childElements.single().textContent)
                assertEquals(user, principal[davName("displayname")]!!.textContent)
            }
            assertNotEquals(href("alice", root), href("bob", root))
        }
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5397.html#section-3):
     *
     * > When authentication has not been done or has failed, this property MUST contain the DAV:unauthenticated
     * > pseudo-principal.
     *
     * The property is there all the same and is not missing with a 404. So a client can tell that the server supports
     * it, and that it has to log in first.
     */
    @Test
    fun `3 it is unauthenticated for someone who has not logged in`() {
        pretendUsersTest { assertEquals(davName("unauthenticated"), value(null, "/").qName) }
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5397.html#section-3):
     *
     * > Indicates a URL for the currently authenticated user's principal resource on the server.
     *
     * The other tests only claim to be a user. This one goes through a real login with Digest: a request that is
     * refused, and the same one again with the answer to the challenge. The user must arrive at the property.
     */
    @Test
    fun `3 it identifies a user who logged in with a password`() {
        val account = Account(User("alice"), PasswordHash.of("alice", "x"))
        webDavTest(authentication = Authentication(listOf(account))) {
            val client = DigestClient("alice", "x")
            val challenge = client.challenge(send("PROPFIND", "/"))
            val response = send("PROPFIND", "/", "<propfind xmlns='DAV:'>$REQUEST</propfind>") {
                headers["Depth"] = "0"
                headers["Authorization"] = client.authorization(challenge, "PROPFIND", "/")
            }
            val value = multiStatus(response).properties("/").getValue(NAME).childElements.single()
            assertEquals(davName("href"), value.qName)
        }
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5397.html#section-3):
     *
     * > servers SHOULD be consistent and use the same principal resource URI for each authenticated principal.
     *
     * The property is requested twice on the root, on a collection, on a file, and on the principal itself. Clients
     * keep the URL and compare it, for example with the owner of a file.
     *
     * The last line has two names that log in as one Linux user, for two devices of the same person. kdav treats them
     * as one principal, so both get the same URL.
     */
    @Test
    fun `3 every resource and request gives the same URL`() = pretendUsersTest {
        send("MKCOL", "/c/")
        send("PUT", "/c/a", "x")
        val href = href("alice", "/")
        for (path in listOf("/", "/c/", "/c/a", href)) repeat(2) { assertEquals(href, href("alice", path), path) }
        // Two names for one principal.
        assertEquals(href, href("alice-phone", "/"))
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5397.html#section-3):
     *
     * > This property is computed on a per-request basis, and therefore is protected.
     *
     * It cannot be set or removed, and the refusal has the condition code for this from RFC 3253.
     */
    @Test
    fun `3 it is protected`() = pretendUsersTest {
        send("PUT", "/a", "x")
        for (change in listOf("<set>$REQUEST</set>", "<remove>$REQUEST</remove>")) {
            val result = proppatch("/a", "<propertyupdate xmlns='DAV:'>$change</propertyupdate>")
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/a", 403))
        }
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5397.html#section-3):
     *
     * > This property is computed on a per-request basis, and is thus never copied or moved.
     *
     * alice copies a file and moves the copy. When bob asks for the property at the new places, the answer must be
     * bob's principal and not alice's.
     */
    @Test
    fun `3 it is never copied or moved`() = pretendUsersTest {
        send("PUT", "/a", "x") { headers["X-User"] = "alice" }
        for ((method, from, to) in listOf(Triple("COPY", "/a", "/b"), Triple("MOVE", "/b", "/c"))) {
            assertEquals(201, transfer(method, from, to, "X-User" to "alice").status.value)
            assertEquals(href("bob", "/"), href("bob", to))
        }
    }

    /**
     * [RFC 3744 section 5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5):
     *
     * > a PROPFIND allprop request (as defined in Section 12.14.1 of \[RFC2518\]) SHOULD NOT return the names and
     * > values of the properties defined in this section.
     *
     * RFC 5397 itself says nothing about `allprop`. The property belongs to access control, so kdav treats it like the
     * properties of RFC 3744, for which this is the rule. A client can still find it with `propname`, or ask for it
     * with `include`. The test looks at a normal collection and at a principal.
     */
    @Test
    fun `3 propname lists it and allprop leaves it out`() = pretendUsersTest {
        for (path in listOf("/", href("alice", "/"))) {
            assertTrue(NAME in propfindAs("alice", path, "<propname/>").properties(path), path)
            assertTrue(NAME !in propfindAs("alice", path, "<allprop/>").properties(path), path)
            val included = "<allprop/><include><current-user-principal/></include>"
            assertTrue(NAME in propfindAs("alice", path, included).properties(path), path)
        }
    }
}
