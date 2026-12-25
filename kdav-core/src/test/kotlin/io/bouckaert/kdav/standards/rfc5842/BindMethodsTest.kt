package io.bouckaert.kdav.standards.rfc5842

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.testRoot
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import java.nio.file.Files
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BindMethodsTest {
    private val adding = listOf("BIND", "REBIND")

    private suspend fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) if (path.endsWith("/")) send("MKCOL", path) else send("PUT", path, path)
    }

    private suspend fun WebDavTestScope.assertRefused(status: Int, condition: String, response: HttpResponse) {
        assertEquals(status, response.status.value, condition)
        assertEquals(setOf(condition), conditions(response))
    }

    /** Checks that nothing in the tree has changed. */
    private suspend fun WebDavTestScope.assertUnchanged(case: String, request: suspend () -> Unit) {
        suspend fun state() = propfind("/", "infinity").hrefs.sorted().map { path ->
            Triple(path, resourceId(path), if (path.endsWith('/')) "" else text(path))
        }
        val before = state()
        request()
        assertEquals(before, state(), case)
    }

    @Test
    fun `4_1 the example of BIND`() = webDavTest {
        create("/CollX/", "/CollX/foo.html", "/CollY/")
        val body = """<?xml version="1.0" encoding="utf-8" ?>
            <D:bind xmlns:D="DAV:">
               <D:segment>bar.html</D:segment>
               <D:href>http://www.example.com/CollX/foo.html</D:href>
            </D:bind>"""
        val response = send("BIND", "/CollY", body) {
            headers["Host"] = "www.example.com"
            headers["Content-Type"] = "application/xml; charset=\"utf-8\""
        }
        assertEquals(201, response.status.value)
        assertEquals("/CollY/bar.html", response.headers["Location"])
        assertEquals("/CollX/foo.html", text("/CollY/bar.html"))
        assertEquals("/CollX/foo.html", text("/CollX/foo.html"))
    }

    @Test
    fun `5_1 the example of UNBIND`() = webDavTest {
        create("/CollX/", "/CollX/foo.html")
        val response = send(
            "UNBIND",
            "/CollX",
            """<?xml version="1.0" encoding="utf-8" ?>
            <D:unbind xmlns:D="DAV:">
               <D:segment>foo.html</D:segment>
            </D:unbind>""",
        )
        assertTrue(response.status.value in listOf(200, 204))
        assertEquals(404, send("GET", "/CollX/foo.html").status.value)
        assertTrue(isMapped("/CollX/"))
    }

    @Test
    fun `6_1 the example of REBIND`() = webDavTest {
        create("/CollX/", "/CollY/", "/CollY/bar.html")
        val body = """<?xml version="1.0" encoding="utf-8" ?>
            <D:rebind xmlns:D="DAV:">
               <D:segment>foo.html</D:segment>
               <D:href>http://www.example.com/CollY/bar.html</D:href>
            </D:rebind>"""
        val response = send("REBIND", "/CollX", body) { headers["Host"] = "www.example.com" }
        assertEquals(201, response.status.value) // the example has 200, but the text of section 6 wants this
        assertEquals("/CollY/bar.html", text("/CollX/foo.html"))
        assertEquals(404, send("GET", "/CollY/bar.html").status.value)
    }

    @Test
    fun `4 and 6 a segment and a href are encoded as in a URL`() = webDavTest("/dav") {
        create("/dav/a%20%C3%A9%25")
        bind("/dav/", "b%20%C3%A9%25&amp;", "/dav/a%20%C3%A9%25")
        assertEquals("/dav/a%20%C3%A9%25", text("/dav/b%20%C3%A9%25&"))
        assertTrue(directory.resolve("b é%&").toFile().exists())
    }

    @Test
    fun `4 and 6 an existing binding is replaced by default`() = webDavTest {
        for (method in adding) for (existing in listOf("/c/old", "/c/old/")) for (overwrite in listOf(null, "T")) {
            create("/c/", existing, "/c/old/member", "/new")
            val id = resourceId("/new")
            val headers = listOfNotNull(overwrite).map { "Overwrite" to it }.toTypedArray()
            val response = changeBinding(method, "/c/", "old", "/new", *headers)
            assertTrue(response.status.value in listOf(200, 204), "$method $existing")
            assertEquals(id, resourceId("/c/old"), "$method $existing")
            assertEquals(setOf("/c/", "/c/old"), propfind("/c/", "infinity").hrefs.toSet())
            assertEquals(method == "BIND", isMapped("/new"))
            send("DELETE", "/c/")
            send("DELETE", "/new")
        }
    }

    @Test
    fun `4 and 6 a binding that is already there is replaced by itself`() = webDavTest {
        create("/a")
        val id = resourceId("/a")
        bind("/", "b", "/a")
        // BIND is idempotent.
        for (href in listOf("/a", "/b")) assertEquals(204, changeBinding("BIND", "/", "b", href).status.value)
        assertEquals(listOf(id, id), listOf(resourceId("/a"), resourceId("/b")))
        assertEquals(204, changeBinding("REBIND", "/", "b", "/a").status.value)
        assertEquals(setOf("/", "/b"), propfind("/", "1").hrefs.toSet())
        assertEquals(id, resourceId("/b"))
    }

    @Test
    fun `4 to 6 the body must be the right XML element`() = webDavTest {
        create("/a")
        val segment = "<segment>b</segment>"
        val href = "<href>/a</href>"
        for (method in listOf("BIND", "REBIND", "UNBIND")) {
            val root = method.lowercase()
            val bodies = listOf(
                "", "junk", "<$root>$segment$href</$root>", "<other xmlns='DAV:'>$segment$href</other>",
                "<$root xmlns='DAV:'>$href</$root>",
            ) + if (method == "UNBIND") emptyList() else listOf("<$root xmlns='DAV:'>$segment</$root>")
            for (body in bodies) assertEquals(400, status(method, "/", body = body), "$method $body")
        }
        assertEquals(setOf("/", "/a"), propfind("/", "1").hrefs.toSet())
    }

    @Test
    fun `4 to 6 a successful response has no body of another kind`() = webDavTest {
        create("/a", "/c/")
        val prefer = "Prefer" to "return=representation"
        for (response in listOf(
            changeBinding("BIND", "/c/", "a", "/a", prefer),
            changeBinding("REBIND", "/c/", "a", "/a", prefer),
            changeBinding("UNBIND", "/c/", "a", null, prefer),
        )) assertEquals("", response.bodyAsText())
    }

    @Test
    fun `6 REBIND moves a collection with everything in it`() = webDavTest {
        create("/x/", "/x/c/", "/x/c/a", "/y/")
        val ids = listOf("", "a").map { resourceId("/x/c/$it") }
        val response = changeBinding("REBIND", "/y/", "d", "/x/c/")
        assertEquals(201, response.status.value)
        assertEquals("/y/d/", response.headers["Location"])
        assertEquals(ids, listOf("", "a").map { resourceId("/y/d/$it") })
        assertFalse(isMapped("/x/c/"))
    }

    @Test
    fun `5 UNBIND removes a collection with everything in it`() = webDavTest {
        create("/c/", "/c/d/", "/c/d/a", "/c/d/e/", "/b")
        bind("/c/d/e/", "b", "/b")
        assertTrue(changeBinding("UNBIND", "/c/", "d").status.value in listOf(200, 204))
        assertEquals(listOf("/c/"), propfind("/c/", "infinity").hrefs)
        assertEquals("/b", text("/b"))
        assertEquals(emptyList(), directory.resolve("c").toFile().list()!!.toList())
    }

    @Test
    fun `4 to 6 bind-into-collection, rebind-into-collection and unbind-from-collection`() = webDavTest {
        create("/a", "/b")
        for ((path, status) in listOf("/a" to 403, "/missing/" to 404)) {
            assertRefused(status, "bind-into-collection", changeBinding("BIND", path, "x", "/b"))
            assertRefused(status, "rebind-into-collection", changeBinding("REBIND", path, "x", "/b"))
            assertRefused(status, "unbind-from-collection", changeBinding("UNBIND", path, "x"))
        }
    }

    @Test
    fun `4 to 6 bind-source-exists, rebind-source-exists and unbind-source-exists`() = webDavTest {
        create("/a")
        for (href in listOf("/missing", "/a/", "/a/b")) {
            assertRefused(409, "bind-source-exists", changeBinding("BIND", "/", "x", href))
            assertRefused(409, "rebind-source-exists", changeBinding("REBIND", "/", "x", href))
        }
        for (segment in listOf("missing", "", "..", "a/b", "%zz")) {
            assertRefused(409, "unbind-source-exists", changeBinding("UNBIND", "/", segment))
        }
    }

    @Test
    fun `4 binding-allowed, because collections cannot have several bindings`() = webDavTest {
        create("/c/", "/d/")
        for (href in listOf("/c/", "/c", "/")) {
            assertRefused(403, "binding-allowed", changeBinding("BIND", "/d/", "x", href))
        }
    }

    @Ignore("D-5842-1: ZFS cannot make hard links to directories")
    @Test
    fun `4 a collection can have several bindings`() = webDavTest {
        create("/c/")
        bind("/", "d", "/c/")
        assertEquals(resourceId("/c/"), resourceId("/d/"))
        create("/d/a")
        assertEquals("/d/a", text("/c/a"))
    }

    @Ignore("D-5842-2: a hard link cannot lead to another dataset")
    @Test
    fun `4 and 6 a binding can be in another dataset than the file`() = webDavTest(root = { testRoot }) {
        val other = Files.createTempDirectory(testRoot.resolve("quota"), "test-")
        try {
            val here = "/${directory.fileName}/"
            val there = "/quota/${other.fileName}/"
            for (method in adding) {
                create(here + method)
                val id = resourceId(here + method)
                assertEquals(201, changeBinding(method, there, method, here + method).status.value, method)
                assertEquals(id, resourceId(there + method))
            }
        } finally {
            other.toFile().deleteRecursively()
        }
    }

    @Test
    fun `4 and 6 cross-server-binding`() = webDavTest("/dav") {
        create("/dav/a")
        for (method in adding) for (href in listOf("http://example.com/dav/a", "http://localhost:81/dav/a", "/a")) {
            assertRefused(403, "cross-server-binding", changeBinding(method, "/dav/", "x", href))
        }
    }

    @Test
    fun `4 and 6 name-allowed`() = webDavTest {
        create("/a")
        for (method in adding) for (segment in listOf("", ".", "..", "a/b", "a%2Fb", "%00", "%zz", "x".repeat(300))) {
            assertUnchanged("$method $segment") {
                assertRefused(403, "name-allowed", changeBinding(method, "/", segment, "/a"))
            }
        }
    }

    @Test
    fun `4 and 6 can-overwrite`() = webDavTest {
        create("/a", "/b", "/c/")
        for (method in adding) {
            for (segment in listOf("b", "c")) {
                assertUnchanged("$method $segment") {
                    assertRefused(412, "can-overwrite", changeBinding(method, "/", segment, "/a", "Overwrite" to "F"))
                }
            }
            val response = changeBinding(method, "/", "new-$method", "/a", "Overwrite" to "F")
            assertEquals(201, response.status.value)
        }
    }

    @Test
    fun `6 cycle-allowed, because loops are not supported`() = webDavTest {
        create("/c/", "/c/d/")
        for (collection in listOf("/c/", "/c/d/")) assertUnchanged(collection) {
            assertRefused(403, "cycle-allowed", changeBinding("REBIND", collection, "x", "/c/"))
        }
    }

    @Test
    fun `4 to 6 a request that fails changes nothing`() = webDavTest {
        create("/a", "/c/", "/c/1/", "/c/1/a", "/c/closed/", "/c/closed/stuck", "/c/z")
        val closed = directory.resolve("c/closed").toFile()
        closed.setWritable(false)
        for ((method, href) in listOf("BIND" to "/a", "REBIND" to "/a", "UNBIND" to null)) {
            assertUnchanged(method) {
                assertEquals(403, changeBinding(method, "/", "c", href).status.value, method)
            }
        }
    }

    @Test
    fun `2_4 and 2_5 the source of a REBIND must be removable`() = webDavTest {
        create("/closed/", "/closed/a", "/b", "/c/")
        directory.resolve("closed").toFile().setWritable(false)
        for (segment in listOf("b", "c", "new")) assertUnchanged(segment) {
            assertEquals(403, changeBinding("REBIND", "/", segment, "/closed/a").status.value)
        }
    }

    @Test
    fun `4 to 6 the conditions of the request apply to the collection`() = webDavTest {
        create("/a", "/c/", "/c/b")
        for ((method, segment, href) in listOf(
            Triple("BIND", "x", "/a"), Triple("REBIND", "x", "/a"), Triple("UNBIND", "b", null),
        )) {
            val condition = "If" to "(<urn:uuid:181d4fae-7d8c-11d0-a765-00a0c91e6bf2>)"
            assertUnchanged(method) {
                assertEquals(412, changeBinding(method, "/c/", segment, href, condition).status.value, method)
            }
        }
    }
}
