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

/**
 * Mounting a collection (RFC 4709). A web page can have a link to a small document that tells the user's WebDAV client
 * which collection to open.
 *
 * The RFC defines only the format and leaves the URL of the document to the server. kdav uses the one from the example
 * in [section 4](https://www.rfc-editor.org/rfc/rfc4709.html#section-4): the URL of the collection with
 * `?action=davmount`.
 */
class MountTest {
    /** A [name] in the namespace of this RFC. */
    private fun dm(name: String) = QName("http://purl.org/NET/webdav/mount", name)

    /** Follows the link to the mount document of the collection at [path]. */
    private suspend fun WebDavTestScope.request(path: String): HttpResponse =
        send("GET", "$path?action=davmount") { headers["Host"] = "www.example.com" }

    /**
     * The elements of the document, by name.
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc4709.html#section-3):
     *
     * > `<!ELEMENT mount (url, open?, username?) >`
     *
     * This also checks that the root is right, and that no element is there twice.
     */
    private suspend fun WebDavTestScope.mount(path: String): Map<QName, String> {
        val root = parseXml(request(path).bodyAsBytes())
        assertEquals(dm("mount"), root.qName)
        val elements = root.childElements
        assertEquals(elements.size, elements.distinctBy { it.qName }.size)
        return elements.associate { it.qName to it.textContent }
    }

    /**
     * The URL that a client shows, whether by mounting it or by opening it.
     *
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc4709.html#section-3.3):
     *
     * > its URL is computed by concatenating this element's value with the URL obtained from the `<dm:url>` (Section
     * > 3.2) element
     *
     * So the tests don't depend on how a server divides the URL between the two elements.
     */
    private fun Map<QName, String>.shown() = getValue(dm("url")) + this[dm("open")].orEmpty()

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc4709.html#section-4):
     *
     * > HTTP/1.1 200 OK Content-Type: application/davmount+xml Content-Length: xxx Cache-Control: private
     *
     * This is the request from the example, and its answer has to lead to the same collection. The media type is what
     * makes a browser start the WebDAV client. In the example, the client mounts `/user42/` and opens `inbox/` in it.
     * kdav names the inbox itself, because it cannot know which of the collections above it the user wants to mount.
     */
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

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc4709.html#section-3.2):
     *
     * > The mandatory `<dm:url>` element provides the HTTP URL of the WebDAV collection that should be mounted by the
     * > client.
     *
     * The library is mounted at `/dav`. The collections are its root, one directly in it, and one further down whose
     * name has a space, an accent, and characters that are special in URLs or in XML. Each is requested with and
     * without the slash at the end.
     *
     * The URL must be complete, with the host from the request. To find out if it leads to the right collection, the
     * test compares the `resource-id`
     * ([RFC 5842 section 3.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-3.1)), which is unique for each.
     */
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

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc4709.html#section-3.4):
     *
     * > The server can use the optional `<dm:username>` element to specify the name of the currently authenticated
     * > principal.
     *
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc4709.html#section-3.4):
     *
     * > If a `<dm:username>` element is present, public caching of the document should be disallowed.
     *
     * Without a user, the element must be missing. With one, it must have their exact name, even one with an accent and
     * with characters that are special in XML. The answer must be marked as private. Otherwise a cache that several
     * people share could give one of them the document of another.
     */
    @Test
    fun `3_4 the user name is that of the user who is logged in`() {
        webDavTest { assertEquals(setOf(dm("url")), mount("/").keys) }
        for (name in listOf("alice", "Zoë <&> \"x\"")) webDavTest(user = { User(name) }) {
            assertEquals(name, mount("/")[dm("username")])
            assertContains(request("/").headers["Cache-Control"]!!, "private")
        }
    }
}
