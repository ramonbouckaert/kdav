package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The conditional headers of RFC 9110 section 13. */
class PreconditionsTest {
    @Test
    fun `conditional GET`() = webDavTest {
        send("PUT", "/a", "x")
        val headers = send("GET", "/a").headers
        val etag = headers["ETag"]!!
        val modified = headers["Last-Modified"]!!
        val old = "Sun, 06 Nov 1994 08:49:37 GMT"
        suspend fun status(vararg conditions: Pair<String, String>) =
            send("GET", "/a") { conditions.forEach { (name, value) -> this.headers[name] = value } }.status.value

        assertEquals(304, status("If-None-Match" to etag))
        assertEquals(304, status("If-None-Match" to "\"other\", W/$etag"))
        assertEquals(304, status("If-None-Match" to "*"))
        assertEquals(200, status("If-None-Match" to "\"other\""))
        assertEquals(304, status("If-Modified-Since" to modified))
        assertEquals(200, status("If-Modified-Since" to old))
        assertEquals(200, status("If-Modified-Since" to "nonsense"))
        assertEquals(200, status("If-None-Match" to "\"other\"", "If-Modified-Since" to modified))
        assertEquals(200, status("If-Match" to etag))
        assertEquals(412, status("If-Match" to "\"other\""))
        assertEquals(412, status("If-Match" to "W/$etag"))
        assertEquals(412, status("If-Unmodified-Since" to old))
    }

    @Test
    fun `conditional writes`() = webDavTest {
        val created = send("PUT", "/a", "one") { headers["If-None-Match"] = "*" }
        assertEquals(HttpStatusCode.Created, created.status)
        val etag = created.headers["ETag"]!!
        suspend fun status(method: String, path: String, name: String, value: String) =
            send(method, path, if (method == "PUT") "two" else null) { headers[name] = value }.status.value

        assertEquals(412, status("PUT", "/a", "If-None-Match", "*"))
        assertEquals(412, status("PUT", "/new", "If-Match", "*"))
        assertEquals(204, status("PUT", "/a", "If-Match", etag))
        assertEquals(412, status("PUT", "/a", "If-Match", etag))
        assertEquals(412, status("DELETE", "/a", "If-Match", etag))
        assertEquals("two", send("GET", "/a").bodyAsText())
    }

    @Test
    fun `conditional property changes`() = webDavTest {
        val etag = send("PUT", "/a", "x").headers["ETag"]!!
        val set = "<set><prop><displayname>n</displayname></prop></set>"
        val body = "<propertyupdate xmlns='DAV:'>$set</propertyupdate>"
        assertEquals(412, send("PROPPATCH", "/a", body) { headers["If-Match"] = "\"other\"" }.status.value)
        assertNull(propfind("/a").value("/a", "displayname"))
        assertEquals(207, send("PROPPATCH", "/a", body) { headers["If-Match"] = etag }.status.value)
        assertEquals("n", propfind("/a").value("/a", "displayname"))
    }

    @Test
    fun `a condition on the time is ignored where there is none`() = webDavTest {
        val old = "Sun, 06 Nov 1994 08:49:37 GMT"
        assertEquals(201, status("PUT", "/a", "If-Unmodified-Since" to old, body = "x"))
        val asset = Regex("""/\.kdav-listing/assets/[\w-]+\.js""").find(text("/"))!!.value
        for (path in listOf("/", asset)) {
            assertEquals(200, status("GET", path, "If-Unmodified-Since" to old), path)
            assertEquals(200, status("GET", path, "If-Modified-Since" to "Fri, 31 Dec 9999 23:59:59 GMT"), path)
        }
        assertEquals(412, status("PUT", "/a", "If-Unmodified-Since" to old, body = "y"))
        assertEquals("x", text("/a"))
    }

    @Test
    fun `a request can have only one If header`() = webDavTest {
        send("PUT", "/a", "x")
        val response = send("PUT", "/a", "y") { repeat(2) { headers.append("If", "([\"other\"])") } }
        assertEquals(400, response.status.value)
        assertEquals("x", text("/a"))
    }
}
