package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val SET = "<D:propertyupdate xmlns:D='DAV:'><D:set><D:prop><p/></D:prop></D:set></D:propertyupdate>"

class WriteLockTest {
    private suspend fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) if (path.endsWith("/")) send("MKCOL", path) else send("PUT", path, "x")
    }

    /** Checks that a request fails because of the lock on [root]. */
    private suspend fun WebDavTestScope.assertLocked(
        root: String,
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String? = null,
    ) {
        val response = send(method, path, body) { headers.forEach { (name, value) -> this.headers[name] = value } }
        val request = "$method $path ${headers.toList()}"
        assertEquals(HttpStatusCode.Locked, response.status, request)
        assertEquals("lock-token-submitted" to listOf(root), error(response), request) // section 16
    }

    @Test
    fun `7 changes to a locked resource need its token`() = webDavTest {
        create("/a", "/b")
        val token = lockToken("/a")
        assertLocked("/a", "PUT", "/a", body = "y")
        assertLocked("/a", "PROPPATCH", "/a", body = SET)
        assertLocked("/a", "DELETE", "/a")
        assertLocked("/a", "MOVE", "/a", "Destination" to "/c")
        assertLocked("/a", "MOVE", "/b", "Destination" to "/a")
        assertLocked("/a", "COPY", "/b", "Destination" to "/a")
        assertEquals("x", text("/a"))

        val submitted = "If" to "(<$token>)"
        val tagged = "If" to "</a> (<$token>)"
        assertEquals(204, status("PUT", "/a", submitted, body = "y"))
        assertEquals(207, status("PROPPATCH", "/a", submitted, body = SET))
        assertEquals(204, status("COPY", "/b", "Destination" to "/a", tagged)) // 7.5.1
        assertEquals(204, status("DELETE", "/a", submitted))
    }

    @Test
    fun `7 reading a locked resource does not need its token`() = webDavTest {
        create("/a")
        lockToken("/a")
        for ((method, status) in mapOf("GET" to 200, "HEAD" to 200, "OPTIONS" to 200, "PROPFIND" to 207)) {
            assertEquals(status, status(method, "/a"), method)
        }
        assertEquals(201, status("COPY", "/a", "Destination" to "/b"))
    }

    @Test
    fun `7_4 a Depth 0 lock protects the collection and the names in it`() = webDavTest {
        create("/c/", "/c/a", "/c/d/", "/b")
        val token = lockToken("/c", "Depth" to "0")
        assertLocked("/c/", "PROPPATCH", "/c/", body = SET)
        assertLocked("/c/", "DELETE", "/c/a")
        assertLocked("/c/", "MOVE", "/c/a", "Destination" to "/out")
        assertLocked("/c/", "MOVE", "/b", "Destination" to "/c/b")
        assertLocked("/c/", "MOVE", "/c/a", "Destination" to "/c/renamed")
        assertLocked("/c/", "COPY", "/b", "Destination" to "/c/b")
        assertLocked("/c/", "PUT", "/c/new", body = "x")
        assertLocked("/c/", "MKCOL", "/c/new")
        assertLocked("/c/", "LOCK", "/c/new", body = lockInfo())

        val submitted = "If" to "</c/> (<$token>)"
        assertEquals(201, status("PUT", "/c/new", submitted, body = "x"))
        assertEquals(201, status("MKCOL", "/c/new2", submitted))
        assertEquals(201, status("COPY", "/b", "Destination" to "/c/b", submitted))
        assertEquals(201, status("MOVE", "/c/a", "Destination" to "/c/renamed", submitted))
        assertEquals(204, status("DELETE", "/c/renamed", submitted))
    }

    @Test
    fun `7_4 a Depth 0 lock does not protect the content of members`() = webDavTest {
        create("/c/", "/c/a", "/c/d/", "/b")
        lockToken("/c", "Depth" to "0")
        assertEquals(204, status("PUT", "/c/a", body = "y"))
        assertEquals(207, status("PROPPATCH", "/c/a", body = SET))
        assertEquals(204, status("COPY", "/b", "Destination" to "/c/a"))
        assertEquals(201, status("PUT", "/c/d/new", body = "x"))
    }

    @Test
    fun `7_4 a Depth infinity lock protects every descendant`() = webDavTest {
        create("/c/", "/c/a", "/c/d/", "/c/d/a")
        val token = lockToken("/c")
        for (path in listOf("/c/a", "/c/d/a")) {
            assertLocked("/c/", "PUT", path, body = "y")
            assertLocked("/c/", "PROPPATCH", path, body = SET)
            assertLocked("/c/", "DELETE", path) // 7.5.2
        }
        assertLocked("/c/", "PUT", "/c/d/new", body = "x")
        // Section 7.5.2 gives these forms as equivalent.
        for (condition in listOf("(<$token>)", "</c/> (<$token>)", "</c/d/a> (<$token>)")) {
            assertEquals(204, status("PUT", "/c/d/a", "If" to condition, body = "y"), condition)
        }
    }

    @Test
    fun `7_4 a new member joins a Depth infinity lock`() = webDavTest {
        create("/c/", "/b")
        val token = lockToken("/c")
        val submitted = "If" to "</c/> (<$token>)"
        assertEquals(201, status("PUT", "/c/put", submitted, body = "x"))
        assertEquals(201, status("COPY", "/b", "Destination" to "/c/copied", submitted))
        assertEquals(201, status("MOVE", "/b", "Destination" to "/c/moved", submitted))
        for (path in listOf("/c/put", "/c/copied", "/c/moved")) {
            assertEquals(token, activeLocks(path).single().token)
            assertLocked("/c/", "PUT", path, body = "y")
        }
    }

    @Test
    fun `7_4 the collection's token is needed as well as the member's own`() = webDavTest {
        create("/c/", "/c/a")
        val member = lockToken("/c/a")
        val collection = lockToken("/c", "Depth" to "0")
        assertLocked("/c/", "DELETE", "/c/a", "If" to "(<$member>)")
        assertLocked("/c/a", "DELETE", "/c/a", "If" to "</c/> (<$collection>)")
        assertEquals(204, status("DELETE", "/c/a", "If" to "</c/> (<$collection>) </c/a> (<$member>)"))
    }

    @Test
    fun `6_2 any one of several shared locks is enough`() = webDavTest {
        create("/a")
        val tokens = List(2) { lockToken("/a", scope = "shared") }
        assertLocked("/a", "PUT", "/a", body = "y")
        for (token in tokens) assertEquals(204, status("PUT", "/a", "If" to "(<$token>)", body = "y"))
    }

    @Test
    fun `9_6_1 a locked member stops its collection being deleted`() = webDavTest {
        create("/c/", "/c/a", "/c/b")
        val token = lockToken("/c/a")
        val result = multiStatus(send("DELETE", "/c/"))
        assertEquals(listOf("/c/a"), result.hrefs)
        assertEquals("HTTP/1.1 423 Locked", result.status("/c/a"))
        assertEquals(token, activeLocks("/c/a").single().token)
        assertEquals(204, status("DELETE", "/c/", "If" to "</c/a> (<$token>)"))
    }

    @Test
    fun `6_1 a lock ends when its root is deleted or moved away`() = webDavTest {
        for (method in listOf("DELETE", "MOVE")) {
            create("/a")
            val submitted = "If" to "(<${lockToken("/a")}>)"
            assertTrue(status(method, "/a", "Destination" to "/$method", submitted) in 201..204)
            assertEquals(201, status("PUT", "/a", body = "new"), method)
            assertEquals(emptyList(), activeLocks("/a"), method)
        }
    }

    @Test
    fun `7_6 COPY does not copy locks`() = webDavTest {
        create("/c/", "/c/a")
        lockToken("/c/a")
        lockToken("/c", "Depth" to "0")
        assertEquals(201, status("COPY", "/c/", "Destination" to "/d/"))
        for (path in listOf("/d/", "/d/a")) assertEquals(emptyList(), activeLocks(path), path)
        assertEquals(204, status("PUT", "/d/a", body = "y"))
    }

    @Test
    fun `7_6 MOVE does not move locks`() = webDavTest {
        create("/c/", "/c/a")
        val member = lockToken("/c/a")
        val collection = lockToken("/c", "Depth" to "0")
        val submitted = "If" to "(<$collection>) (<$member>)"
        assertEquals(201, status("MOVE", "/c/", "Destination" to "/d/", submitted))
        // Moving back must not revive them either.
        assertEquals(201, status("MOVE", "/d/", "Destination" to "/c/"))
        for (path in listOf("/c/", "/c/a")) assertEquals(emptyList(), activeLocks(path), path)
    }

    @Test
    fun `7_5 MOVE needs the token of a locked member`() = webDavTest {
        create("/c/", "/c/a")
        lockToken("/c/a")
        val result = multiStatus(send("MOVE", "/c/") { headers["Destination"] = "/d/" })
        assertEquals("HTTP/1.1 423 Locked", result.status("/c/a"))
        assertTrue(isMapped("/c/a"))
        assertFalse(isMapped("/d/"))
    }

    @Test
    fun `7_6 a resource moved within a Depth infinity lock stays locked`() = webDavTest {
        create("/c/", "/c/a", "/c/d/")
        val token = lockToken("/c")
        assertEquals(201, status("MOVE", "/c/a", "Destination" to "/c/d/b", "If" to "(<$token>)"))
        assertEquals(token, activeLocks("/c/d/b").single().token)
    }

    @Test
    fun `7_6 a lock on the destination covers what replaces it`() = webDavTest {
        for (method in listOf("COPY", "MOVE")) {
            create("/from", "/to")
            val token = lockToken("/to")
            assertLocked("/to", method, "/from", "Destination" to "/to")
            assertEquals(204, status(method, "/from", "Destination" to "/to", "If" to "</to> (<$token>)"), method)
            assertEquals(token, activeLocks("/to").single().token, method)
            assertLocked("/to", "PUT", "/to", body = "y")
            assertEquals(204, unlock("/to", token).status.value)
        }
    }

    @Test
    fun `7_5 MOVE needs the tokens of both the source and the destination`() = webDavTest {
        create("/from", "/to")
        val from = lockToken("/from")
        val to = lockToken("/to")
        assertLocked("/to", "MOVE", "/from", "Destination" to "/to", "If" to "(<$from>)")
        assertLocked("/from", "MOVE", "/from", "Destination" to "/to", "If" to "</to> (<$to>)")
        assertEquals(204, status("MOVE", "/from", "Destination" to "/to", "If" to "</from> (<$from>) </to> (<$to>)"))
        assertEquals(to, activeLocks("/to").single().token)
    }
}
