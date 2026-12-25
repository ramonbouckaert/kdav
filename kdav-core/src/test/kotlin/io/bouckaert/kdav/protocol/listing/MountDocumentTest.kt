package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** kdav's own choices in the documents of RFC 4709. RFC conformance is tested in `standards`. */
class MountDocumentTest {
    @Test
    fun `only a collection has a mount document, and only if asked for`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/a", "x")
        redirect("/ref", "/c/")
        for (path in listOf("/c/", "/c/?x", "/c/?action", "/c/?action=other")) {
            assertEquals("text/html; charset=UTF-8", send("GET", path).headers["Content-Type"], path)
        }
        assertEquals("x", text("/a?action=davmount"))
        assertEquals(404, status("GET", "/missing/?action=davmount"))
        val redirected = send("GET", "/ref/?action=davmount").headers["Location"]!!
        assertTrue(redirected.endsWith("/c/?action=davmount"), redirected)
    }

    @Test
    fun `HEAD describes a mount document`() = webDavTest {
        val (get, head) = listOf("GET", "HEAD").map { send(it, "/?action=davmount") }
        assertEquals("", head.bodyAsText())
        assertEquals(get.bodyAsText().length.toString(), head.headers["Content-Length"])
        for (header in listOf("Content-Type", "Content-Length", "Cache-Control")) {
            assertEquals(get.headers[header], head.headers[header], header)
        }
    }

    @Test
    fun `a mount document says which scheme the client is using`() = webDavTest(isSecure = true) {
        val response = send("GET", "/?action=davmount") { headers["Host"] = "example.com" }
        assertContains(response.bodyAsText(), "<dm:url>https://example.com/</dm:url>")
    }
}
