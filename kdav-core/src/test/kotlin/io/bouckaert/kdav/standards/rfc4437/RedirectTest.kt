package io.bouckaert.kdav.standards.rfc4437

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How requests treat a redirect reference (RFC 4437). A request is answered with a redirect, unless it has a header
 * that makes it apply to the reference itself.
 *
 * How references are created and changed is in [RedirectMethodsTest].
 */
class RedirectTest {
    /** The host in every request, so that the complete URLs in the answers are known. */
    private val host = "Host" to "example.com"
    /**
     * The header that makes a request apply to the reference itself
     * ([section 12.2](https://www.rfc-editor.org/rfc/rfc4437.html#section-12.2)).
     */
    private val toReference = "Apply-To-Redirect-Ref" to "T"
    /** All methods that kdav had when this was written, apart from those of versioning, access control and reports. */
    private val everyMethod = listOf(
        "OPTIONS", "GET", "HEAD", "PUT", "POST", "DELETE", "MKCOL", "PROPFIND", "PROPPATCH", "COPY", "MOVE", "LOCK",
        "UNLOCK", "BIND", "UNBIND", "REBIND", "MKREDIRECTREF", "UPDATEREDIRECTREF",
    )
    /** Asks for the properties that make up a reference. */
    private val referenceProperties =
        "<propfind xmlns='DAV:'><prop><resourcetype/><reftarget/><redirect-lifetime/></prop></propfind>"

    /** Sends a request with [host] and these [headers]. */
    private suspend fun WebDavTestScope.request(
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String? = null,
    ): HttpResponse = send(method, path, body) {
        for ((name, value) in listOf(host) + headers) this.headers[name] = value
    }

    /** Where a GET of [path] is sent to. */
    private suspend fun WebDavTestScope.location(path: String): String? = request("GET", path).headers["Location"]

    /** A listing of the references in [path] themselves, instead of what they lead to. */
    private suspend fun WebDavTestScope.references(path: String, depth: String = "0") =
        multiStatus(request("PROPFIND", path, "Depth" to depth, toReference, body = referenceProperties))

    /** The text in the `href` of a `reftarget`. */
    private fun Element?.target() = this?.firstChild?.textContent

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4437.html#section-5):
     *
     * > a server that receives any request made via a redirect reference resource MUST return a 3xx range (Redirection)
     * > status code, unless the request includes an Apply-To-Redirect-Ref header specifying "T".
     *
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4437.html#section-5):
     *
     * > The Location response header MUST contain a URI (see \[RFC3986\], Section 3) that identifies the target of the
     * > reference resource. ... The response MUST include the Redirect-Ref header.
     *
     * Every method is tried, without the header and with the value `F`. `Location` has the complete URL, for clients
     * that know nothing about references. `Redirect-Ref` has the target as it was given, and shows other clients what
     * they have met.
     *
     * None of the requests may have done anything. So at the end there must be the same files as before, and the target
     * must have its content.
     */
    @Test
    fun `4 and 5 every request gets 302, Location and Redirect-Ref`() = webDavTest {
        send("PUT", "/target", "x")
        redirect("/ref", "/target")
        for (method in everyMethod) for (value in listOf(null, "F")) {
            val headers = listOfNotNull(value).map { "Apply-To-Redirect-Ref" to it } + ("Destination" to "/new")
            val response = request(method, "/ref", *headers.toTypedArray())
            assertEquals(302, response.status.value, method)
            assertEquals("http://example.com/target", response.headers["Location"], method)
            assertEquals("/target", response.headers["Redirect-Ref"], method)
        }
        assertEquals(setOf("/", "/ref", "/target"), references("/", "1").hrefs.toSet())
        assertEquals("x", text("/target"))
    }

