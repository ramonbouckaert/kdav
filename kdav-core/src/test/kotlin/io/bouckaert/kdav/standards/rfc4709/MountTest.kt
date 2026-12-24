package io.bouckaert.kdav.standards.rfc4709

import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class MountTest {
    private fun dm(name: String) = QName("http://purl.org/NET/webdav/mount", name)

    private suspend fun WebDavTestScope.request(path: String): HttpResponse =
        send("GET", "$path?action=davmount") { headers["Host"] = "www.example.com" }

    /** The elements of the document, by name. */
    private suspend fun WebDavTestScope.mount(path: String): Map<QName, String> {
        val root = parseXml(request(path).bodyAsBytes())
        assertEquals(dm("mount"), root.qName)
        val elements = root.childElements
        assertEquals(elements.size, elements.distinctBy { it.qName }.size)
        return elements.associate { it.qName to it.textContent }
    }

    /** The URL that a client shows, whether by mounting it or by opening it (section 3.3). */
    private fun Map<QName, String>.shown() = getValue(dm("url")) + this[dm("open")].orEmpty()

    @Test
    fun `4 the example`() = webDavTest {
        send("MKCOL", "/user42/")
        send("MKCOL", "/user42/inbox/")
        val response = request("/user42/inbox/")
        assertEquals(200, response.status.value)
        assertEquals("application/davmount+xml", response.headers["Content-Type"]!!.substringBefore(';'))
        assertEquals("private", response.headers["Cache-Control"])
        assertEquals("http://www.example.com/user42/inbox/", mount("/user42/inbox/").shown())
    }

    @Test
    fun `3_2 the URL is that of a collection that can be mounted`() = webDavTest("/dav") {
        val names = listOf("", "/a", "/a/b%20%C3%A9%26%3Cc%3E")
        for (name in names.drop(1)) assertEquals(201, status("MKCOL", "/dav$name"))
        for (name in names) for (path in listOf("/dav$name", "/dav$name/")) {
            val url = mount(path).shown()
            val collection = "/dav$name/"
            assertEquals("http://www.example.com", url.substringBefore("/dav"))
            // The same characters can be encoded or not, so compare what they lead to.
            assertEquals(resourceId(collection), resourceId(url.removePrefix("http://www.example.com")), path)
        }
    }

    @Test
    fun `3_4 the user name is that of the user who is logged in`() {
        webDavTest { assertEquals(setOf(dm("url")), mount("/").keys) }
        for (name in listOf("alice", "Zoë <&> \"x\"")) webDavTest(user = { User(name) }) {
            assertEquals(name, mount("/")[dm("username")])
            assertContains(request("/").headers["Cache-Control"]!!, "private")
        }
    }
}
