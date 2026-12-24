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

private val NAME = davName("current-user-principal")
private const val REQUEST = "<prop><current-user-principal/></prop>"

class CurrentUserPrincipalTest {
    /** The only element in the property. */
    private suspend fun WebDavTestScope.value(user: String?, path: String): Element =
        propfindAs(user, path, REQUEST).properties(path).getValue(NAME).childElements.single()

    private suspend fun WebDavTestScope.href(user: String, path: String): String {
        val value = value(user, path)
        assertEquals(davName("href"), value.qName)
        return value.textContent
    }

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

    @Test
    fun `3 it is unauthenticated for someone who has not logged in`() {
        pretendUsersTest { assertEquals(davName("unauthenticated"), value(null, "/").qName) }
    }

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

    @Test
    fun `3 every resource and request gives the same URL`() = pretendUsersTest {
        send("MKCOL", "/c/")
        send("PUT", "/c/a", "x")
        val href = href("alice", "/")
        for (path in listOf("/", "/c/", "/c/a", href)) repeat(2) { assertEquals(href, href("alice", path), path) }
        // Two names for one principal.
        assertEquals(href, href("alice-phone", "/"))
    }

    @Test
    fun `3 it is protected`() = pretendUsersTest {
        send("PUT", "/a", "x")
        for (change in listOf("<set>$REQUEST</set>", "<remove>$REQUEST</remove>")) {
            val result = proppatch("/a", "<propertyupdate xmlns='DAV:'>$change</propertyupdate>")
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/a", 403))
        }
    }

    @Test
    fun `3 it is never copied or moved`() = pretendUsersTest {
        send("PUT", "/a", "x") { headers["X-User"] = "alice" }
        for ((method, from, to) in listOf(Triple("COPY", "/a", "/b"), Triple("MOVE", "/b", "/c"))) {
            assertEquals(201, transfer(method, from, to, "X-User" to "alice").status.value)
            assertEquals(href("bob", "/"), href("bob", to))
        }
    }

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