    /**
     * [Section 12.2](https://www.rfc-editor.org/rfc/rfc4437.html#section-12.2):
     *
     * > When it is present and set to "T", the request MUST be applied to the reference resource itself, and a 3xx
     * > response MUST NOT be returned.
     *
     * This only checks that there is no redirect. What the methods do instead is in the tests below. The reference is
     * made anew for each method, because some remove or replace it, and it is reached with and without a slash at the
     * end.
     */
    @Test
    fun `5 and 12_2 with Apply-To-Redirect-Ref T no request is redirected`() = webDavTest {
        for (method in everyMethod) for (path in listOf("/ref", "/ref/")) {
            redirect("/ref", "/target")
            val response = request(method, path, toReference, "Destination" to "/new")
            assertFalse(response.status.value in 300..399, "$method $path")
            assertNull(response.headers["Redirect-Ref"], "$method $path")
            request("DELETE", "/ref", toReference)
            request("DELETE", "/new", toReference)
        }
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4437.html#section-5):
     *
     * > As redirect references do not have bodies, GET and PUT requests with "Apply-To-Redirect-Ref: T" MUST fail with
     * > status 403 (forbidden).
     *
     * HEAD must have the same status as GET. The PUT must not have replaced the reference by a file.
     */
    @Test
    fun `5 GET and PUT with Apply-To-Redirect-Ref T are forbidden`() = webDavTest {
        redirect("/ref", "/target")
        for (method in listOf("GET", "HEAD", "PUT")) {
            assertEquals(403, request(method, "/ref", toReference, body = "x".takeIf { method == "PUT" }).status.value)
        }
        assertEquals("http://example.com/target", location("/ref"))
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4437.html#section-5):
     *
     * > it can resubmit the request to the URI of the redirect reference resource with the "Apply-To-Redirect-Ref: T"
     * > header in order to operate on the reference resource itself.
     *
     * This goes through PROPPATCH, PROPFIND, COPY, MOVE, LOCK and DELETE. The reference gets a property, and the target
     * must not have it. The copy and the moved reference are references with the same target and lifetime. A lock on
     * the copy protects the copy. At the end the target must still exist, because the DELETE is the first request that
     * was meant for it.
     */
    @Test
    fun `5 methods with Apply-To-Redirect-Ref T act on the reference itself`() = webDavTest {
        send("PUT", "/target", "x")
        redirect("/ref", "/target", "permanent")

        val patch = "<propertyupdate xmlns='DAV:'><set><prop><p xmlns='urn:x'>1</p></prop></set></propertyupdate>"
        assertEquals(207, request("PROPPATCH", "/ref", toReference, body = patch).status.value)
        val all = multiStatus(request("PROPFIND", "/ref", "Depth" to "0", toReference))
        assertTrue(all.properties("/ref").keys.any { it.namespaceURI == "urn:x" })
        assertTrue(propfind("/target").properties("/target").keys.none { it.namespaceURI == "urn:x" })

        for ((method, path) in listOf("COPY" to "/copy", "MOVE" to "/moved")) {
            assertEquals(201, request(method, "/ref", toReference, "Destination" to path).status.value)
            val response = request("GET", path)
            assertEquals(301 to "/target", response.status.value to response.headers["Redirect-Ref"], method)
        }
        assertEquals(404, request("GET", "/ref").status.value)

        val lock = request("LOCK", "/copy", toReference, body = lockInfo())
        assertEquals("/copy", activeLocks(lock).single().root)
        assertEquals(423, request("DELETE", "/copy", toReference).status.value)
        assertEquals(204, request("DELETE", "/moved", toReference).status.value)
        assertEquals(204, send("DELETE", "/target").status.value)
    }

    /**
     * [Section 8](https://www.rfc-editor.org/rfc/rfc4437.html#section-8):
     *
     * > when it is defined to be "T", the method should behave as if a "Apply-To-Redirect-Ref: T" header was specified
     * > for each operation on child resources. The latter ensures that "Depth: infinity" operations will not fail
     * > unexpectedly just because there was a redirect reference resource in scope.
     *
     * Clients that know nothing about references also copy, move, delete and lock collections. The reference in the
     * collection must take part like a file: it is covered by the lock, and is there after COPY and MOVE. DELETE must
     * remove it and not its target.
     */
    @Test
    fun `8 methods with Depth act on references in a collection`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/target", "x")
        redirect("/c/ref", "/target")
        val lock = request("LOCK", "/c/", "Depth" to "infinity", body = lockInfo())
        assertEquals(200, lock.status.value)
        assertEquals(423, request("DELETE", "/c/ref", toReference).status.value)
        unlock("/c/", activeLocks(lock).single().token)

        for ((method, path) in listOf("COPY" to "/copy/", "MOVE" to "/moved/")) {
            assertEquals(201, request(method, "/c/", "Destination" to path).status.value, method)
            assertEquals("/target", references(path, "1").properties("${path}ref")[davName("reftarget")].target())
        }
        for (path in listOf("/copy/", "/moved/")) assertEquals(204, request("DELETE", path).status.value)
        assertEquals("x", text("/target"))
    }

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-8.1):
     *
     * > The response element for the redirect reference resource has a status of 302 (Found) and includes a
     * > DAV:location extension element to allow clients to retrieve the properties of its target resource. (The
     * > response element for the redirect reference resource does not include the requested properties.
     *
     * PROPFIND is one of the methods for which the header counts for all members. The request is sent without it and
     * with `F`, as in the example. The other two resources must have their properties as usual.
     */
    @Test
    fun `8_1 the example of PROPFIND on a collection`() = webDavTest {
        createExample()
        for (headers in listOf(emptyArray(), arrayOf("Apply-To-Redirect-Ref" to "F"))) {
            val body = """<?xml version="1.0" ?>
                <D:propfind xmlns:D="DAV:">
                  <D:prop xmlns:J="http://example.com/jsprops/">
                    <D:resourcetype/>
                    <J:keywords/>
                  </D:prop>
                </D:propfind>"""
            val depth = "Depth" to "infinity"
            val result = multiStatus(request("PROPFIND", "/MyCollection/", depth, *headers, body = body))
            assertEquals(3, result.hrefs.size)
            assertEquals("HTTP/1.1 302 Found", result.status("/MyCollection/nunavut"))
            assertEquals("http://example.ca/art/inuit/", result.location("/MyCollection/nunavut"))
            assertEquals(emptyMap(), result.properties("/MyCollection/nunavut"))
            assertEquals("", result.value("/MyCollection/diary.html", "resourcetype"))
            assertNull(result.location("/MyCollection/diary.html"))
        }
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc4437.html#section-8.2):
     *
     * > Since the "Apply-To-Redirect-Ref: T" header is present, the response shows the properties of the redirect
     * > reference resource in the collection rather than reporting a 302 status.
     *
     * It is the same collection as in [section 8.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-8.1). The
     * reference has its type, target and lifetime. The other two have no target and no lifetime, which must be reported
     * with 404.
     */
    @Test
    fun `8_2 the example of PROPFIND with Apply-To-Redirect-Ref T`() = webDavTest {
        createExample()
        val result = references("/MyCollection/", "infinity")
        val missing = setOf(davName("reftarget"), davName("redirect-lifetime"))
        for (path in listOf("/MyCollection/", "/MyCollection/diary.html")) {
            assertEquals(setOf(davName("resourcetype")), result.properties(path).keys)
            assertEquals(missing, result.properties(path, 404).keys)
        }
        val reference = result.properties("/MyCollection/nunavut")
        assertEquals("redirectref", reference[davName("resourcetype")]!!.firstChild.localName)
        assertEquals("http://example.ca/art/inuit/", reference[davName("reftarget")].target())
        assertEquals("temporary", reference[davName("redirect-lifetime")]!!.firstChild.localName)
    }

    /**
     * The collection from the examples in [section 8.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-8.1) and
     * [section 8.2](https://www.rfc-editor.org/rfc/rfc4437.html#section-8.2), with a file and a reference.
     */
    private suspend fun WebDavTestScope.createExample() {
        send("MKCOL", "/MyCollection/")
        send("PUT", "/MyCollection/diary.html", "x")
        redirect("/MyCollection/nunavut", "http://example.ca/art/inuit/")
    }

    /**
     * [Section 13.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-13.1):
     *
     * > It can be either DAV:permanent (HTTP status 301) or DAV:temporary (HTTP status 302).
     *
     * The example only has a temporary one. In a listing, the status must depend on the lifetime in the same way as for
     * a single request. The target is relative here, but has to be a complete URL in `location`.
     */
    @Test
    fun `8 a permanent redirect in a collection gets 301`() = webDavTest {
        redirect("/ref", "target", "permanent")
        val result = multiStatus(request("PROPFIND", "/", "Depth" to "1"))
        assertEquals("HTTP/1.1 301 Moved Permanently", result.status("/ref"))
        assertEquals("http://example.com/target", result.location("/ref"))
    }

    /**
     * [Section 9](https://www.rfc-editor.org/rfc/rfc4437.html#section-9):
     *
     * > Operations on targets of redirect reference resources have no effect on the reference resource.
     *
     * The target is changed, moved away and deleted. The reference must lead to the same URL each time, even if nothing
     * is there any more. A hard link would follow the file instead, and is tested in `standards/rfc5842`.
     */
    @Test
    fun `9 operations on the target do not affect the reference`() = webDavTest {
        send("PUT", "/target", "x")
        redirect("/ref", "/target")
        for (change in listOf<suspend () -> Unit>(
            { send("PUT", "/target", "y") },
            { transfer("MOVE", "/target", "/moved") },
            { send("DELETE", "/moved") },
        )) {
            change()
            assertEquals("http://example.com/target", location("/ref"))
        }
    }

    /**
     * [Section 10.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-10.1):
     *
     * > The href is itself a relative reference, which resolves to http://example.com/geog/stats.html. This is the base
     * > URI for resolving the relative reference in reftarget. The absolute URI of reftarget is
     * > http://example.com/geog/statistics/population/1997.html.
     *
     * The property must have the target as it was given, for the client to resolve. In `Location`, and in the
     * `location` of a listing, the server has to do it. The address in both must be the one that the RFC names.
     */
    @Test
    fun `10_1 the example of a relative reference`() = webDavTest {
        send("MKCOL", "/geog/")
        redirect("/geog/stats.html", "statistics/population/1997.html")
        val reference = references("/geog/", "1").properties("/geog/stats.html")
        assertEquals("statistics/population/1997.html", reference[davName("reftarget")].target())
        val absolute = "http://example.com/geog/statistics/population/1997.html"
        assertEquals(absolute, location("/geog/stats.html"))
        assertEquals(absolute, multiStatus(request("PROPFIND", "/geog/", "Depth" to "1")).location("/geog/stats.html"))
    }

    /**
     * [Section 10](https://www.rfc-editor.org/rfc/rfc4437.html#section-10):
     *
     * > the base URI to be used for resolving it to absolute form is the URI used in the HTTP message to identify the
     * > redirect reference resource to which the DAV:reftarget property belongs.
     *
     * These are the examples of RFC 3986 §5.4, which exist for testing this. The base there is `http://a/b/c/d;p?q`,
     * and the reference is at that path. It has no query here, because kdav passes on the query of a request. So the
     * empty reference and `#s` have results without `?q`.
     */
    @Test
    fun `10 relative references are resolved as in RFC 3986`() = webDavTest {
        for (path in listOf("/b/", "/b/c/")) send("MKCOL", path)
        val examples = mapOf(
            "g:h" to "g:h", "g" to "http://a/b/c/g", "./g" to "http://a/b/c/g", "g/" to "http://a/b/c/g/",
            "/g" to "http://a/g", "//g" to "http://g", "?y" to "http://a/b/c/d;p?y", "g?y" to "http://a/b/c/g?y",
            "#s" to "http://a/b/c/d;p#s", "g#s" to "http://a/b/c/g#s", "g?y#s" to "http://a/b/c/g?y#s",
            ";x" to "http://a/b/c/;x", "g;x" to "http://a/b/c/g;x", "g;x?y#s" to "http://a/b/c/g;x?y#s",
            "" to "http://a/b/c/d;p", "." to "http://a/b/c/", "./" to "http://a/b/c/", ".." to "http://a/b/",
            "../" to "http://a/b/", "../g" to "http://a/b/g", "../.." to "http://a/", "../../" to "http://a/",
            "../../g" to "http://a/g", "../../../g" to "http://a/g", "../../../../g" to "http://a/g",
            "/./g" to "http://a/g", "/../g" to "http://a/g", "g." to "http://a/b/c/g.", ".g" to "http://a/b/c/.g",
            "g.." to "http://a/b/c/g..", "..g" to "http://a/b/c/..g", "./../g" to "http://a/b/g",
            "./g/." to "http://a/b/c/g/", "g/./h" to "http://a/b/c/g/h", "g/../h" to "http://a/b/c/h",
            "g;x=1/./y" to "http://a/b/c/g;x=1/y", "g;x=1/../y" to "http://a/b/c/y",
            "g?y/./x" to "http://a/b/c/g?y/./x", "g?y/../x" to "http://a/b/c/g?y/../x",
            "g#s/./x" to "http://a/b/c/g#s/./x", "g#s/../x" to "http://a/b/c/g#s/../x", "http:g" to "http:g",
        )
        redirect("/b/c/d;p", "x")
        for ((reference, uri) in examples) {
            val update = changeRedirect("UPDATEREDIRECTREF", "/b/c/d;p", reference, null, toReference)
            assertEquals(200, update.status.value, reference)
            val response = request("GET", "/b/c/d;p", "Host" to "a")
            assertEquals(uri, response.headers["Location"], reference)
            assertEquals(reference, response.headers["Redirect-Ref"].orEmpty(), reference)
        }
    }

    /**
     * [Section 11](https://www.rfc-editor.org/rfc/rfc4437.html#section-11):
     *
     * > In this case, the client must follow up three separate 3xx responses before finally reaching the target
     * > resource.
     *
     * A path can lead through a reference, like through a folder that has been moved. The server resolves only the
     * leftmost one in each answer, and the client comes back with the new URL. Each of the three steps must be the one
     * from the RFC, and the last URL must have the file.
     */
    @Test
    fun `11 the example of a path with several references`() = webDavTest {
        for (path in listOf("/a/", "/b/", "/c/")) send("MKCOL", path)
        send("PUT", "/c/d.html", "found")
        redirect("/x", "/a/")
        redirect("/a/y", "/b/")
        redirect("/b/z.html", "/c/d.html")
        val steps = listOf("/x/y/z.html", "/a/y/z.html", "/b/z.html", "/c/d.html")
        for ((from, to) in steps.zipWithNext()) assertEquals("http://example.com$to", location(from))
        assertEquals("found", text(steps.last()))
    }

    /**
     * [Section 11](https://www.rfc-editor.org/rfc/rfc4437.html#section-11):
     *
     * > The remainder of the Request-URI is concatenated to this path.
     *
     * [Section 11](https://www.rfc-editor.org/rfc/rfc4437.html#section-11):
     *
     * > If the DAV:reftarget property ends with a "/" and the remainder of the Request-URI is non-empty (and therefore
     * > must begin with a "/"), the final "/" in the DAV:reftarget property is dropped before the remainder of the
     * > Request-URI is appended.
     *
     * Two references lead to the same place, one with a slash at the end and one without. The result must be the same
     * for both. The rest of the path must arrive exactly as it was sent: an escaped slash must stay escaped, two
     * slashes must stay two, and the query must come along.
     */
    @Test
    fun `11 the rest of the Request-URI follows the target`() = webDavTest("/dav") {
        redirect("/dav/plain", "http://example.ca/art")
        redirect("/dav/slash", "http://example.ca/art/")
        for (name in listOf("plain", "slash")) {
            for (rest in listOf("/", "/a/b", "/a/b/", "/a%20%2F?x=%20y", "/?x=y", "//a", "/%2F/")) {
                assertEquals("http://example.ca/art$rest", location("/dav/$name$rest"), "$name $rest")
            }
        }
        assertEquals("http://example.ca/art?x=y", location("/dav/plain?x=y"))
        assertEquals("http://example.ca/art/?x=y", location("/dav/slash?x=y"))
        assertEquals("http://example.ca/art/", request("GET", "/dav/slash/a").headers["Redirect-Ref"])
    }

    /**
     * [Section 11](https://www.rfc-editor.org/rfc/rfc4437.html#section-11):
     *
     * > If any segment in a Request-URI identifies a redirect reference resource, the response SHOULD be a 3xx.
     *
     * `Apply-To-Redirect-Ref: T` makes no difference here. The request is for something beneath the reference, and a
     * reference has no members, so there is nothing else that it could apply to.
     */
    @Test
    fun `11 every request beneath a reference is redirected`() = webDavTest {
        redirect("/ref", "/target")
        for (method in everyMethod) for (header in listOf("T", "F")) {
            // The reference is not what the request is for, so the header does not count.
            val response = request(method, "/ref/a", "Apply-To-Redirect-Ref" to header, "Destination" to "/new")
            assertEquals(302, response.status.value, method)
            assertEquals("http://example.com/target/a", response.headers["Location"], method)
        }
    }

    /**
     * [Section 12.2](https://www.rfc-editor.org/rfc/rfc4437.html#section-12.2):
     *
     * > If the Apply-To-Redirect-Ref header is used on a request to any other sort of resource besides a redirect
     * > reference resource, the server MUST ignore it.
     *
     * So a client that knows about references can send the header with every request. Files, collections and URLs
     * without a resource must give the usual answers.
     */
    @Test
    fun `12_2 Apply-To-Redirect-Ref is ignored for other resources`() = webDavTest {
        for (value in listOf("T", "F")) {
            val header = "Apply-To-Redirect-Ref" to value
            assertEquals(201, request("PUT", "/a", header, body = "x").status.value)
            assertEquals(200, request("GET", "/a", header).status.value)
            assertEquals(404, request("GET", "/unmapped", header).status.value)
            assertEquals(207, request("PROPFIND", "/", header).status.value)
            assertEquals(204, request("DELETE", "/a", header).status.value)
        }
    }

    /**
     * [Section 13](https://www.rfc-editor.org/rfc/rfc4437.html#section-13):
     *
     * > The properties defined below are REQUIRED on redirect reference resources. A PROPFIND/allprop request SHOULD
     * > NOT return any of the properties defined in this document.
     *
     * `propname` must list both, so they are there.
     */
    @Test
    fun `13 allprop leaves the properties out`() = webDavTest {
        redirect("/ref", "/target")
        val names = setOf("reftarget", "redirect-lifetime").map { davName(it) }.toSet()
        val all = multiStatus(request("PROPFIND", "/ref", "Depth" to "0", toReference))
        assertEquals(emptySet(), all.properties("/ref").keys intersect names)
        val body = "<propfind xmlns='DAV:'><propname/></propfind>"
        val named = multiStatus(request("PROPFIND", "/ref", "Depth" to "0", toReference, body = body))
        assertEquals(names, named.properties("/ref").keys intersect names)
    }

    /**
     * [Section 13.2](https://www.rfc-editor.org/rfc/rfc4437.html#section-13.2):
     *
     * > This is a read-only property after its initial creation.
     *
     * PROPPATCH cannot change the target or the lifetime. UPDATEREDIRECTREF is there for that. The redirect must be the
     * same afterwards.
     */
    @Test
    fun `13_1 and 13_2 the properties are protected`() = webDavTest {
        redirect("/ref", "/target")
        for (property in listOf(
            "<reftarget><href>/x</href></reftarget>",
            "<redirect-lifetime><permanent/></redirect-lifetime>",
        )) {
            val body = "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>"
            val result = multiStatus(request("PROPPATCH", "/ref", toReference, body = body))
            assertEquals(1, result.properties("/ref", 403).size)
        }
        assertEquals(302, request("GET", "/ref").status.value)
        assertEquals("http://example.com/target", location("/ref"))
    }

    /**
     * [Section 16](https://www.rfc-editor.org/rfc/rfc4437.html#section-16):
     *
     * > its response to an OPTIONS request may indicate that it does, by listing the new redirectrefs compliance class
     * > in the DAV header and by listing the MKREDIRECTREF method as one it supports.
     *
     * MKREDIRECTREF only works where nothing exists, and UPDATEREDIRECTREF only on a reference. So each must be in
     * `Allow` in that place and nowhere else, as RFC 9110 demands of this header
     * ([RFC 9110 section 10.2.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.2.1)). The compliance class is
     * a statement about the server and is the same everywhere.
     */
    @Test
    fun `16 OPTIONS advertises redirectrefs and the methods`() = webDavTest {
        send("MKCOL", "/c/")
        redirect("/ref", "/target")
        for (path in listOf("/", "/c/", "/unmapped", "/ref")) {
            val headers = request("OPTIONS", path, toReference).headers
            assertTrue("redirectrefs" in headers["DAV"]!!.split(", "), path)
            val allowed = headers["Allow"]!!.split(", ")
            assertEquals(path == "/unmapped", "MKREDIRECTREF" in allowed, path)
            assertEquals(path == "/ref", "UPDATEREDIRECTREF" in allowed, path)
        }
    }
}
