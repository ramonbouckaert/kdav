package io.bouckaert.kdav.standards.rfc3744

import io.bouckaert.kdav.BOB
import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.neededPrivileges
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.setAcl
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class PrivilegeTest {
    /** A request, and the privileges that it says are missing. */
    private suspend fun WebDavTestScope.needs(
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String? = null,
    ): List<Pair<String, String>> =
        neededPrivileges(send(method, path, body) { headers.forEach { (name, value) -> this.headers[name] = value } })

    private val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"

    @Test
    fun `7_2 OPTIONS advertises access control and the ACL method`() = aclTest {
        send("PUT", "/a", "x")
        for (path in listOf("/", "/a", BOB, "/.kdav-principals/users/")) {
            assertContains(send("OPTIONS", path).headers["DAV"]!!.split(", "), "access-control", path)
        }
        for (path in listOf("/", "/a")) assertContains(send("OPTIONS", path).headers["Allow"]!!.split(", "), "ACL")
    }

    @Test
    fun `7_1_1 and appendix B methods that read need read`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "write"))
        val read = listOf("/a" to "read")
        assertEquals(read, needs("GET", "/a"))
        assertEquals(403, status("HEAD", "/a"))
        assertEquals(read, needs("OPTIONS", "/a"))
        assertEquals(read, needs("PROPFIND", "/a"))
        assertEquals(read, needs("REPORT", "/a", body = "<expand-property xmlns='DAV:'/>"))
        assertEquals(read, needs("COPY", "/a", "Destination" to "/b"))
    }

    @Test
    fun `7_1_1 and appendix B methods that change a resource need part of write`() = aclTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "x")
        setAcl("/a", grant("owner", "read"))
        assertEquals(listOf("/a" to "write-content"), needs("PUT", "/a", body = "y"))
        assertEquals(listOf("/a" to "write-content"), needs("LOCK", "/a", body = lockInfo()))
        assertEquals(listOf("/a" to "write-properties"), needs("PROPPATCH", "/a", body = patch))
        val both = listOf("/a" to "write-content", "/a" to "write-properties")
        assertEquals(both, needs("COPY", "/b", "Destination" to "/a"))
        assertEquals("x", text("/a"))
    }

    @Test
    fun `3_9 3_10 and appendix B methods that change a collection need bind or unbind`() = aclTest {
        send("PUT", "/a", "x")
        for (name in listOf("c", "d")) {
            send("MKCOL", "/$name")
            send("PUT", "/$name/a", "x")
        }
        for (name in listOf("c", "d")) setAcl("/$name", grant("owner", "read"))
        val (bind, unbind) = listOf("bind", "unbind").map { listOf("/c/" to it) }
        assertEquals(bind, needs("PUT", "/c/new", body = "x"))
        assertEquals(bind, needs("POST", "/c/", body = "x"))
        assertEquals(bind, needs("MKCOL", "/c/new"))
        assertEquals(bind, needs("LOCK", "/c/new", body = lockInfo()))
        assertEquals(bind, needs("COPY", "/a", "Destination" to "/c/new"))
        assertEquals(bind, needs("MOVE", "/a", "Destination" to "/c/new"))
        assertEquals(unbind, needs("DELETE", "/c/a"))
        assertEquals(unbind, needs("MOVE", "/c/a", "Destination" to "/new"))
        // These do not change the collection.
        assertEquals(204, status("PUT", "/c/a", body = "y"))
        assertEquals(204, transfer("COPY", "/a", "/c/a").status.value)
        assertEquals(200, lock("/c/a").status.value)
        assertEquals(204, send("PUT", "/d/a", "y").status.value)
    }

    @Test
    fun `7_1_1 what is denied to the user is reported too`() {
        val denied = setOf(Privilege.Bind, Privilege.Unbind, Privilege.WriteContent)
        webDavTest(user = { User("alice", denied = denied) }) {
            directory.resolve("c").createDirectory()
            directory.resolve("c/a").writeText("x")
            assertEquals(listOf("/c/" to "bind"), needs("PUT", "/c/new", body = "x"))
            assertEquals(listOf("/c/" to "bind"), needs("MKCOL", "/c/new/"))
            assertEquals(listOf("/c/" to "bind"), needs("COPY", "/c/a", "Destination" to "/c/b"))
            assertEquals(listOf("/c/" to "unbind"), needs("DELETE", "/c/a"))
            assertEquals(listOf("/" to "unbind"), needs("DELETE", "/c/"))
            assertEquals(listOf("/c/a" to "write-content"), needs("PUT", "/c/a", body = "y"))
        }
    }

    @Test
    fun `7_1_1 a collection on the way that cannot be searched is what needs read`() = aclTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        setAcl("/c", grant("owner", "write"))
        // Permission to write includes permission to search.
        assertEquals("x", text("/c/d/a"))
        setAcl("/c")
        for (path in listOf("/c/d/a", "/c/d/", "/c/missing")) {
            assertEquals(listOf("/c/" to "read"), needs("GET", path), path)
            assertEquals(listOf("/c/" to "read"), needs("PROPFIND", path), path)
        }
        setAcl("/c", grant("owner", "read write"))
        assertEquals("x", text("/c/d/a"))
    }

    @Test
    fun `3_1 PROPFIND reports members that cannot be read`() = aclTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        send("PUT", "/c/b", "x")
        setAcl("/c/a", grant("owner", "write"))
        val response = send("PROPFIND", "/c") { headers["Depth"] = "1" }
        val result = parseXml(response.bodyAsBytes()).childElements
        val hidden = result.single { it.child(davName("href"))!!.textContent == "/c/a" }
        assertEquals("HTTP/1.1 403 Forbidden", hidden.child(davName("status"))!!.textContent)
        assertEquals(listOf("href", "status", "error").map { davName(it) }, hidden.childElements.map { it.qName })
        assertEquals(listOf("/c/a" to "read"), neededPrivileges(hidden.child(davName("error"))!!))
        assertEquals(3, result.size)
    }

    @Test
    fun `3_5 another user cannot remove a lock without the unlock privilege`() = webDavTest(
        user = { call -> User(call.request.headers["X-User"] ?: "alice") },
    ) {
        send("PUT", "/a", "x")
        val token = lockToken("/a")
        val response = send("UNLOCK", "/a") {
            headers["X-User"] = "bob"
            headers["Lock-Token"] = "<$token>"
        }
        assertEquals(listOf("/a" to "unlock"), neededPrivileges(response))
        assertEquals(204, unlock("/a", token).status.value)
    }
}
