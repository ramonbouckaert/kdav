package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

class UnlockTest {
    @Test
    fun `9_11 the lock is removed`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(HttpStatusCode.NoContent, unlock("/a", lockToken("/a")).status)
        assertEquals(emptyList(), activeLocks("/a"))
        assertEquals(204, status("PUT", "/a", body = "y"))
    }

    @Test
    fun `9_11 any URL in the scope of the lock removes all of it`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c/a", "/c/b")) send("PUT", path, "x")
        assertEquals(204, unlock("/c/a", lockToken("/c")).status.value)
        for (path in listOf("/c", "/c/a", "/c/b")) assertEquals(emptyList(), activeLocks(path), path)
    }

    @Test
    fun `9_11 other locks on the resource stay`() = webDavTest {
        send("PUT", "/a", "x")
        val one = lockToken("/a", scope = "shared")
        val two = lockToken("/a", scope = "shared")
        assertEquals(204, unlock("/a", one).status.value)
        assertEquals(two, activeLocks("/a").single().token)
    }

    @Test
    fun `9_11 the If header keeps its normal meaning`() = webDavTest {
        send("PUT", "/a", "x")
        val token = lockToken("/a")
        assertEquals(412, status("UNLOCK", "/a", "Lock-Token" to "<$token>", "If" to """(["other"])"""))
        assertEquals(token, activeLocks("/a").single().token)
    }

    @Test
    fun `9_11_1 a request without a lock token is bad`() = webDavTest {
        val token = lockToken("/a")
        assertEquals(400, status("UNLOCK", "/a"))
        for (value in listOf("", token, "<>", "<$token")) {
            assertEquals(400, status("UNLOCK", "/a", "Lock-Token" to value), value)
        }
        assertEquals(token, activeLocks("/a").single().token)
    }

    @Test
    fun `9_11_1 a URL outside the scope of the lock is a conflict`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c/a", "/b")) send("PUT", path, "x")
        val depthZero = lockToken("/c", "Depth" to "0")
        val unknown = "urn:uuid:181d4fae-7d8c-11d0-a765-00a0c91e6bf2"
        for ((path, token) in listOf("/b" to depthZero, "/c/a" to depthZero, "/c" to unknown, "/none" to depthZero)) {
            val response = unlock(path, token)
            assertEquals(HttpStatusCode.Conflict, response.status, path)
            assertEquals("lock-token-matches-request-uri" to emptyList(), error(response))
        }
        assertEquals(depthZero, activeLocks("/c").single().token)
    }
}
