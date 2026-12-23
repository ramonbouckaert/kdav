package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LockTest {
    @Test
    fun `9_10_1 the response describes the new lock`() = webDavTest {
        send("PUT", "/a", "x")
        val response = lock("/a", "Depth" to "0", body = lockInfo("exclusive", "<D:owner>Jane Smith</D:owner>"))
        assertEquals(HttpStatusCode.OK, response.status)
        val lock = activeLocks(response).single()
        assertEquals("<${lock.token}>", response.headers["Lock-Token"])
        assertEquals("exclusive", lock.scope)
        assertEquals("write", lock.type)
        assertEquals("0", lock.depth)
        assertEquals("Jane Smith", lock.owner?.textContent)
        assertEquals("/a", lock.root)
        assertTrue(lock.seconds > 0)
        assertEquals(lock.token, activeLocks("/a").single().token)
    }

    @Test
    fun `9_10_1 a new lock needs a valid body`() = webDavTest {
        send("PUT", "/a", "x")
        val scope = "<D:lockscope><D:exclusive/></D:lockscope>"
        val type = "<D:locktype><D:write/></D:locktype>"
        val invalid = listOf(
            "x", "<D:lockinfo xmlns:D='DAV:'>", "<lockinfo>$scope$type</lockinfo>",
            "<D:other xmlns:D='DAV:'>$scope$type</D:other>",
            "<D:lockinfo xmlns:D='DAV:'>$type</D:lockinfo>",
            "<D:lockinfo xmlns:D='DAV:'>$scope</D:lockinfo>",
            "<D:lockinfo xmlns:D='DAV:'>$scope<D:locktype><D:read/></D:locktype></D:lockinfo>",
            "<D:lockinfo xmlns:D='DAV:'><D:lockscope><D:exclusive/><D:shared/></D:lockscope>$type</D:lockinfo>",
        )
        for (body in invalid) assertEquals(HttpStatusCode.BadRequest, lock("/a", body = body).status, body)
        assertEquals(emptyList(), activeLocks("/a"))
    }

    @Test
    fun `9_10_1 and 14_17 the owner is preserved`() = webDavTest {
        send("PUT", "/a", "x")
        val content = "Jane <D:href>http://example.org/~jane</D:href><z:x z:y='1 &lt; 2'>é&amp;</z:x> end"
        val owner = "<D:owner>$content</D:owner>"
        val body = lockInfo("exclusive", owner).replace("<D:lockinfo ", "<D:lockinfo xmlns:z='urn:z' xml:lang='en' ")
        for (lock in activeLocks(lock("/a", body = body)) + activeLocks("/a")) {
            val stored = assertNotNull(lock.owner)
            assertEquals("Jane http://example.org/~janeé& end", stored.textContent)
            assertEquals("en", stored.getAttribute("xml:lang"))
            val extension = stored.getElementsByTagNameNS("urn:z", "x").item(0) as Element
            assertEquals("1 < 2", extension.getAttributeNS("urn:z", "y"))
        }
    }

    @Test
    fun `9_10_2 and 7_7 refreshing restarts the timeout of one lock`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val token = lockToken("/c", "Timeout" to "Second-100", scope = "shared")
        val other = lockToken("/c", "Timeout" to "Second-100", scope = "shared")
        // On a member of the locked collection, with a Depth that would otherwise be invalid.
        val headers = arrayOf("If" to "(<$token>)", "Timeout" to "Second-500", "Depth" to "1")
        val response = lock("/c/a", *headers, body = null)
        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.headers["Lock-Token"])
        for (locks in listOf(activeLocks(response), activeLocks("/c"))) {
            val seconds = locks.associate { it.token to it.seconds }
            assertEquals(setOf(token, other), seconds.keys)
            assertTrue(seconds[token]!! in 400..500)
            assertTrue(seconds[other]!! in 1..100)
        }
    }

    @Test
    fun `9_10_2 a refresh names exactly one lock`() = webDavTest {
        send("PUT", "/a", "x")
        val one = lockToken("/a", scope = "shared")
        val two = lockToken("/a", scope = "shared")
        assertEquals(400, lock("/a", body = null).status.value)
        assertEquals(400, lock("/a", "If" to "(<$one> <$two>)", body = null).status.value)
    }

    @Test
    fun `9_10_6 a refresh outside the scope of the lock fails`() = webDavTest {
        for (path in listOf("/a", "/b")) send("PUT", path, "x")
        val token = lockToken("/a")
        for ((path, submitted) in listOf("/b" to token, "/a" to "urn:uuid:181d4fae-7d8c-11d0-a765-00a0c91e6bf2")) {
            // The second form makes the header true, so only the scope of the lock is wrong.
            for (condition in listOf("(<$submitted>)", "(<$submitted>) (Not <DAV:no-lock>)")) {
                val response = lock(path, "If" to condition, body = null)
                assertEquals(HttpStatusCode.PreconditionFailed, response.status, "$path $condition")
                assertEquals("lock-token-matches-request-uri" to emptyList(), error(response))
            }
        }
    }

    @Test
    fun `9_10_3 Depth is 0 or infinity and defaults to infinity`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val expected = listOf(null to "infinity", "infinity" to "infinity", "0" to "0")
        for ((header, depth) in expected) {
            val headers = listOfNotNull(header).map { "Depth" to it }.toTypedArray()
            val token = lockToken("/c", *headers)
            assertEquals(depth, activeLocks("/c").single().depth)
            assertEquals(if (depth == "0") 0 else 1, activeLocks("/c/a").size, "$header")
            assertEquals(204, unlock("/c", token).status.value)
        }
        for (depth in listOf("1", "x")) assertEquals(400, lock("/c", "Depth" to depth).status.value, depth)
    }

    @Test
    fun `9_10_3 a locked member prevents a Depth infinity lock and nothing is locked`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        lockToken("/c/d/a")
        val response = lock("/c")
        assertNull(response.headers["Lock-Token"])
        val result = multiStatus(response)
        assertEquals(setOf("/c/d/a", "/c/"), result.hrefs.toSet())
        assertEquals("HTTP/1.1 423 Locked", result.status("/c/d/a"))
        assertEquals("HTTP/1.1 424 Failed Dependency", result.status("/c/"))
        assertEquals(emptyList(), activeLocks("/c"))
        assertEquals(200, lock("/c", "Depth" to "0").status.value)
    }

    @Test
    fun `7_4 a refused Depth infinity lock reports the conflicting lock`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        lockToken("/c/a")
        assertContains(lock("/c").bodyAsText(), "<D:no-conflicting-lock><D:href>/c/a</D:href></D:no-conflicting-lock>")
    }

    @Test
    fun `9_10_4 and 7_3 locking an unmapped URL creates an empty resource that stays`() = webDavTest {
        val response = lock("/new")
        assertEquals(HttpStatusCode.Created, response.status)
        val token = activeLocks(response).single().token
        repeat(2) { attempt ->
            val content = send("GET", "/new")
            assertEquals(HttpStatusCode.OK, content.status)
            assertEquals("0", content.headers["Content-Length"])
            assertEquals(0, content.bodyAsBytes().size)
            assertContains(propfind("/", "1").hrefs, "/new")
            if (attempt == 0) assertEquals(204, unlock("/new", token).status.value)
        }
        assertEquals(emptyList(), activeLocks("/new"))
    }

    @Test
    fun `7_3 a locked empty resource can be given content but not made a collection`() = webDavTest {
        val token = lockToken("/new")
        val submitted = "If" to "(<$token>)"
        assertEquals(405, status("MKCOL", "/new", submitted))
        assertEquals(204, status("PUT", "/new", submitted, body = "content"))
        assertEquals("content", text("/new"))
        assertEquals(token, activeLocks("/new").single().token)
    }

    @Test
    fun `9_10_5 lock compatibility`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val expected = mapOf(
            ("shared" to "shared") to 200,
            ("shared" to "exclusive") to 423,
            ("exclusive" to "shared") to 423,
            ("exclusive" to "exclusive") to 423,
        )
        // Locking the file directly, then indirectly through its collection.
        for (root in listOf("/c/a", "/c")) {
            for ((scopes, status) in expected) {
                val token = lockToken(root, scope = scopes.first)
                val response = lock("/c/a", body = lockInfo(scopes.second))
                assertEquals(status, response.status.value, "$root $scopes")
                if (status == 423) {
                    assertEquals("no-conflicting-lock" to listOf(if (root == "/c") "/c/" else root), error(response))
                } else {
                    unlock("/c/a", activeLocks(response).first { it.token != token }.token)
                }
                assertEquals(token, activeLocks("/c/a").single().token)
                unlock(root, token)
            }
        }
    }

    @Test
    fun `9_10_6 a missing parent is a conflict`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, lock("/missing/a").status)
        assertFalse(isMapped("/missing"))
    }

    @Test
    fun `6_5 every lock token is unique and a URI`() = webDavTest {
        send("PUT", "/a", "x")
        val tokens = List(20) { lockToken("/a", scope = "shared") }
        assertEquals(tokens.size, tokens.toSet().size)
        assertEquals(tokens, activeLocks("/a").map { it.token })
        val uuid = Regex("urn:uuid:[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        for (token in tokens) assertTrue(token.matches(uuid), token)
    }

    @Test
    fun `10_7 the Timeout header`() = webDavTest {
        send("PUT", "/a", "x")
        val expected = mapOf(
            "Second-100" to 90..100L,
            "second-100" to 90..100L,
            "Extend, Second-100" to 90..100L,
            "Second-200, Second-100" to 190..200L,
            "Infinite, Second-4100000000" to 1..4294967295L,
            "Second-99999999999999999999" to 1..4294967295L,
            "nonsense" to 1..4294967295L,
        )
        for ((header, range) in expected) {
            val lock = activeLocks(lock("/a", "Timeout" to header)).single()
            assertTrue(lock.seconds in range, "$header gave ${lock.seconds}")
            unlock("/a", lock.token)
        }
    }

    @Test
    fun `6_6 a lock goes away when it times out`() = webDavTest {
        val token = lockToken("/a", "Timeout" to "Second-1")
        assertEquals(423, status("PUT", "/a", body = "x"))
        delay(1100)
        assertEquals(emptyList(), activeLocks("/a"))
        assertEquals(412, status("PUT", "/a", "If" to "(<$token>)", body = "x"))
        assertEquals(204, status("PUT", "/a", body = "x"))
        assertEquals(409, unlock("/a", token).status.value)
    }
}
