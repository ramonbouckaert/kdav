package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.MultiStatus
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

class DeleteTest {
    @Test
    fun `9_6 DELETE removes the mapping`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(HttpStatusCode.NoContent, send("DELETE", "/a").status)
        for (method in listOf("GET", "HEAD", "PROPFIND")) {
            assertEquals(HttpStatusCode.NotFound, send(method, "/a").status, method)
        }
    }

    @Test
    fun `9_6 DELETE of an unmapped URL fails with 404`() = webDavTest {
        assertEquals(HttpStatusCode.NotFound, send("DELETE", "/a").status)
    }

    @Test
    fun `9_6_1 DELETE of a collection removes everything in it`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        assertEquals(HttpStatusCode.NoContent, send("DELETE", "/c/").status)
        for (path in listOf("/c/", "/c/d/", "/c/d/a")) {
            assertEquals(HttpStatusCode.NotFound, send("PROPFIND", path).status, path)
        }
    }

    @Test
    fun `9_6_1 DELETE of a collection accepts only Depth infinity`() = webDavTest {
        send("MKCOL", "/c")
        for (depth in listOf("0", "1")) {
            assertEquals(HttpStatusCode.BadRequest, send("DELETE", "/c/") { headers["Depth"] = depth }.status)
        }
        assertEquals(HttpStatusCode.NoContent, send("DELETE", "/c/") { headers["Depth"] = "infinity" }.status)
    }

    @Test
    fun `9_6_1 a member that cannot be deleted is reported and keeps its ancestors`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/free", "x")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/stuck", "x")
        directory.resolve("c/d").toFile().setWritable(false)

        val response = send("DELETE", "/c/")
        assertEquals(HttpStatusCode.MultiStatus, response.status)
        val result = MultiStatus(parseXml(response.bodyAsText().toByteArray()))
        // Only the cause: no 424 for the ancestors and no 204 for what was deleted.
        assertEquals(listOf("/c/d/stuck"), result.hrefs)
        assertEquals("HTTP/1.1 403 Forbidden", result.status("/c/d/stuck"))
        assertEquals("x", send("GET", "/c/d/stuck").bodyAsText())
        assertEquals(HttpStatusCode.NotFound, send("GET", "/c/free").status)
    }
}
