package io.bouckaert.kdav.protocol.access.principal

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.pretendUsersTest
import io.bouckaert.kdav.propfindAs
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.SystemGroup
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.userWithout
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrincipalTest {
    private val alice = "/.kdav-principals/users/61001"
    private val bob = "/.kdav-principals/users/61002"

    private suspend fun WebDavTestScope.status(user: String?, method: String, path: String): Int =
        send(method, path) { if (user != null) headers["X-User"] = user }.status.value

    @Test
    fun `users can find each other but others cannot find them`() = pretendUsersTest {
        suspend fun names(user: String?, path: String): Map<String, String?> {
            val result = multiStatus(send("PROPFIND", path) {
                headers["Depth"] = "1"
                if (user != null) headers["X-User"] = user
            })
            return result.hrefs.drop(1).associateWith { result.value(it, "displayname") }
        }
        val root = "/.kdav-principals"
        for (user in listOf("alice", "bob")) {
            val users = mapOf("$root/users/61001" to "alice", "$root/users/61002" to "bob")
            assertEquals(users, names(user, "$root/users/"))
            assertEquals(
                mapOf("$root/groups/61001" to "alice", "$root/groups/500" to "staff"),
                names(user, "$root/groups/"),
            )
        }
        for (kind in listOf("users", "groups")) assertEquals(emptyMap(), names(null, "$root/$kind/"))
    }

    @Test
    fun `a user or group that is not known is no more than a number`() = pretendUsersTest {
        val names = "<prop><displayname/><group-membership/><group-member-set/></prop>"
        val unknown = mapOf("alice" to listOf("users/77", "groups/77"), null to listOf("users/61001", "groups/500"))
        for ((user, paths) in unknown) for (path in paths.map { "/.kdav-principals/$it" }) {
            val result = propfindAs(user, path, names)
            assertEquals(path.substringAfterLast('/'), result.value(path, "displayname"))
            assertEquals("", result.value(path, "group-membership"))
            if ("groups" in path) assertEquals("", result.value(path, "group-member-set"))
        }
    }

    @Test
    fun `other URLs near principals are not found`() = pretendUsersTest {
        val root = "/.kdav-principals"
        val number = listOf("4294967295", "01001", "-1", "x").map { "$root/users/$it" }
        for (path in number + listOf(root, "$root/", "$alice/", "$alice/a", "$root/x")) {
            assertEquals(404, status("alice", "PROPFIND", path), path)
        }
    }

    @Test
    fun `principals support only the methods that they say they do`() = pretendUsersTest {
        val response = send("OPTIONS", alice) { headers["X-User"] = "alice" }
        assertEquals(200, response.status.value)
        assertEquals("OPTIONS, PROPFIND, REPORT", response.headers["Allow"])
        assertEquals("bind, access-control", response.headers["DAV"])
        val others = "GET HEAD PUT POST DELETE PROPPATCH MKCOL COPY MOVE LOCK UNLOCK BIND UNBIND REBIND " +
            "MKREDIRECTREF UPDATEREDIRECTREF ORDERPATCH ACL SEARCH"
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
        val paths = listOf(alice, "$groups/61001", "$groups/500")
        assertEquals(3, (paths.map { id("alice", it) } - resourceId("/")).toSet().size)
        assertEquals(id("alice", "$groups/500"), id("bob", "$groups/500"))
        assertFalse(davName("resource-id") in propfindAs("alice", alice, "<allprop/>").properties(alice))
    }

    @Test
    fun `a real directory cannot pretend to hold principals`() = pretendUsersTest {
        directory.resolve(".kdav-principals/users").createDirectories().resolve("61002").writeText("x")
        assertEquals(listOf("/"), propfind("/").hrefs)
        assertEquals(listOf("/"), multiStatus(send("PROPFIND", "/") { headers["Depth"] = "infinity" }).hrefs)
        assertEquals("bob", propfindAs("alice", bob, "<prop><displayname/></prop>").value(bob, "displayname"))
        assertEquals(405, status("alice", "GET", bob))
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
        user = { userWithout("alice", setOf(Privilege.ReadProperties)) },
    ) {
        assertEquals(403, send("PROPFIND", "/.kdav-principals/users/${SystemUser.process.id}").status.value)
    }

    @Test
    fun `numbers above 2 billion are written without a minus sign`() {
        val nobody = SystemUser(-2, "nobody", -2, listOf(SystemGroup(-2, "nogroup")))
        val principals = Principals(emptyList(), nobody)
        for ((kind, name) in mapOf("users" to "nobody", "groups" to "nogroup")) {
            val path = ResourcePath(listOf(".kdav-principals", kind, "4294967294"))
            val principal = principals.members(path.parent).single()
            assertEquals(path, Principals.pathOf(principal))
            assertEquals(principal, Principals.at(path))
            assertEquals(name, principals.name(principal))
        }
    }

    @Test
    fun `only a URL of a principal leads to one`() {
        for (segments in listOf(
            emptyList(), listOf("61001"), listOf("c", "61001"), listOf(".kdav-principals", "others", "61001"),
            listOf(".kdav-principals", "users", "01001"), listOf(".kdav-principals", "users", "4294967295"),
            listOf(".kdav-principals", "users", "alice"),
        )) assertNull(Principals.at(ResourcePath(segments)), "$segments")
    }

    @Test
    fun `the current user matches themselves and their groups`() {
        val alice = SystemUser(1, "alice", 10, listOf(SystemGroup(10, "alice"), SystemGroup(20, "staff")))
        val bob = SystemUser(2, "bob", 20, listOf(SystemGroup(20, "staff")))
        val principals = Principals(listOf(alice, bob), alice)
        for (mine in listOf(Grantee.User(1), Grantee.Group(10), Grantee.Group(20))) {
            assertTrue(principals.isCurrent(mine))
            assertFalse(Principals(listOf(alice, bob), current = null).isCurrent(mine))
        }
        for (other in listOf(Grantee.User(2), Grantee.Group(1), Grantee.User(10))) {
            assertFalse(principals.isCurrent(other))
        }
        assertEquals(listOf(Grantee.User(1)), principals.membersOf(Grantee.Group(10)))
        assertEquals(listOf(Grantee.User(1), Grantee.User(2)), principals.membersOf(Grantee.Group(20)))
    }

    @Test
    fun `a principal says which methods it supports in a property too`() = pretendUsersTest {
        val result = propfindAs("alice", alice, "<prop><supported-method-set/></prop>")
        val methods = result.properties(alice).getValue(davName("supported-method-set")).childElements
        assertEquals(listOf("OPTIONS", "PROPFIND", "REPORT"), methods.map { it.getAttribute("name") })
    }
}
