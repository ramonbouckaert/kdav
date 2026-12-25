package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** UNLOCK (RFC 4918 [section 9.11](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11)). */
class UnlockTest {
    /**
     * [Section 9.11](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11):
     *
     * > For a successful response to this method, the server MUST delete the lock entirely.
     *
     * [Section 9.11.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11.1):
     *
     * > 204 (No Content) - Normal success response (rather than 200 OK, since 200 OK would imply a response body
     *
     * After the 204, PROPFIND must not find a lock, and a PUT without a token must succeed.
     */
    @Test
    fun `9_11 the lock is removed`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(HttpStatusCode.NoContent, unlock("/a", lockToken("/a")).status)
        assertEquals(emptyList(), activeLocks("/a"))
        assertEquals(204, status("PUT", "/a", body = "y"))
    }

    /**
     * [Section 9.11](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11):
     *
     * > The Request-URI MUST identify a resource within the scope of the lock.
     *
     * [Section 9.10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.3):
     *
     * > if an UNLOCK is successfully executed on this token, all associated resources are unlocked.
     *
     * The lock is on a collection with two files, and the request goes to one of them. The whole lock must be gone, for
     * the collection and for the other file too.
     */
    @Test
    fun `9_11 any URL in the scope of the lock removes all of it`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c/a", "/c/b")) send("PUT", path, "x")
        assertEquals(204, unlock("/c/a", lockToken("/c")).status.value)
        for (path in listOf("/c", "/c/a", "/c/b")) assertEquals(emptyList(), activeLocks(path), path)
    }

    /**
     * [Section 9.11](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11):
     *
     * > A successful response to an UNLOCK method does not mean that the resource is necessarily unlocked. It means
     * > that the specific lock corresponding to the specified token no longer exists.
     *
     * Of two shared locks on a file, only the one with the token in the request may go.
     */
    @Test
    fun `9_11 other locks on the resource stay`() = webDavTest {
        send("PUT", "/a", "x")
        val one = lockToken("/a", scope = "shared")
        val two = lockToken("/a", scope = "shared")
        assertEquals(204, unlock("/a", one).status.value)
        assertEquals(two, activeLocks("/a").single().token)
    }

    /**
     * [Section 9.11](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11):
     *
     * > Naturally, when the If header is present, it has its normal meaning as a conditional header.
     *
     * UNLOCK takes the token from a header of its own, so `If` is not needed. But if a client sends a condition, and it
     * is false, the lock must stay.
     */
    @Test
    fun `9_11 the If header keeps its normal meaning`() = webDavTest {
        send("PUT", "/a", "x")
        val token = lockToken("/a")
        assertEquals(412, status("UNLOCK", "/a", "Lock-Token" to "<$token>", "If" to """(["other"])"""))
        assertEquals(token, activeLocks("/a").single().token)
    }

    /**
     * [Section 9.11.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11.1):
     *
     * > 400 (Bad Request) - No lock token was provided.
     *
     * [Section 10.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.5):
     *
     * > Lock-Token = "Lock-Token" ":" Coded-URL
     *
     * There is no header, or its value is empty, or it is not in the form of a URI in angle brackets. The third value
     * is the right token without the brackets, which must not work either. The lock must still exist after all of them.
     */
    @Test
    fun `9_11_1 a request without a lock token is bad`() = webDavTest {
        val token = lockToken("/a")
        assertEquals(400, status("UNLOCK", "/a"))
        for (value in listOf("", token, "<>", "<$token")) {
            assertEquals(400, status("UNLOCK", "/a", "Lock-Token" to value), value)
        }
        assertEquals(token, activeLocks("/a").single().token)
    }

    /**
     * [Section 9.11.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11.1):
     *
     * > 409 (Conflict), with 'lock-token-matches-request-uri' precondition - The resource was not locked, or the
     * > request was made to a Request-URI that was not within the scope of the lock.
     *
     * The lock on the collection has a depth of 0. So it does not cover a file elsewhere, and also not a file in the
     * collection, nor a URL where nothing exists. The remaining case has a token that no lock has. Each must be refused
     * with the condition code, and the lock must stay.
     */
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
