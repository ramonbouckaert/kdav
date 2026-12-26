package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.client.clientTest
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

    @Test
    fun `PUT refuses a URL that can only name a collection`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, send("PUT", "/a/", "x").status)
        assertEquals(HttpStatusCode.NotFound, send("GET", "/a").status)
    }

    @Test
    fun `a media type has to be valid`() = clientTest {
        expect(400, "PUT /a", "Content-Type: nonsense", body = "x")
        expect(404, "GET /a")
        expect(201, "PUT /a", "Content-Type: text/x-test", body = "x")
        expect(415, "MKCOL /c", "Content-Type: nonsense", body = "<mkcol xmlns='DAV:'/>")
        expect(201, "MKCOL /c", body = "<mkcol xmlns='DAV:'/>") // it does not say, so it is taken for XML
    }
}
