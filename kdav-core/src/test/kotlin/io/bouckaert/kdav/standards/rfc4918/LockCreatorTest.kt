package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

private val alice = "X-User" to "alice"
private val bob = "X-User" to "bob"

class LockCreatorTest {
    private fun test(test: suspend WebDavTestScope.() -> Unit) =
        webDavTest(user = { call -> call.request.headers["X-User"]?.let { User(it) } }, test = test)

    @Test
    fun `6_4 only the creator of a lock can use it to change the resource`() = test {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "old")
        val token = lockToken("/c/", alice)
        val submitted = "If" to "</c/> (<$token>)"
        val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"
        for (user in listOf(bob, null)) {
            val headers = listOfNotNull(user, submitted).toTypedArray()
            assertEquals(423, status("PUT", "/c/a", *headers, body = "new"), "$user")
            assertEquals(423, status("PUT", "/c/new", *headers, body = "new"), "$user")
            assertEquals(423, status("POST", "/c/", *headers, body = "new"), "$user")
            assertEquals(423, status("MKCOL", "/c/new", *headers), "$user")
            assertEquals(423, status("PROPPATCH", "/c/a", *headers, body = patch), "$user")
            assertEquals(423, status("DELETE", "/c/a", *headers), "$user")
            assertEquals(423, status("MOVE", "/c/a", *headers, "Destination" to "/b"), "$user")
            assertEquals(423, status("COPY", "/c/a", *headers, "Destination" to "/c/b"), "$user")
        }
        assertEquals("old", text("/c/a"))
        assertEquals(204, status("PUT", "/c/a", alice, submitted, body = "new"))
    }

    @Test
    fun `6_4 only the creator of a lock can refresh or remove it`() = test {
        send("PUT", "/a", "x")
        val token = lockToken("/a", alice)
        for (user in listOf(arrayOf(bob), emptyArray())) {
            assertEquals(403, status("UNLOCK", "/a", *user, "Lock-Token" to "<$token>"))
            assertEquals(403, status("LOCK", "/a", *user, "If" to "(<$token>)", "Timeout" to "Second-60"))
        }
        assertEquals(listOf(token), activeLocks("/a").map { it.token })
        assertEquals(200, status("LOCK", "/a", alice, "If" to "(<$token>)"))
        assertEquals(204, status("UNLOCK", "/a", alice, "Lock-Token" to "<$token>"))
    }

    @Test
    fun `6_4 users of a shared lock each use their own`() = test {
        send("PUT", "/a", "x")
        suspend fun share(user: Pair<String, String>) =
            lock("/a", user, body = lockInfo("shared")).headers["Lock-Token"]!!.removeSurrounding("<", ">")
        val tokens = mapOf(alice to share(alice), bob to share(bob))
        assertEquals(423, status("PUT", "/a", bob, "If" to "(<${tokens[alice]}>)", body = "y"))
        assertEquals(204, status("PUT", "/a", bob, "If" to "(<${tokens[bob]}>)", body = "y"))
    }
}
