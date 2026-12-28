package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OptionsMethodTest {
    @Test
    fun `OPTIONS advertises only what works on the resource`() = webDavTest {
        send("PUT", "/a", "x")
        val expected = mapOf(
            "/" to "OPTIONS, DELETE, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK, REPORT, ACL, SEARCH, " +
                "GET, HEAD, POST, BIND, UNBIND, REBIND, ORDERPATCH",
            "/a" to "OPTIONS, DELETE, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK, REPORT, ACL, SEARCH, " +
                "GET, HEAD, PUT, PATCH",
            "/missing" to "OPTIONS, PUT, PATCH, MKCOL, LOCK, MKREDIRECTREF",
            "/ref" to "OPTIONS, DELETE, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK, REPORT, ACL, SEARCH, " +
                "UPDATEREDIRECTREF",
        )
        redirect("/ref", "/a")
        for ((path, allow) in expected) {
            val response = send("OPTIONS", path) { headers["Apply-To-Redirect-Ref"] = "T" }
            assertEquals(allow, response.headers["Allow"], path)
        }
    }

    /** Many clients split this at each comma, so there must be none in the name. */
    @Test
    fun `OPTIONS advertises exact times`() = webDavTest {
        send("PUT", "/a", "x")
        for (path in listOf("/", "/a")) {
            val classes = send("OPTIONS", path).headers["DAV"]!!.split(',').map { it.trim() }
            assertTrue("<https://bouckaert.io/kdav/modified>" in classes, path)
        }
    }

    @Test
    fun `OPTIONS tells Microsoft's clients to use WebDAV`() = webDavTest {
        for (path in listOf("/", "/missing")) assertEquals("DAV", send("OPTIONS", path).headers["MS-Author-Via"], path)
    }
}
