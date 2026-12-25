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
}
