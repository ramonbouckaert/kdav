package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

class UploadRequestTest {
    @Test
    fun `a partial PUT is refused`() = webDavTest {
        send("PUT", "/a", "hello")
        val response = send("PUT", "/a", "x") { headers["Content-Range"] = "bytes 0-0/5" }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("hello", send("GET", "/a").bodyAsText())
    }

    @Test
    fun `PUT refuses an invalid Content-Language`() = webDavTest {
        val response = send("PUT", "/a", "x") { headers["Content-Language"] = "not a language" }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(HttpStatusCode.NotFound, send("GET", "/a").status)
    }
}
