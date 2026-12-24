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

/** How requests treat a redirect reference. */
class RedirectTest {
    private val host = "Host" to "example.com"
    private val toReference = "Apply-To-Redirect-Ref" to "T"
    private val everyMethod = listOf(
        "OPTIONS", "GET", "HEAD", "PUT", "POST", "DELETE", "MKCOL", "PROPFIND", "PROPPATCH", "COPY", "MOVE", "LOCK",
        "UNLOCK", "BIND", "UNBIND", "REBIND", "MKREDIRECTREF", "UPDATEREDIRECTREF",
    )
    private val referenceProperties =
        "<propfind xmlns='DAV:'><prop><resourcetype/><reftarget/><redirect-lifetime/></prop></propfind>"

    private suspend fun WebDavTestScope.request(
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String? = null,
    ): HttpResponse = send(method, path, body) {
        for ((name, value) in listOf(host) + headers) this.headers[name] = value
    }

    private suspend fun WebDavTestScope.location(path: String): String? = request("GET", path).headers["Location"]

    private suspend fun WebDavTestScope.references(path: String, depth: String = "0") =
        multiStatus(request("PROPFIND", path, "Depth" to depth, toReference, body = referenceProperties))

    private fun Element?.target() = this?.firstChild?.textContent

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

    @Test
    fun `5 GET and PUT with Apply-To-Redirect-Ref T are forbidden`() = webDavTest {
        redirect("/ref", "/target")
        for (method in listOf("GET", "HEAD", "PUT")) {
            assertEquals(403, request(method, "/ref", toReference, body = "x".takeIf { method == "PUT" }).status.value)
        }
        assertEquals("http://example.com/target", location("/ref"))
    }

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

    private suspend fun WebDavTestScope.createExample() {
        send("MKCOL", "/MyCollection/")
        send("PUT", "/MyCollection/diary.html", "x")
        redirect("/MyCollection/nunavut", "http://example.ca/art/inuit/")
    }

    @Test
    fun `8 a permanent redirect in a collection gets 301`() = webDavTest {
        redirect("/ref", "target", "permanent")
        val result = multiStatus(request("PROPFIND", "/", "Depth" to "1"))
        assertEquals("HTTP/1.1 301 Moved Permanently", result.status("/ref"))
        assertEquals("http://example.com/target", result.location("/ref"))
    }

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

    /** The examples of RFC 3986 section 5.4, which RFC 4437 refers to. The base has no query, unlike there. */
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
