package io.bouckaert.kdav.standards.rfc5995

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLPart
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The property with the URL to send new members to. */
private val ADD_MEMBER = davName("add-member")
/**
 * The property that lists all live properties, from
 * [RFC 3253 section 3.1.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.4).
 */
private val SUPPORTED = davName("supported-live-property-set")

/**
 * Adding members to a collection with POST (RFC 5995). The client sends the content, and the server chooses the name.
 *
 * This makes it possible to add a file without first looking for a name that is free. The tests ask the collection for
 * the URL to use, as a client has to, and don't rely on the fact that kdav uses the URL of the collection itself.
 */
class AddMemberTest {
    /** Sends a PROPFIND for [path] alone, with this [content] in the `propfind` element. */
    private suspend fun WebDavTestScope.properties(path: String, content: String) =
        propfind(path, body = "<propfind xmlns='DAV:'>$content</propfind>")

    /** The URL that a [collection] says to POST to. */
    private suspend fun WebDavTestScope.addMemberUrl(collection: String): String {
        val property = properties(collection, "<prop><add-member/></prop>").properties(collection)[ADD_MEMBER]!!
        val href = property.childElements.single()
        assertEquals(davName("href"), href.qName)
        return href.textContent
    }

    /** Adds a member with this [body] to a [collection]. */
    private suspend fun WebDavTestScope.post(
        collection: String,
        body: String,
        vararg headers: Pair<String, String>,
    ): HttpResponse = send("POST", addMemberUrl(collection), body) {
        for ((name, value) in headers) this.headers[name] = value
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.1):
     *
     * > will accept HTTP POST requests, and will interpret these as requests to store the enclosed entity as a new
     * > internal member of the collection
     *
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.1):
     *
     * > The URI of the newly created resource is returned in the HTTP Location response header field
     *
     * This is done in the root, in a collection, and in one below it whose name needs escapes. After each POST there
     * must be exactly one more member than before, at the URL in `Location`. It must have the content and the media
     * type that were sent. The `ETag` in the answer must be that of the new file, so that the client can go on working
     * with it without asking again.
     */
    @Test
    fun `3_1 POST to the Add-Member URI stores the body as a new member`() = webDavTest {
        for (collection in listOf("/", "/c/", "/c/d%20%C3%A9/")) {
            if (collection != "/") send("MKCOL", collection)
            val before = propfind(collection, "1").hrefs
            val response = post(collection, "Sample text.", "Content-Type" to "image/x-test")
            assertEquals(HttpStatusCode.Created, response.status)
            val location = response.headers["Location"]!!
            assertEquals(listOf(location), propfind(collection, "1").hrefs - before.toSet())
            val member = send("GET", location)
            assertEquals("Sample text.", member.bodyAsText())
            assertEquals("image/x-test", member.headers["Content-Type"])
            assertEquals(member.headers["ETag"], response.headers["ETag"])
        }
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.1):
     *
     * > It MUST identify a resource on the same server as the WebDAV collection (the host and port components
     * > (\[RFC2616\], Section 3.2.2) of the URIs must match).
     *
     * An absolute path is always on the same server. It must not begin with two slashes, because what comes after those
     * is a host.
     */
    @Test
    fun `3_1 the Add-Member URI is on the same server`() = webDavTest {
        send("MKCOL", "/c")
        assertTrue(Regex("/([^/].*)?").matches(addMemberUrl("/c/")))
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.1):
     *
     * > store the enclosed entity as a new internal member of the collection
     *
     * Three requests suggest the same name. Each must get a URL of its own, and all three contents must still be there
     * at the end.
     */
    @Test
    fun `3_1 POST never replaces a member`() = webDavTest {
        val locations = (1..3).map { post("/", "$it", "Slug" to "a.txt").headers["Location"]!! }
        assertEquals(listOf("1", "2", "3"), locations.map { text(it) })
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.1):
     *
     * > If there are preconditions related to creating a resource in the collection using a PUT request, then those
     * > same preconditions apply to the new POST request behavior, and the same HTTP response body will be returned on
     * > failure.
     *
     * The collection is locked, or a condition in the `If` header is false, or the request is for a part of a file, or
     * the language is not a valid one. Each request is sent as a PUT and as a POST. The status and the body of the two
     * answers must be the same, and nothing may have been added.
     */
    @Test
    fun `3_1 POST has the same preconditions as PUT, with the same response`() = webDavTest {
        send("MKCOL", "/c")
        lock("/c/", "Depth" to "0")
        send("MKCOL", "/d")
        val refusals = mapOf(
            ("/c/" to emptyArray<Pair<String, String>>()) to HttpStatusCode.Locked,
            ("/c/" to arrayOf("If" to "(<urn:uuid:other>)")) to HttpStatusCode.PreconditionFailed,
            ("/d/" to arrayOf("Content-Range" to "bytes 0-0/2")) to HttpStatusCode.BadRequest,
            ("/d/" to arrayOf("Content-Language" to "not a language")) to HttpStatusCode.BadRequest,
        )
        for ((request, status) in refusals) {
            val (collection, headers) = request
            val put = send("PUT", "${collection}a", "x") { for ((name, value) in headers) this.headers[name] = value }
            val post = post(collection, "x", *headers)
            assertEquals(status, put.status)
            assertEquals(status, post.status)
            assertEquals(put.bodyAsText(), post.bodyAsText())
            assertEquals(listOf(collection), propfind(collection, "1").hrefs)
        }
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.1):
     *
     * > those same preconditions apply to the new POST request behavior
     *
     * The token opens a locked collection for POST just as for PUT. The new member must have the lock of the collection
     * right away ([RFC 4918 section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4)).
     */
    @Test
    fun `3_1 POST can add to a locked collection with its token`() = webDavTest {
        send("MKCOL", "/c")
        val token = lockToken("/c/")
        val response = post("/c/", "x", "If" to "(<$token>)")
        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals(listOf(token), activeLocks(response.headers["Location"]!!).map { it.token })
    }

    /**
     * [Section 3.2.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.2.1):
     *
     * > DAV:add-member is a protected property (see \[RFC4918\], Section 15) defined on WebDAV collections
     *
     * A file does not have it, so PROPFIND answers 404 for it there. On a collection it cannot be set or removed. If a
     * client could change it, it could send the files of other clients to another place.
     */
    @Test
    fun `3_2_1 add-member is a protected property of collections`() = webDavTest {
        send("PUT", "/a", "x")
        val file = properties("/a", "<prop><add-member/></prop>")
        assertEquals(setOf(ADD_MEMBER), file.properties("/a", 404).keys)
        for (instruction in listOf("set", "remove")) {
            val prop = "<prop><add-member><href>http://example.org/</href></add-member></prop>"
            val body = "<propertyupdate xmlns='DAV:'><$instruction>$prop</$instruction></propertyupdate>"
            val result = proppatch("/", body)
            assertEquals(setOf(ADD_MEMBER), result.properties("/", 403).keys)
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/", 403))
        }
    }

    /**
     * [Section 3.2.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.2.1):
     *
     * > A PROPFIND/allprop request SHOULD NOT return this property
     *
     * `propname` must list it all the same, or a client could not discover it that way.
     */
    @Test
    fun `3_2_1 allprop leaves add-member out`() = webDavTest {
        assertTrue(ADD_MEMBER !in properties("/", "<allprop/>").properties("/"))
        assertContains(properties("/", "<propname/>").properties("/"), ADD_MEMBER)
    }

    /**
     * [Section 3.2.1](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.2.1):
     *
     * > Servers MUST implement the DAV:supported-live-property-set property defined in Section 3.1.4 of \[RFC3253\],
     * > and report the property DAV:add-member as a supported live property.
     *
     * [RFC 3253 section 3.1.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.4):
     *
     * > The value of this property MUST identify all live properties defined by this document that are supported by the
     * > resource, and SHOULD identify all live properties that are supported by the resource.
     *
     * A collection and a file each get a dead property. The list must be everything that `propname` finds, except that
     * one. So a live property that somebody adds to kdav and forgets here makes the test fail. `add-member` must be in
     * the list of the collection and not in that of the file. RFC 3253 also says that `allprop` should leave the list
     * itself out ([RFC 3253 section 3.11](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.11)).
     */
    @Test
    fun `3_2_1 supported-live-property-set lists every live property`() = webDavTest {
        suspend fun supported(path: String): Set<QName> {
            val result = properties(path, "<prop><supported-live-property-set/></prop>").properties(path)
            return result[SUPPORTED]!!.childElements.map {
                assertEquals(davName("supported-live-property"), it.qName)
                it.child(davName("prop"))!!.childElements.single().qName
            }.toSet()
        }
        send("PUT", "/a", "x") { headers["Content-Language"] = "en" }
        val dead = "<propertyupdate xmlns='DAV:'><set><prop><dead xmlns='urn:x'/></prop></set></propertyupdate>"
        for (path in listOf("/", "/a")) {
            proppatch(path, dead)
            val live = properties(path, "<propname/>").properties(path).keys - QName("urn:x", "dead")
            assertEquals(live, supported(path))
        }
        assertContains(supported("/"), ADD_MEMBER)
        assertTrue(ADD_MEMBER !in supported("/a"))
        assertTrue(SUPPORTED !in propfind("/").properties("/")) // RFC 3253 section 3.11
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc5995.html#section-3.3):
     *
     * > clients can use the "Slug" header field ... Servers should process it exactly in the way defined by AtomPub.
     *
     * [RFC 5023 section 9.7.1](https://www.rfc-editor.org/rfc/rfc5023.html#section-9.7.1):
     *
     * > The field value is the percent-encoded value of the UTF-8 encoding of the character sequence to be included
     *
     * The name in the header is escaped, and has spaces and an accent. kdav uses it as the name of the file, which the
     * RFC allows but does not demand ([RFC 5023 section 9.7](https://www.rfc-editor.org/rfc/rfc5023.html#section-9.7):
     * "Servers MAY choose to ignore the Slug entity-header"). A request without the header must get another name.
     */
    @Test
    fun `3_3 Slug suggests a name`() = webDavTest {
        val location = post("/", "x", "Slug" to "The Beach at S%C3%A8te").headers["Location"]!!
        assertEquals("/The Beach at S\u00e8te", location.decodeURLPart())
        assertEquals("x", text(location))
        assertNotEquals(location, post("/", "y").headers["Location"])
    }
}
