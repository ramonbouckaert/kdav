package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val TOKEN = "<urn:uuid:181d4fae-7d8c-11d0-a765-00a0c91e6bf2>"

class IfHeaderTest {
    private suspend fun WebDavTestScope.conditional(path: String, condition: String, method: String = "GET") =
        send(method, path) { headers["If"] = condition }.status.value

    private suspend fun WebDavTestScope.etag(path: String) = send("HEAD", path).headers["ETag"]!!

    @Test
    fun `10_4_1 a false header fails every method and changes nothing`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in listOf("GET", "PUT", "DELETE", "PROPFIND", "PROPPATCH", "COPY", "MOVE")) {
            assertEquals(412, conditional("/a", """(["other"])""", method), method)
        }
        assertEquals(412, conditional("/new", """(["other"])""", "MKCOL"))
        assertEquals("x", text("/a"))
        assertFalse(isMapped("/new"))
    }

    @Test
    fun `10_4_1 a true header lets the request proceed`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(204, conditional("/a", "([${etag("/a")}])", "PUT"))
        assertEquals(204, conditional("/a", "([${etag("/a")}])", "DELETE"))
    }

    @Test
    fun `10_4_2 an invalid header is a bad request`() = webDavTest {
        send("PUT", "/a", "x")
        val invalid = listOf(
            "", "x", "()", "(", "(Not)", """("x")""", "([x])", "</a>", "</a> x", "(<>)",
            TOKEN, "($TOKEN) </a> ($TOKEN)", // tagged and untagged lists cannot be mixed
        )
        for (header in invalid) assertEquals(400, conditional("/a", header), header)
    }

    @Test
    fun `10_4_3 every condition in a list must hold but only one list`() = webDavTest {
        send("PUT", "/a", "x")
        val yes = "[${etag("/a")}]"
        val no = """["other"]"""
        val expected = mapOf(
            "($yes)" to 200,
            "($yes $yes)" to 200,
            "($yes $no)" to 412,
            "($no) ($yes)" to 200,
            "($no)($no)" to 412,
            "(Not $no)" to 200,
            "(Not $yes)" to 412,
            "(Not $no $yes)" to 200,
            "(Not $yes $yes)" to 412, // Not applies only to the next condition
            "</a> ($no) </a> ($yes)" to 200,
            "</a> ($no) ($yes)" to 200,
        )
        for ((header, status) in expected) assertEquals(status, conditional("/a", header), header)
    }

    @Test
    fun `10_4_4 a tagged list applies to the resource it names`() = webDavTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "other content")
        val a = "[${etag("/a")}]"
        val b = "[${etag("/b")}]"
        assertEquals(200, conditional("/a", "</b> ($b)"))
        assertEquals(412, conditional("/a", "</b> ($a)"))
        assertEquals(200, conditional("/a", "<http://localhost/b> ($b)"))
        assertEquals(200, conditional("/a", "</a> ($a)"))
        assertEquals(412, conditional("/a", "<http://example.com/a> ($a)"))
    }

    @Test
    fun `10_4_4 a lock token matches everything in the scope of its lock`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c/a", "/b")) send("PUT", path, "x")
        val token = lockToken("/c")
        for ((path, status) in mapOf("/c/a" to 200, "/b" to 412)) {
            assertEquals(status, conditional(path, "(<$token>)"), path)
            assertEquals(status, conditional("/b", "<$path> (<$token>)"), path)
        }
        assertEquals(412, conditional("/c/a", "(Not <$token>)"))
    }

    @Test
    fun `10_4_1 a token is submitted even if its condition is false or not evaluated`() = webDavTest {
        send("PUT", "/a", "x")
        val token = lockToken("/a")
        for (condition in listOf("(Not <DAV:no-lock>) (<$token>)", "(Not <$token>) (Not <DAV:no-lock>)")) {
            assertEquals(204, conditional("/a", condition, "PUT"), condition)
        }
        assertEquals(423, conditional("/a", "(Not <DAV:no-lock>)", "PUT"))
    }

    @Test
    fun `10_4_10 a token tagged with the locked collection`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val token = lockToken("/c")
        assertEquals(412, conditional("/c/a", "</c/> ($TOKEN)", "DELETE"))
        assertEquals(204, conditional("/c/a", "<http://localhost/c/> (<$token>)", "DELETE"))
    }

    @Test
    fun `10_4_8 a condition that is always true`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(412, conditional("/a", "($TOKEN)"))
        assertEquals(200, conditional("/a", "($TOKEN) (Not <DAV:no-lock>)"))
    }

    @Test
    fun `10_4_9 a tagged list in COPY`() = webDavTest {
        send("PUT", "/a", "x")
        val copy = """</a> ($TOKEN [W/"A weak ETag"]) ([${etag("/a")}])"""
        assertEquals(201, transfer("COPY", "/a", "/b", "If" to copy).status.value)
        assertEquals(412, transfer("COPY", "/a", "/c", "If" to """</a> ($TOKEN) (["other"])""").status.value)
    }

    @Test
    fun `10_4_11 an unmapped URL has no lock token`() = webDavTest {
        send("MKCOL", "/c")
        val token = lockToken("/c")
        assertEquals(412, conditional("/c/none", "(<$token>)", "PUT"))
        assertEquals(201, conditional("/c/none", "(Not <$token>)", "PUT"))
    }

    @Test
    fun `10_4_11 an unmapped URL has no entity tag`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(412, conditional("/a", """</none> (["4217"])"""))
        assertEquals(200, conditional("/a", """</none> (Not ["4217"])"""))
    }
}
