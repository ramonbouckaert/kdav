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

/** The SEARCH method, and how clients find out about it (RFC 5323 sections 2 and 3). */
class SearchMethodTest {
    private suspend fun WebDavTestScope.createTree() {
        for (path in listOf("/c", "/c/d")) send("MKCOL", path)
        for (path in listOf("/a", "/c/b", "/c/d/e")) send("PUT", path, "x")
    }

    @Test
    fun `2_2_2 a body in either XML type is processed`() = webDavTest {
        for (type in listOf("text/xml", "application/xml", "application/xml; charset=utf-8")) {
            val response = send("SEARCH", "/", searchBody()) { contentType(ContentType.parse(type)) }
            assertEquals(207, response.status.value, type)
        }
    }

    @Test
    fun `2_2_2 the body must be a query or ask for a schema`() = webDavTest {
        val query = searchBody()
        for (body in listOf("", "x", "<searchrequest xmlns='DAV:'/>", query.replace("searchrequest", "propfind"),
            query.replace("searchrequest", "x:searchrequest"),
            query.replace("</basicsearch>", "</basicsearch><basicsearch/>"))) {
            assertEquals(400, requestSearch(body).status.value, body)
        }
    }

    @Test
    fun `2_2_2 the search grammar must be supported`() = webDavTest {
        for (root in listOf("searchrequest", "query-schema-discovery")) {
            val response = requestSearch("<$root xmlns='DAV:'><sql xmlns='urn:x'>SELECT</sql></$root>")
            assertEquals(403, response.status.value)
            assertEquals("search-grammar-supported", error(response).first)
        }
    }

    @Test
    fun `2_2_2 several scopes`() = webDavTest {
        createTree()
        val result = search(searchBody(scopes = scope("/c/d/") + scope("/a", "0")))
        assertEquals(listOf("/a", "/c/d/", "/c/d/e"), result.hrefs.sorted())
        // There has to be one response for each resource, even if the scopes overlap.
        val overlapping = search(searchBody(scopes = scope("/c/d/e", "0") + scope("/c/") + scope("/c/d/", "1")))
        assertEquals(listOf("/c/", "/c/b", "/c/d/", "/c/d/e"), overlapping.hrefs.sorted())
    }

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

    @Test
    fun `2_3 the result can be empty`() = webDavTest {
        createTree()
        assertEquals(emptyList(), found("<is-defined><prop><x:x/></prop></is-defined>"))
    }

    @Test
    fun `2_3 the result should not be cached`() = webDavTest {
        assertEquals("no-store", requestSearch(searchBody()).headers["Cache-Control"])
    }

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

    @Test
    fun `2_4 a search that fails has an error status`() = webDavTest {
        assertEquals(404, requestSearch(searchBody(), "/missing").status.value)
        assertEquals(400, requestSearch(searchBody("<eq/>")).status.value)
    }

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

    @Test
    fun `3_3 the property is protected`() = webDavTest {
        val result = setProperty("/", "<supported-query-grammar-set/>")
        assertEquals(davName("cannot-modify-protected-property"), result.condition("/", 403))
    }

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

    @Test
    fun `7_1 external entities are refused`() = webDavTest {
        val body = "<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/passwd'>]>" + searchBody(compare("eq", "&e;"))
        val response = requestSearch(body)
        assertEquals(403, response.status.value)
        assertContains(response.bodyAsText(), "no-external-entities")
    }
}
