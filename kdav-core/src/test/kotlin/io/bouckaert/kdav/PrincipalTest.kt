package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.SystemGroup
import io.bouckaert.kdav.storage.SystemUser
import io.ktor.client.statement.bodyAsText
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class PrincipalTest {
    private val alice = "/.kdav-principals/users/1001"

    private suspend fun WebDavTestScope.status(user: String?, method: String, path: String): Int =
        send(method, path) { if (user != null) headers["X-User"] = user }.status.value

    @Test
    fun `users can see only themselves and their own groups`() = pretendUsersTest {
        val groups = "/.kdav-principals/groups"
        for (path in listOf(alice, "$groups/1001", "$groups/500")) assertEquals(207, status("alice", "PROPFIND", path))
        assertEquals(207, status("bob", "PROPFIND", "$groups/500"))
        for (path in listOf(alice, "$groups/1001")) for (method in listOf("PROPFIND", "OPTIONS", "GET", "DELETE")) {
            assertEquals(404, status("bob", method, path), "$method $path")
            assertEquals(404, status(null, method, path), "$method $path")
        }
    }

    @Test
    fun `other URLs near principals are not found`() = pretendUsersTest {
        val root = "/.kdav-principals"
        for (path in listOf(root, "$root/", "$root/users/", "$alice/", "$alice/a", "$root/users/01001", "$root/x")) {
            assertEquals(404, status("alice", "PROPFIND", path), path)
        }
    }

    @Test
    fun `principals support only the methods that they say they do`() = pretendUsersTest {
        val response = send("OPTIONS", alice) { headers["X-User"] = "alice" }
        assertEquals(200, response.status.value)
        assertEquals("OPTIONS, PROPFIND", response.headers["Allow"])
        assertEquals("bind", response.headers["DAV"])
        val others = "GET HEAD PUT POST DELETE PROPPATCH MKCOL COPY MOVE LOCK UNLOCK BIND UNBIND REBIND " +
            "MKREDIRECTREF UPDATEREDIRECTREF"
        for (method in others.split(' ')) assertEquals(405, status("alice", method, alice), method)
        send("PUT", "/a", "x")
        for (method in listOf("COPY", "MOVE")) {
            assertEquals(409, transfer(method, "/a", alice, "X-User" to "alice").status.value)
        }
        for (method in listOf("BIND", "REBIND")) {
            assertEquals(403, changeBinding(method, "/", "b", alice, "X-User" to "alice").status.value)
        }
        assertEquals("x", text("/a"))
        assertEquals(listOf("/", "/a"), propfind("/", "1").hrefs)
    }

    @Test
    fun `every principal has an ID of its own`() = pretendUsersTest {
        suspend fun id(user: String, path: String) =
            propfindAs(user, path, "<prop><resource-id/></prop>").value(path, "resource-id")!!
        val groups = "/.kdav-principals/groups"
        val paths = listOf(alice, "$groups/1001", "$groups/500")
        assertEquals(3, (paths.map { id("alice", it) } - resourceId("/")).toSet().size)
        assertEquals(id("alice", "$groups/500"), id("bob", "$groups/500"))
        assertFalse(davName("resource-id") in propfindAs("alice", alice, "<allprop/>").properties(alice))
    }

    @Test
    fun `a real directory cannot pretend to hold principals`() = pretendUsersTest {
        directory.resolve(".kdav-principals/users").createDirectories().resolve("1002").writeText("x")
        assertEquals(listOf("/"), propfind("/").hrefs)
        assertEquals(listOf("/"), multiStatus(send("PROPFIND", "/") { headers["Depth"] = "infinity" }).hrefs)
        assertEquals(404, status("alice", "PROPFIND", "/.kdav-principals/users/1002"))
    }

    @Test
    fun `a missing property is reported unless the client wants a minimal answer`() = pretendUsersTest {
        val request = "<prop><getetag/><displayname/></prop>"
        val missing = propfindAs("alice", alice, request).properties(alice, 404)
        assertEquals(setOf(davName("getetag")), missing.keys)
        val minimal = send("PROPFIND", alice, "<propfind xmlns='DAV:'>$request</propfind>") {
            headers["X-User"] = "alice"
            headers["Prefer"] = "return=minimal"
        }
        assertEquals("return=minimal", minimal.headers["Preference-Applied"])
        assertEquals(false, "getetag" in minimal.bodyAsText())
    }

    @Test
    fun `a user who is denied reading cannot read principals`() = webDavTest(
        user = { User("alice", denied = setOf(Privilege.Read)) },
    ) {
        assertEquals(403, send("PROPFIND", "/.kdav-principals/users/${SystemUser.process.id}").status.value)
    }

    @Test
    fun `numbers above 2 billion are written without a minus sign`() {
        val nobody = Principal(SystemUser(-2, "nobody", -2, listOf(SystemGroup(-2, "nogroup"))))
        assertNotNull(nobody.find(ResourcePath(listOf(".kdav-principals", "users", "4294967294"))))
        assertNotNull(nobody.find(ResourcePath(listOf(".kdav-principals", "groups", "4294967294"))))
    }
}
