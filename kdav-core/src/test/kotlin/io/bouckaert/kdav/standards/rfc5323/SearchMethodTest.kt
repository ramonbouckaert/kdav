package io.bouckaert.kdav.standards.rfc5323

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.compare
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.found
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.property
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.requestSearch
import io.bouckaert.kdav.scope
import io.bouckaert.kdav.search
import io.bouckaert.kdav.searchBody
import io.bouckaert.kdav.setProperty
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The method SEARCH, and how clients find out about it (RFC 5323
 * [section 2](https://www.rfc-editor.org/rfc/rfc5323.html#section-2) and
 * [section 3](https://www.rfc-editor.org/rfc/rfc5323.html#section-3)).
 *
 * This is what counts for a search in any language. The one language that kdav has, `basicsearch`, is in
 * [BasicSearchTest], and what a client can find out about it in [SchemaDiscoveryTest].
 */
class SearchMethodTest {
    /** Creates the collections `/c/` and `/c/d/`, and one file on each of the three levels. */
    private suspend fun WebDavTestScope.createTree() {
        for (path in listOf("/c", "/c/d")) send("MKCOL", path)
        for (path in listOf("/a", "/c/b", "/c/d/e")) send("PUT", path, "x")
    }

    /**
     * [Section 2.2.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.2.2):
     *
     * > The server MUST process a text/xml or application/xml request body, and MAY process request bodies in other
     * > formats.
     *
     * The types mean the same, and clients use both. A charset after the type must not be a problem.
     */
    @Test
    fun `2_2_2 a body in either XML type is processed`() = webDavTest {
        for (type in listOf("text/xml", "application/xml", "application/xml; charset=utf-8")) {
            val response = send("SEARCH", "/", searchBody()) { contentType(ContentType.parse(type)) }
            assertEquals(207, response.status.value, type)
        }
    }

    /**
     * [Section 2.2.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.2.2):
     *
     * > If a request body with content type text/xml or application/xml is included, it MUST be either a
     * > DAV:searchrequest or a DAV:query-schema-discovery XML element. Its single child element identifies the query
     * > grammar.
     *
     * The bodies are empty, not XML, without a query, with another element around it, with the right name in the wrong
     * namespace, and with two queries. All get 400.
     */
    @Test
    fun `2_2_2 the body must be a query or ask for a schema`() = webDavTest {
        val query = searchBody()
        for (body in listOf("", "x", "<searchrequest xmlns='DAV:'/>", query.replace("searchrequest", "propfind"),
            query.replace("searchrequest", "x:searchrequest"),
            query.replace("</basicsearch>", "</basicsearch><basicsearch/>"))) {
            assertEquals(400, requestSearch(body).status.value, body)
        }
    }

    /**
     * [Section 2.2.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.2.2):
     *
     * > (DAV:search-grammar-supported): when an XML request body is present, the search grammar identified by the
     * > document element's child element must be a supported search grammar.
     *
     * A server may have any number of query languages, and a client may invent one. The one here does not exist, so
     * both kinds of requests get 403 with the condition code. A client can then try another language.
     */
    @Test
    fun `2_2_2 the search grammar must be supported`() = webDavTest {
        for (root in listOf("searchrequest", "query-schema-discovery")) {
            val response = requestSearch("<$root xmlns='DAV:'><sql xmlns='urn:x'>SELECT</sql></$root>")
            assertEquals(403, response.status.value)
            assertEquals("search-grammar-supported", error(response).first)
        }
    }

    /**
     * [Section 2.2.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.2.2):
     *
     * > (DAV:search-multiple-scope-supported): if the SEARCH request specified multiple scopes, the server MUST support
     * > this optional feature.
     *
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.3):
     *
     * > There MUST be one DAV:response for each resource that matched the search criteria.
     *
     * The first query searches in two places that have nothing in common. In the second, the scopes overlap, and one is
     * within another. Every resource must be in the result once, however many scopes it is in.
     */
    @Test
    fun `2_2_2 several scopes`() = webDavTest {
        createTree()
        val result = search(searchBody(scopes = scope("/c/d/") + scope("/a", "0")))
        assertEquals(listOf("/a", "/c/d/", "/c/d/e"), result.hrefs.sorted())
        // There has to be one response for each resource, even if the scopes overlap.
        val overlapping = search(searchBody(scopes = scope("/c/d/e", "0") + scope("/c/") + scope("/c/d/", "1")))
        assertEquals(listOf("/c/", "/c/b", "/c/d/", "/c/d/e"), overlapping.hrefs.sorted())
    }

    /**
     * [Section 2.2.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.2.2):
     *
     * > (DAV:search-scope-valid): the supplied search scope must be valid. There can be various reasons for a search
     * > scope to be invalid, including unsupported URI schemes and communication problems. Servers MAY add \[RFC4918\]
     * > compliant DAV:response elements as content to the condition element indicating the precise reason for the
     * > failure.
     *
     * One of the two scopes is good and the other is not: nothing is there, a file has a slash after its name, or it is
     * on another server, of another scheme, or no URL. The whole search is refused with 409, because the client would
     * otherwise not notice that a part is missing. The answer names the scope and has the reason as a status, as in the
     * example of [section 2.4.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.4.1). The status in it is a
     * choice of kdav.
     */
    @Test
    fun `2_2_2 the scopes must be valid`() = webDavTest {
        createTree()
        for ((href, status) in listOf(
            "/missing" to 404, "/a/" to 404, "http://other.example/" to 502, "ftp://localhost/" to 502,
            "mailto:somebody" to 502, "http://[" to 400,
        )) {
            val response = requestSearch(searchBody(scopes = scope("/c/") + scope(href)))
            assertEquals(409, response.status.value, href)
            assertEquals("search-scope-valid", error(response).first)
            // Section 2.4.1 has an example of this.
            val problem = parseXml(response.bodyAsBytes()).childElements.single().childElements.single()
            assertEquals(davName("response"), problem.qName)
            assertEquals(href, problem.childElements.first().textContent)
            assertContains(problem.childElements.last().textContent, "HTTP/1.1 $status ")
        }
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.3):
     *
     * > the response MUST use the WebDAV multistatus format (\[RFC4918\], Section 13).
     *
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.3):
     *
     * > For each such response, the DAV:href element contains the URI of the resource, and the response MUST include a
     * > DAV:propstat element.
     *
     * Each file has the ETag that GET sends, and 404 for the property that it does not have, as in a PROPFIND. A query
     * that asks for no property at all still gets a `propstat`, with nothing in it.
     */
    @Test
    fun `2_3 there is a response with properties for each resource that matches`() = webDavTest {
        createTree()
        val result = search(searchBody("<not><is-collection/></not>", select = "<prop><getetag/><x:x/></prop>"))
        assertEquals(listOf("/a", "/c/b", "/c/d/e"), result.hrefs.sorted())
        for (href in result.hrefs) {
            assertEquals(send("GET", href).headers["ETag"], result.value(href, "getetag"))
            assertEquals(listOf("x"), result.properties(href, 404).keys.map { it.localPart })
        }
        // A DAV:propstat is required even if it has nothing to say.
        val empty = search(searchBody(select = "<prop/>", scopes = scope("/a")))
        assertNull(empty.status("/a"))
        assertTrue(empty.properties("/a").isEmpty())
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.3):
     *
     * > Note: the WebDAV multistatus format requires at least one DAV:response child element. This specification
     * > relaxes that restriction so that empty results can be represented.
     *
     * A search that finds nothing has succeeded, so it must have 207 and not 404.
     */
    @Test
    fun `2_3 the result can be empty`() = webDavTest {
        createTree()
        assertEquals(emptyList(), found("<is-defined><prop><x:x/></prop></is-defined>"))
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.3):
     *
     * > The results of this method SHOULD NOT be cached.
     *
     * kdav says this in the header `Cache-Control`.
     */
    @Test
    fun `2_3 the result should not be cached`() = webDavTest {
        assertEquals("no-store", requestSearch(searchBody()).headers["Cache-Control"])
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.3):
     *
     * > Note that for each matching resource found, there may be multiple URIs within the search scope mapped to it. In
     * > this case, a server SHOULD report only one of these URIs. Clients can use the live property DAV:resource-id,
     * > defined in Section 3.1 of \[WEBDAV-BIND\] to identify possible duplicates.
     *
     * A file gets a second name with BIND (RFC 5842). The search must have three results with three different ids,
     * although there are four URLs. If only the second name is in the scope, it must be found by that.
     *
     * There is one more trap. The media type can come from the ending of the name, so a file may match by one name and
     * not by the other. Then kdav must report the one that matches.
     */
    @Test
    fun `2_3 a resource should be reported at only one of its URLs`() = webDavTest {
        createTree()
        bind("/c/", "other", "/a")
        val result = search(searchBody("<not><is-collection/></not>", select = "<prop><resource-id/></prop>"))
        assertEquals(3, result.hrefs.size)
        assertEquals(3, result.hrefs.map { result.value(it, "resource-id") }.toSet().size)
        assertEquals(listOf("/c/other"), search(searchBody(scopes = scope("/c/other"))).hrefs)
        // The type can depend on the name, and then the URL that matches is the one with that name.
        directory.resolve("image").writeText("x")
        bind("/c/", "image.gif", "/image")
        assertEquals(listOf("/c/image.gif"), found(compare("eq", "image/gif", property = "<getcontenttype/>")))
    }

    /**
     * [Section 2.3.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.3.1):
     *
     * > A server MAY limit the number of resources in a reply, for example, to limit the amount of resources expended
     * > in processing a query. If it does so, the reply MUST use status code 207, return a DAV:multistatus response
     * > body, and indicate a status of 507 (Insufficient Storage) for the search arbiter URI. It SHOULD include the
     * > partial results.
     *
     * [Section 2.3.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.3.1):
     *
     * > If partial results are included and the client requested an ordered result set in the original request, then
     * > any partial results that are returned MUST be ordered as the client directed.
     *
     * kdav must keep a result in memory to put it in order, so it has a limit of 100,000 for sorted results only. The
     * test does not create so many files. It uses a store that pretends that one file has 100,010 names. The result
     * must have the first 100,000 in the right order, and 507 for the URL of the request.
     */
    @Test
    fun `2_3_1 a truncated result says so, and is ordered`() {
        val count = 100_010
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                // One file that seems to have very many names.
                override suspend fun members(path: ResourcePath): List<Member> {
                    val file = store.members(path).single().resource
                    return (count downTo 1).map { Member("$it", file) }
                }

                override suspend fun find(path: ResourcePath) =
                    store.find(if (path.isRoot) path else ResourcePath(listOf("a")))
            }
        }
        webDavTest(wrap = wrap) {
            send("PUT", "/a", "x")
            val body = searchBody(
                "<not><is-collection/></not>",
                select = "<prop><getcontentlength/></prop>",
                order = "<order><prop><getcontentlength/></prop></order>",
            )
            val result = search(body)
            assertEquals("HTTP/1.1 507 Insufficient Storage", result.status("/"))
            assertEquals((count downTo 11).map { "/$it" }, result.hrefs - "/")
        }
    }

    /**
     * [Section 2.4](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.4):
     *
     * > If a SEARCH request could not be executed or the attempt to execute it resulted in an error, the server MUST
     * > indicate the failure with an appropriate status code
     *
     * Nothing is at the URL, or the query makes no sense.
     */
    @Test
    fun `2_4 a search that fails has an error status`() = webDavTest {
        assertEquals(404, requestSearch(searchBody(), "/missing").status.value)
        assertEquals(400, requestSearch(searchBody("<eq/>")).status.value)
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-3.1):
     *
     * > If a resource supports the SEARCH method, then the server MUST list SEARCH in the Allow header ... DASL servers
     * > MUST include the DASL header in the OPTIONS response. This header identifies the search grammars supported by
     * > that resource.
     *
     * This is how a client finds out that it can search at all. The method must then really work on each of these
     * resources, files included. Where nothing exists, neither header may promise it.
     */
    @Test
    fun `3_1 OPTIONS lists the method and the grammars`() = webDavTest {
        createTree()
        for (path in listOf("/", "/c/", "/a")) {
            val response = send("OPTIONS", path)
            assertContains(response.headers["Allow"]!!.split(", "), "SEARCH", path)
            assertEquals("<DAV:basicsearch>", response.headers["DASL"], path)
            assertEquals(207, requestSearch(searchBody(scopes = scope(path)), path).status.value, path)
        }
        val response = send("OPTIONS", "/missing")
        assertTrue("SEARCH" !in response.headers["Allow"]!!)
        assertNull(response.headers["DASL"])
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5323.html#section-3):
     *
     * > Servers supporting the WebDAV extensions \[RFC3253\] and/or \[RFC3744\] MUST also: o report SEARCH in the live
     * > property DAV:supported-method-set for all search arbiter resources, and o support the live property
     * > DAV:supported-query-grammar-set as defined in Section 3.3.
     *
     * kdav supports the second of these RFCs. The structure of the property is checked element by element.
     */
    @Test
    fun `3_3 the grammars are also a property, and the method is in supported-method-set`() = webDavTest {
        createTree()
        for (path in listOf("/", "/c/", "/a")) {
            val grammar = property(path, "supported-query-grammar-set").childElements.single()
            assertEquals(davName("supported-query-grammar"), grammar.qName)
            val names = grammar.childElements.single().also { assertEquals(davName("grammar"), it.qName) }
            assertEquals(davName("basicsearch"), names.childElements.single().qName)
            val methods = property(path, "supported-method-set").childElements.map { it.getAttribute("name") }
            assertContains(methods, "SEARCH")
        }
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-3.3):
     *
     * > DAV:supported-query-grammar-set (Protected)
     *
     * A protected property cannot be changed by a client, and the attempt has the condition code for that.
     */
    @Test
    fun `3_3 the property is protected`() = webDavTest {
        val result = setProperty("/", "<supported-query-grammar-set/>")
        assertEquals(davName("cannot-modify-protected-property"), result.condition("/", 403))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc5323.html#section-7):
     *
     * > A query MUST NOT allow clients to retrieve information that wouldn't have been available through the GET or
     * > PROPFIND methods in the first place. In particular: o Query constraints on WebDAV properties for which the
     * > client does not have read access need to be evaluated as if the property did not exist
     *
     * The user may not read one of the files. If a search for its length found it, the user could find out the length
     * by trying numbers, although PROPFIND does not show it.
     *
     * The file counts as one without properties. So a query for what does *not* have a length does find it, as the RFC
     * wants. It is then reported with 403 and the missing privilege, which is also what PROPFIND says.
     */
    @Test
    fun `7 a search reveals nothing about resources that the client may not read`() = webDavTest {
        createTree()
        val file = directory.resolve("a")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("-w-------"))
        val conditions = listOf(
            "<is-defined><prop><getcontentlength/></prop></is-defined>",
            compare("eq", "1", property = "<getcontentlength/>"),
            compare("gt", "0", property = "<getcontentlength/>"),
        )
        for (condition in conditions) {
            assertTrue("/a" !in found(condition), condition)
            assertContains(found(condition), "/c/b")
        }
        // They count as if they had no properties.
        val result = search(searchBody("<not>${conditions.first()}</not>", select = "<prop><getetag/></prop>"))
        assertEquals(listOf("getetag"), result.properties("/a", 403).keys.map { it.localPart })
        assertEquals(davName("need-privileges"), result.condition("/a", 403))
    }

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-7.1):
     *
     * > Therefore, implementers must be aware that external XML entities should be treated as untrustworthy.
     *
     * The query would compare a property with the content of a file on the server. kdav refuses every body with
     * external entities, with the condition code from RFC 4918.
     */
    @Test
    fun `7_1 external entities are refused`() = webDavTest {
        val body = "<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/passwd'>]>" + searchBody(compare("eq", "&e;"))
        val response = requestSearch(body)
        assertEquals(403, response.status.value)
        assertContains(response.bodyAsText(), "no-external-entities")
    }
}
