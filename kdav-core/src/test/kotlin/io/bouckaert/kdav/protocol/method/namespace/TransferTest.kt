package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** kdav's own choices in COPY and MOVE. RFC conformance is tested in `standards`. */
class TransferTest {
    @Test
    fun `a file cannot be copied or moved to a new URL that ends in a slash`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in listOf("COPY", "MOVE")) {
            assertEquals(HttpStatusCode.Conflict, transfer(method, "/a", "/b/").status, method)
        }
        assertEquals(listOf("/", "/a"), propfind("/", "1").hrefs)
    }

    @Test
    fun `COPY does not overwrite a read-only file`() = webDavTest {
        send("PUT", "/a", "new")
        send("MKCOL", "/c")
        send("PUT", "/c/a", "old")
        send("PUT", "/c/b", "old")
        directory.resolve("c/a").toFile().setWritable(false)
        assertEquals(HttpStatusCode.Forbidden, transfer("COPY", "/a", "/c/a").status)
        assertEquals("old", text("/c/a"))
        send("MKCOL", "/d")
        for (path in listOf("/d/a", "/d/b")) send("PUT", path, "new")
        val result = multiStatus(transfer("COPY", "/d/", "/c/"))
        assertEquals(listOf("/c/a"), result.hrefs)
        assertEquals(listOf("old", "new"), listOf(text("/c/a"), text("/c/b")))
    }

    @Test
    fun `Depth says if the members of a collection go too`() = webDavTest {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        assertEquals(400, transfer("COPY", "/c/", "/new", "Depth" to "1").status.value)
        for (depth in listOf("0", "1")) {
            assertEquals(400, transfer("MOVE", "/c/", "/new", "Depth" to depth).status.value)
            assertEquals(201, transfer("COPY", "/a", "/copy$depth", "Depth" to depth).status.value)
            assertEquals(201, transfer("MOVE", "/copy$depth", "/moved$depth", "Depth" to depth).status.value)
        }
        assertEquals(setOf("a", "c/", "moved0", "moved1"), members("/").toSet())
    }

    @Test
    fun `Overwrite is T or F`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(400, transfer("COPY", "/a", "/b", "Overwrite" to "yes").status.value)
        assertEquals(201, transfer("COPY", "/a", "/b", "Overwrite" to "f").status.value)
        assertEquals(412, transfer("COPY", "/a", "/b", "Overwrite" to "f").status.value)
        assertEquals(204, transfer("COPY", "/a", "/b", "Overwrite" to "t").status.value)
    }

    @Test
    fun `a file can replace a collection at a URL that ends in a slash, but not a file`() = webDavTest {
        for (path in listOf("/a", "/b")) send("PUT", path, path)
        send("MKCOL", "/c")
        for (method in listOf("COPY", "MOVE")) for (path in listOf("/b/", "/new/")) {
            assertEquals(409, transfer(method, "/a", path).status.value, "$method $path")
        }
        assertEquals("/b", text("/b"))
        assertEquals(204, transfer("COPY", "/a", "/c/").status.value)
        assertEquals("/a", text("/c"))
    }
}
