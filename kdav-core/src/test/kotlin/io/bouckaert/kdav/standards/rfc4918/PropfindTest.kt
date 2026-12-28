package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.namesRoot
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import javax.xml.namespace.QName
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * PROPFIND, which reads properties and lists collections (RFC 4918
 * [section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1)).
 *
 * This is the method behind every file manager: opening a folder is a PROPFIND with `Depth: 1`. The tests go through
 * the depths, then the kinds of question that a body can ask, then bodies that are wrong or hostile, and end with the
 * URLs in the answers. What the properties mean is in [LivePropertyTest] and [ProppatchTest].
 */
class PropfindTest {
    /**
     * Everything that [createTree] makes, including the root, in alphabetical order. The collections are those that end
     * in a slash.
     */
    private val tree = listOf("/", "/a", "/c/", "/c/b", "/c/d/", "/c/d/e")

    /** Creates files and collections on three levels, so that each depth gives a different result. */
    private suspend fun WebDavTestScope.createTree() =
        tree.drop(1).forEach { if (it.endsWith("/")) send("MKCOL", it) else send("PUT", it, "x") }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > Servers MUST support "0" and "1" depth requests on WebDAV-compliant resources
     *
     * [Section 10.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.2):
     *
     * > indicate whether the method is to be applied only to the resource ("Depth: 0")
     *
     * The root has members, but the answer must have only the root. Clients use this to look at a folder without paying
     * for a listing.
     */
    @Test
    fun `9_1 Depth 0 covers only the resource`() = webDavTest {
        createTree()
        assertEquals(listOf("/"), propfind("/", "0").hrefs)
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > the 'multistatus' XML element for a collection resource MUST include a 'response' XML element for each member
     * > URL of the collection, to whatever depth was requested.
     *
     * [Section 10.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.2):
     *
     * > to the resource and its internal members only ("Depth: 1")
     *
     * The answer has the root itself and its two direct members. What is in `/c/` must be missing. The order is not
     * checked, because the RFC says it has no meaning.
     */
    @Test
    fun `9_1 Depth 1 covers the resource and its members`() = webDavTest {
        createTree()
        assertEquals(setOf("/", "/a", "/c/"), propfind("/", "1").hrefs.toSet())
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > SHOULD support "infinity" requests. In practice, support for infinite-depth requests MAY be disabled
     *
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > Servers SHOULD treat a request without a Depth header as if a "Depth: infinity" header was included.
     *
     * kdav supports it, so all three levels are listed. `Infinity` with a capital letter means the same, because
     * literal strings in the grammar of HTTP headers do not depend on case. The third request has no `Depth` at all and
     * must give the same result.
     */
    @Test
    fun `9_1 Depth infinity covers everything and is the default`() = webDavTest {
        createTree()
        for (depth in listOf("infinity", "Infinity", null)) {
            assertEquals(tree, propfind("/", depth).hrefs.sorted())
        }
    }

    /**
     * [Section 10.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.2):
     *
     * > Depth = "Depth" ":" ("0" | "1" | "infinity")
     *
     * There is no depth of 2. A server that treated it as some other depth would return too much or too little, and the
     * client could not tell. So the answer is 400.
     */
    @Test
    fun `10_2 an invalid Depth is a bad request`() = webDavTest {
        assertEquals(HttpStatusCode.BadRequest, send("PROPFIND", "/") { headers["Depth"] = "2" }.status)
    }

    /**
     * [RFC 9110 section 15.5.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.5):
     *
     * > the origin server did not find a current representation for the target resource
     *
     * The status is that of the whole answer. It is not a 207 with a 404 inside, which would be about a single property
     * or member. Clients send this request to find out whether something exists, for example before they create it.
     */
    @Test
    fun `9_1 an unmapped URL is 404`() = webDavTest {
        assertEquals(HttpStatusCode.NotFound, send("PROPFIND", "/missing").status)
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > A request to retrieve the value of a property that does not exist is an error and MUST be noted with a
     * > 'response' XML element that contains a 404 (Not Found) status value.
     *
     * Three properties are requested by name: one that the file has, one in a foreign namespace, and one in no
     * namespace at all. The first must come with its value and 200. The other two must be listed with 404, under
     * exactly the names in the request: a client matches them up by namespace and name, and `none` without a namespace
     * is not the same as `DAV:none`.
     */
    @Test
    fun `9_1 prop returns named properties and reports missing ones as 404`() = webDavTest {
        send("PUT", "/a", "hello")
        val body = """<propfind xmlns="DAV:"><prop><getcontentlength/><x:nope xmlns:x="urn:x"/><none xmlns=""/></prop></propfind>"""
        val result = propfind("/a", body = body)
        assertEquals(setOf(davName("getcontentlength")), result.properties("/a").keys)
        assertEquals("5", result.value("/a", "getcontentlength"))
        assertEquals(
            setOf(QName("urn:x", "nope"), QName("none")),
            result.properties("/a", 404).keys,
        )
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > An empty PROPFIND request body MUST be treated as if it were an 'allprop' request.
     *
     * Windows always asks this way. Both requests must return the same properties, `getetag` among them. There must be
     * nothing with 404, because the client did not name any property that could be missing.
     */
    @Test
    fun `9_1 an empty body is treated as allprop`() = webDavTest {
        send("PUT", "/a", "x")
        val allprop = propfind("/a", body = """<D:propfind xmlns:D="DAV:"><D:allprop/></D:propfind>""")
        assertEquals(allprop.properties("/a").keys, propfind("/a").properties("/a").keys)
        assertContains(allprop.properties("/a").keys, davName("getetag"))
        assertEquals(emptyMap(), allprop.properties("/a", 404))
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > the 'include' element can be used with 'allprop' to instruct the server to also include additional live
     * > properties that may not have been returned otherwise
     *
     * The requested property does not exist, so it must be reported with 404 as it would be in a `prop` element, while
     * everything from `allprop` is still there. That shows that `include` is not simply ignored.
     */
    @Test
    fun `9_1 include adds to allprop`() = webDavTest {
        val body = """<D:propfind xmlns:D="DAV:"><D:allprop/><D:include><D:nope/></D:include></D:propfind>"""
        val result = propfind("/", body = body)
        assertContains(result.properties("/").keys, davName("resourcetype"))
        assertEquals(setOf(davName("nope")), result.properties("/", 404).keys)
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > Request a list of names of all the properties defined on the resource, by using the 'propname' element.
     *
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > Instead, WebDAV clients can use propname requests to discover what live properties exist, and request named
     * > properties when retrieving values.
     *
     * `propname` must name everything that `allprop` returns, and also the properties that it leaves out. These come
     * from other RFCs (3253, 3744, 5323, 5397 and 5842), each of which says that `allprop` should not return them
     * because they are long or slow to work out. The last two are not in any RFC: `executable` is Apache's, and `name`
     * is kdav's own. The list in the test is complete, so a new property has to be added here on purpose. All elements
     * must be empty: values were not requested.
     */
    @Test
    fun `9_1 propname returns names without values`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/a", body = """<D:propfind xmlns:D="DAV:"><D:propname/></D:propfind>""")
        // Other RFCs keep these out of allprop, and kdav does the same with the ones that are in none.
        val expected = propfind("/a").properties("/a").keys +
            listOf(
                "supported-live-property-set", "supported-method-set", "supported-report-set", "current-user-principal",
                "resource-id", "owner", "group", "supported-privilege-set", "current-user-privilege-set", "acl",
                "acl-restrictions", "inherited-acl-set", "principal-collection-set",
                "supported-query-grammar-set",
            ).map { davName(it) } + QName("http://apache.org/dav/props/", "executable") +
            QName("tag:bouckaert.io,2026:kdav", "name") + QName("tag:bouckaert.io,2026:kdav", "modified")
        assertEquals(expected, result.properties("/a").keys)
        assertTrue(result.properties("/a").values.all { !it.hasChildNodes() })
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.2):
     *
     * > If a server receives XML that is not well-formed, then the server MUST reject the entire request with a 400
     * > (Bad Request).
     *
     * The bodies are, in this order:
     *
     * - cut off before the end
     * - with a prefix that is not declared, which breaks the rules of XML namespaces
     * - well-formed, but with another element than PROPFIND uses
     * - a `propfind` that asks for nothing
     * - a `propfind` that asks for two things that exclude each other
     *
     * The last three are well-formed. The RFC allows but does not require refusing them. kdav does, because any answer
     * would be a guess at what the client wanted.
     */
    @Test
    fun `8_2 a malformed or invalid body is a bad request`() = webDavTest {
        val bodies = listOf(
            "<D:propfind xmlns:D='DAV:'>",
            "<D:propfind/>", // undeclared prefix
            "<D:other xmlns:D='DAV:'/>",
            "<D:propfind xmlns:D='DAV:'/>",
            "<D:propfind xmlns:D='DAV:'><D:propname/><D:allprop/></D:propfind>",
        )
        for (body in bodies) assertEquals(HttpStatusCode.BadRequest, send("PROPFIND", "/", body).status, body)
    }

    /**
     * [Section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17):
     *
     * > clients and servers MUST process received XML documents as if unexpected elements and attributes (and all
     * > children of unrecognized elements) were not there.
     *
     * The body has an unknown attribute, and an unknown element with a `propname` in it. That `propname` does not
     * count, because its parent is ignored with everything in it. If the server looked at it, the body would ask for
     * two things at once and be refused. Only the `prop` after it is left, so only `resourcetype` must be returned.
     */
    @Test
    fun `17 unexpected elements and attributes are ignored`() = webDavTest {
        val body = """<D:propfind xmlns:D="DAV:" x="y"><E:extra xmlns:E="urn:e"><D:propname/></E:extra><D:prop><D:resourcetype/></D:prop></D:propfind>"""
        assertEquals(setOf(davName("resourcetype")), propfind("/", body = body).properties("/").keys)
    }

    /**
     * [Section 20.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-20.6):
     *
     * > If a server chooses not to handle external XML entities, it SHOULD respond to requests containing external
     * > entities with the 'no-external-entities' condition code.
     *
     * The body declares an entity that stands for the file `/etc/passwd` on the server, and uses it. This is a
     * well-known attack (XXE): a parser that follows the reference puts the file into the document, and the answer can
     * then reveal it. kdav refuses with 403 and the condition from the RFC. That is better than a plain 400, because
     * the client is told what it must leave out.
     */
    @Test
    fun `20_6 external entities are refused with no-external-entities`() = webDavTest {
        val body = """<!DOCTYPE p [<!ENTITY e SYSTEM "file:///etc/passwd">]><D:propfind xmlns:D="DAV:"><D:prop>&e;</D:prop></D:propfind>"""
        val response = send("PROPFIND", "/", body)
        assertEquals(HttpStatusCode.Forbidden, response.status)
        val error = parseXml(response.bodyAsText().toByteArray())
        assertEquals("error", error.localName)
        assertEquals("no-external-entities", error.firstChild.localName)
    }

    /**
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-5.2):
     *
     * > the server MAY handle the request as if the trailing slash were present. In this case, it SHOULD return a
     * > Content-Location header in the response, pointing to the URL ending with the "/".
     *
     * The collection is requested as `/c`. The `Content-Location` says what the answer is really about, so that the
     * client can use the right URL as the base for relative ones. The `href` in the body must have the slash too:
     * [section 8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.3) says that identifiers for collections
     * should end in one.
     */
    @Test
    fun `5_2 a collection URL without its slash works and returns Content-Location`() = webDavTest {
        send("MKCOL", "/c")
        assertEquals("/c/", send("PROPFIND", "/c") { headers["Depth"] = "0" }.headers["Content-Location"])
        assertEquals(listOf("/c/"), propfind("/c").hrefs)
    }

    /**
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-5.2):
     *
     * > A server may implement case-insensitive URLs, thus "/col/a" and "/col/A" identify the same resource, yet only
     * > either "a" or "A" is reported upon listing the members of "/col". In cases where a server treats a set of
     * > segments as equivalent, the server MUST expose only one preferred segment per mapping, consistently chosen, in
     * > PROPFIND responses.
     *
     * This server is on a dataset of ZFS that finds a file with an `ü` in its name also by a `u` with two dots after
     * it, which macOS uses. The preferred name is the one that the file was made with. That does not change when
     * somebody uses the other, or a client that compares the URLs would think that there are two files.
     */
    @Test
    fun `5_2 a file with several URLs is reported under one`() = webDavTest(dataset = namesRoot) {
        val (short, long) = listOf("/%C3%BC", "/u%CC%88")
        for ((name, other) in listOf(short to long, long to short)) {
            assertEquals(201, status("PUT", name, body = "x"))
            assertEquals(204, status("PUT", other, body = "y"))
            assertEquals("y", text(name))
            assertEquals(listOf("/", name), propfind("/", "1").hrefs)
            assertEquals(204, status("DELETE", other))
        }
    }

    /**
     * [Section 8.3.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.3.1):
     *
     * > even though the server may be storing the member resource internally as 'a test', it has to be percent-encoded
     * > when used inside a URI reference ... Also note that a legal URI may still contain characters that need to be
     * > escaped within XML character data, such as the ampersand character.
     *
     * The files are created directly in the directory, with names that would each break something if they were not
     * escaped: a space, a letter outside ASCII, a percent sign, characters that XML reserves, and the ones that end the
     * path of a URL. `+` and `;` need no escaping, but some programs decode a `+` as a space.
     *
     * Each file has its own name as its content. The test then requests every `href` just as it was received, and must
     * get all of the names back. So it does not matter which characters the server escapes, as long as the URLs work.
     */
    @Test
    fun `8_3 hrefs are percent-encoded and usable as request URLs`() = webDavTest {
        val names = listOf("a b", "ü", "50%", "x&y<z>", "q?r#s", "a+b;c")
        for (name in names) directory.resolve(name).writeText(name)
        val hrefs = propfind("/", "1").hrefs - "/"
        assertEquals(names.size, hrefs.size)
        assertEquals(names.toSet(), hrefs.map { send("GET", it).bodyAsText() }.toSet())
    }
}
