package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.webDavTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The live properties of RFC 4918 [section 15](https://www.rfc-editor.org/rfc/rfc4918.html#section-15), whose values
 * come from the server.
 *
 * Which of them clients may change is in [ProppatchTest]. What happens to them in COPY and MOVE is in [CopyTest] and
 * [MoveTest].
 */
class LivePropertyTest {
    /**
     * [Section 15.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.3):
     *
     * > Contains the Content-Language header value ... as it would be returned by a GET without accept headers.
     *
     * [Section 15.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.6):
     *
     * > Contains the ETag header value ... as it would be returned by a GET without accept headers.
     *
     * [section 15.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.3) to
     * [section 15.7](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.7) define five properties as the value of a
     * header of GET. The test compares each pair for the same file, letter by letter. A client may take an entity tag
     * from a listing and later use it in an `If-Match`, so a difference as small as missing quotation marks would make
     * it fail.
     *
     * The file has a language and a name with an extension, so that every one of the headers has a value to compare.
     */
    @Test
    fun `15 entity properties agree with the GET headers`() = webDavTest {
        send("PUT", "/a.html", "hello") { headers["Content-Language"] = "en-AU" }
        val headers = send("GET", "/a.html").headers
        val result = propfind("/a.html")
        val pairs = mapOf(
            "getcontentlanguage" to "Content-Language", // 15.3
            "getcontentlength" to "Content-Length", // 15.4
            "getcontenttype" to "Content-Type", // 15.5
            "getetag" to "ETag", // 15.6
            "getlastmodified" to "Last-Modified", // 15.7
        )
        for ((property, header) in pairs) {
            assertNotNull(headers[header], header)
            assertEquals(headers[header], result.value("/a.html", property), property)
        }
    }

    /**
     * [Section 15.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.5):
     *
     * > This property MUST be defined on any DAV-compliant resource that returns the Content-Type header in response to
     * > a GET.
     *
     * [Section 15.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.4),
     * [section 15.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.6) and
     * [section 15.7](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.7) say the same about `Content-Length`,
     * `ETag` and `Last-Modified`.
     *
     * This holds for collections too. For them GET sends a page for browsers, whose type is therefore a property of the
     * collection. The page changes with every file in the collection, so kdav does not know its length or entity tag
     * without making it, and sends neither. It does not send a date either: the collection has one, but that stays the
     * same when only the content of a file changes, and a browser would go on showing the old page.
     */
    @Test
    fun `15 a collection has the properties for the GET headers that it sends`() = webDavTest {
        send("MKCOL", "/c")
        val headers = send("GET", "/c/").headers
        val result = propfind("/c/")
        assertEquals("text/html; charset=UTF-8", headers["Content-Type"])
        assertEquals(headers["Content-Type"], result.value("/c/", "getcontenttype"))
        for (header in listOf("Content-Length", "ETag", "Last-Modified")) assertNull(headers[header], header)
        for (property in listOf("getcontentlength", "getetag")) assertNull(result.value("/c/", property), property)
    }

    /**
     * [Section 15.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.1):
     *
     * > Value: date-time (defined in \[RFC3339\], see the ABNF in Section 5.6.)
     *
     * [Section 15.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.1):
     *
     * > If present, it contains a timestamp of the moment when the resource was created.
     *
     * This property has another format than `getlastmodified`, which is a frequent mistake. `Instant.parse` accepts
     * only the right one. The time must be close to the present, because ZFS records when a file was created. A minute
     * is allowed for slow computers.
     */
    @Test
    fun `15_1 creationdate is an RFC 3339 date-time`() = webDavTest {
        send("PUT", "/a", "x")
        val created = Instant.parse(propfind("/a").value("/a", "creationdate")!!)
        assertTrue(Duration.between(created, Instant.now()).abs().seconds < 60)
    }

    /**
     * [Section 15.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.8):
     *
     * > If there are no locks, but the server supports locks, the property will be present but contain zero
     * > 'activelock' elements. If there are one or more locks, an 'activelock' element appears for each lock on the
     * > resource.
     *
     * Without locks the property must exist and be empty. Then the collection gets a shared lock of infinite depth,
     * which covers the file in it indirectly, and the file gets a second one of its own. So the root has no locks, the
     * collection has one, and the file has two. Each lock must name its root: the URL that was in the LOCK request, and
     * the one that a client needs for UNLOCK.
     *
     * At the end the same is requested in a listing of the collection, where the server has to work the locks out for
     * each member.
     */
    @Test
    fun `15_8 lockdiscovery lists direct and indirect locks`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        for (path in listOf("/", "/c", "/c/a")) assertEquals(emptyList(), activeLocks(path), path)
        val collection = lockToken("/c", scope = "shared")
        val file = lockToken("/c/a", scope = "shared")
        assertEquals(emptyList(), activeLocks("/"))
        assertEquals(mapOf(collection to "/c/"), activeLocks("/c").associate { it.token to it.root })
        val onFile = mapOf(collection to "/c/", file to "/c/a")
        assertEquals(onFile, activeLocks("/c/a").associate { it.token to it.root })
        // A member is described the same way in a listing of its collection.
        val listed = propfind("/c", "1").properties("/c/a")[davName("lockdiscovery")]!!
        assertEquals(2, listed.childNodes.length)
    }

    /**
     * [Section 15.10](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.10):
     *
     * > Returns a listing of the combinations of scope and access types that may be specified in a lock request on the
     * > resource.
     *
     * kdav supports both scopes, with the only type that there is, for collections as well as files. A client can look
     * here before it asks for a lock, instead of trying one kind after the other.
     */
    @Test
    fun `15_10 supportedlock lists exclusive and shared write locks on every resource`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/", "1")
        for (href in listOf("/", "/a")) {
            val entries = result.properties(href)[davName("supportedlock")]!!.childElements
            assertTrue(entries.all { it.qName == davName("lockentry") })
            fun values(name: String) =
                entries.map { it.child(davName(name))!!.childElements.single().qName }
            assertEquals(listOf(davName("exclusive"), davName("shared")), values("lockscope"))
            assertEquals(listOf(davName("write"), davName("write")), values("locktype"))
        }
    }

    /**
     * [Section 15.9](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.9):
     *
     * > MUST be defined on all DAV-compliant resources. Each child element identifies a specific type the resource
     * > belongs to, such as 'collection' ... The default value is empty.
     *
     * This is how a client tells folders from files. For a file the property must still be there, and be empty. If it
     * were reported as missing, a client might take that for an error.
     */
    @Test
    fun `15_9 resourcetype is defined on every resource`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/", "1")
        assertEquals("collection", result.properties("/")[davName("resourcetype")]!!.firstChild.localName)
        assertFalse(result.properties("/a")[davName("resourcetype")]!!.hasChildNodes())
    }
}
