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

/**
 * The three methods of RFC 5842: BIND ([section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4)) gives a
 * resource another name, UNBIND ([section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5)) takes a name away,
 * and REBIND ([section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6)) does both in one step.
 *
 * A binding is a name in a collection that leads to a resource. On ZFS it is a hard link. What several bindings mean
 * for the other methods is in [BindingTest], and for locks in [BindingLockTest].
 */
class BindMethodsTest {
    /** The two methods that add a binding. */
    private val adding = listOf("BIND", "REBIND")

    /**
     * Creates files, and collections for the [paths] that end in a slash. The content of each file is its own path, so
     * it is easy to see where a file came from.
     */
    private suspend fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) if (path.endsWith("/")) send("MKCOL", path) else send("PUT", path, path)
    }

    /** Checks that the request was refused with this [status] and this [condition] only. */
    private suspend fun WebDavTestScope.assertRefused(status: Int, condition: String, response: HttpResponse) {
        assertEquals(status, response.status.value, condition)
        assertEquals(setOf(condition), conditions(response))
    }

    /**
     * Checks that nothing in the tree has changed after this [request].
     *
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > If a BIND request fails, the server state preceding the request MUST be restored.
     *
     * This compares all paths, the `resource-id` of each, and the content of the files. So it also notices a file that
     * has been replaced by an equal one.
     */
    private suspend fun WebDavTestScope.assertUnchanged(case: String, request: suspend () -> Unit) {
        suspend fun state() = propfind("/", "infinity").hrefs.sorted().map { path ->
            Triple(path, resourceId(path), if (path.endsWith('/')) "" else text(path))
        }
        val before = state()
        request()
        assertEquals(before, state(), case)
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > If the request succeeds, the server MUST return 201 (Created) when a new binding was created
     *
     * This is the request from [section 4.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-4.1). Afterwards the
     * file must be available at both URLs. `Location` in the answer is an addition of kdav.
     */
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

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5):
     *
     * > If the request succeeds, the server MUST return 200 (OK) or 204 (No Content) when the binding was successfully
     * > deleted.
     *
     * This is the request from [section 5.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-5.1). The file had
     * only this name, so nothing is left of it. The collection stays.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > The REBIND method removes a binding to a resource from a collection, and adds a binding to that resource into
     * > the collection identified by the Request-URI.
     *
     * This is the request from [section 6.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-6.1). The answer there
     * is 200, but the text of section 6 demands 201 if there was nothing with the new name before. kdav follows the
     * text.
     */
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

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc5842.html#section-3.2):
     *
     * > PCDATA value: segment, as defined in Section 3.3 of \[RFC3986\]
     *
     * Both names have a space, an accent and a percent sign. In the new one there is also an `&`, which is allowed in a
     * segment and has to be escaped for XML only. The library is mounted at `/dav`, so the prefix must be removed from
     * the href. The test looks at the disk too: the file must have the real name there, without any escapes.
     */
    @Test
    fun `4 and 6 a segment and a href are encoded as in a URL`() = webDavTest("/dav") {
        create("/dav/a%20%C3%A9%25")
        bind("/dav/", "b%20%C3%A9%25&amp;", "/dav/a%20%C3%A9%25")
        assertEquals("/dav/a%20%C3%A9%25", text("/dav/b%20%C3%A9%25&"))
        assertTrue(directory.resolve("b é%&").toFile().exists())
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > By default, if there already is a binding for the specified segment in the collection, the new binding replaces
     * > the existing binding. This default binding replacement behavior can be overridden using the Overwrite header
     *
     * Both methods replace a file, and a collection with a member, without the header and with `T`. The new name must
     * lead to the resource itself, which has the same `resource-id`, and not to a copy. After BIND the old name still
     * exists, and after REBIND it does not.
     */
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

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > This method is unsafe and idempotent
     *
     * A client may repeat a BIND if it got no answer the first time, and this must do no harm. The binding is requested
     * again in two ways: from the other name, and from itself.
     *
     * The REBIND is harder. Both names are hard links to one file, and Linux does nothing at all if such a file is
     * renamed to its other name. The old name must be gone all the same.
     */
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

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > The request body MUST be a DAV:bind XML element.
     *
     * [section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5) and
     * [section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6) say the same about the other two. The bodies
     * are empty, not XML, without the namespace, for another element, without a segment, and, where one is needed,
     * without a href. Nothing may be created or removed.
     */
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

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > If a response body for a successful request is included, it MUST be a DAV:bind-response XML element.
     *
     * A client could ask for the content of the resource with `Prefer: return=representation`, which RFC 8144
     * ([RFC 8144 section 3.1](https://www.rfc-editor.org/rfc/rfc8144.html#section-3.1)) has for similar methods. That
     * is not allowed here, so the preference must not have an effect.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > It is effectively an atomic form of a MOVE request
     *
     * [Section 2.7](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.7):
     *
     * > A REBIND, since it does not create a new resource, but only changes the location of an existing resource, must
     * > not change the value of the DAV:resource-id property.
     *
     * The collection and the file in it must have the same ids at the new place, so neither is a copy.
     */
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

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5):
     *
     * > The UNBIND method modifies the collection identified by the Request-URI by removing the binding identified by
     * > the segment specified in the UNBIND body.
     *
     * The collection has a file, another collection, and in that a second binding to a file outside. The file outside
     * must be left. The last line looks at the disk, because kdav first renames a collection that it deletes: no such
     * remains may be left in the directory.
     */
    @Test
    fun `5 UNBIND removes a collection with everything in it`() = webDavTest {
        create("/c/", "/c/d/", "/c/d/a", "/c/d/e/", "/b")
        bind("/c/d/e/", "b", "/b")
        assertTrue(changeBinding("UNBIND", "/c/", "d").status.value in listOf(200, 204))
        assertEquals(listOf("/c/"), propfind("/c/", "infinity").hrefs)
        assertEquals("/b", text("/b"))
        assertEquals(emptyList(), directory.resolve("c").toFile().list()!!.toList())
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > (DAV:bind-into-collection): The Request-URI MUST identify a collection.
     *
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > (DAV:rebind-into-collection): The Request-URI MUST identify a collection.
     *
     * [Section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5):
     *
     * > (DAV:unbind-from-collection): The Request-URI MUST identify a collection.
     *
     * The request goes to a file, which gets 403, and to a URL where nothing exists, which gets 404.
     */
    @Test
    fun `4 to 6 bind-into-collection, rebind-into-collection and unbind-from-collection`() = webDavTest {
        create("/a", "/b")
        for ((path, status) in listOf("/a" to 403, "/missing/" to 404)) {
            assertRefused(status, "bind-into-collection", changeBinding("BIND", path, "x", "/b"))
            assertRefused(status, "rebind-into-collection", changeBinding("REBIND", path, "x", "/b"))
            assertRefused(status, "unbind-from-collection", changeBinding("UNBIND", path, "x"))
        }
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > (DAV:bind-source-exists): The DAV:href element MUST identify a resource.
     *
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > (DAV:rebind-source-exists): The DAV:href element MUST identify a resource.
     *
     * [Section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5):
     *
     * > (DAV:unbind-source-exists): The DAV:segment element MUST identify a binding in the collection identified by the
     * > Request-URI.
     *
     * The hrefs lead to nothing, to a file as if it were a collection, and to something in a file. Among the segments
     * are an empty one, `..`, one with a slash and one with a broken escape. No binding can have such a name, so the
     * answer is that there is none.
     */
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

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > (DAV:binding-allowed): The resource identified by the DAV:href supports multiple bindings to it.
     *
     * The RFC has this condition for servers that support bindings only for some resources. kdav is one of them: it
     * supports them for files. The refusal must be a clean one, also for a collection without the slash at the end and
     * for the root.
     */
    @Test
    fun `4 binding-allowed, because collections cannot have several bindings`() = webDavTest {
        create("/c/", "/d/")
        for (href in listOf("/c/", "/c", "/")) {
            assertRefused(403, "binding-allowed", changeBinding("BIND", "/d/", "x", href))
        }
    }

    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.1):
     *
     * > Creating a new binding to a collection makes each resource associated with a binding in that collection
     * > accessible via a new URI
     *
     * The test above shows how kdav refuses such a request.
     *
     * The test would bind a second name to a collection. Both names must have the same `resource-id`, and a file that
     * is created through one of them must be there through the other.
     */
    @Ignore(
        "A binding in kdav is a hard link, and ZFS has no hard links to directories, like all common file systems on " +
            "Linux. The RFC lets a server support bindings only for some resources. kdav supports them for files, " +
            "and refuses them for collections with the condition binding-allowed.",
    )
    @Test
    fun `4 a collection can have several bindings`() = webDavTest {
        create("/c/")
        bind("/", "d", "/c/")
        assertEquals(resourceId("/c/"), resourceId("/d/"))
        create("/d/a")
        assertEquals("/d/a", text("/c/a"))
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > The BIND method modifies the collection identified by the Request-URI, by adding a new binding from the segment
     * > specified in the BIND body to the resource identified in the BIND body.
     *
     * To a client a dataset looks like any other collection.
     *
     * The test would bind files into the dataset `quota` that is mounted in the test directory, with BIND and REBIND.
     * The new name must lead to the same resource.
     */
    @Ignore(
        "A binding in kdav is a hard link. Every ZFS dataset is a file system of its own, and a hard link cannot " +
            "lead from one file system to another. kdav refuses such requests with the condition " +
            "cross-server-binding, which the RFC has for a similar case, a resource on another server.",
    )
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

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > (DAV:cross-server-binding): If the resource identified by the DAV:href element in the request body is on
     * > another server from the collection identified by the Request-URI, the server MUST support cross-server bindings
     * > (servers that do not support cross-server bindings can use this condition code to signal the client exactly why
     * > the request failed).
     *
     * The hrefs lead to another host, to another port, and to a path outside `/dav` on the same server. The first two
     * have a path that also exists here, so a server that looked only at the path would bind the wrong file.
     */
    @Test
    fun `4 and 6 cross-server-binding`() = webDavTest("/dav") {
        create("/dav/a")
        for (method in adding) for (href in listOf("http://example.com/dav/a", "http://localhost:81/dav/a", "/a")) {
            assertRefused(403, "cross-server-binding", changeBinding(method, "/dav/", "x", href))
        }
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > (DAV:name-allowed): The name specified by the DAV:segment is available for use as a new binding name.
     *
     * These names are empty, mean the collection itself or the one above, have a slash (also an escaped one) or a zero
     * byte, are not a valid segment, or are longer than Linux allows. Some of them would be dangerous if they reached
     * the disk.
     */
    @Test
    fun `4 and 6 name-allowed`() = webDavTest {
        create("/a")
        for (method in adding) for (segment in listOf("", ".", "..", "a/b", "a%2Fb", "%00", "%zz", "x".repeat(300))) {
            assertUnchanged("$method $segment") {
                assertRefused(403, "name-allowed", changeBinding(method, "/", segment, "/a"))
            }
        }
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > (DAV:can-overwrite): If the collection already contains a binding with the specified path segment, and if an
     * > Overwrite header is included, the value of the Overwrite header MUST be "T".
     *
     * With `Overwrite: F`, both a file and an empty collection must be protected. If the name is free, the header must
     * not get in the way. The status is 412, as for COPY and MOVE.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > (DAV:cycle-allowed): If the DAV:href element identifies a collection, and if the Request-URI identifies a
     * > collection that is a member of that collection, the server MUST support cycles in the URI namespace
     *
     * [Section 2.1.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.1.1):
     *
     * > Support for loops is OPTIONAL: servers MAY reject requests that would lead to the creation of a bind loop
     *
     * A collection is moved into itself, and into a collection within it. On a file system it would be cut off from
     * everything else.
     */
    @Test
    fun `6 cycle-allowed, because loops are not supported`() = webDavTest {
        create("/c/", "/c/d/")
        for (collection in listOf("/c/", "/c/d/")) assertUnchanged(collection) {
            assertRefused(403, "cycle-allowed", changeBinding("REBIND", collection, "x", "/c/"))
        }
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > If a REBIND request fails, the server state preceding the request MUST be restored.
     *
     * Each request would remove or replace the collection `/c`. Deep in it there is a file that cannot be deleted,
     * because its directory is read-only. A server that deleted one file after the other would have removed `/c/1`
     * before it noticed. kdav must find out before it does anything. That is stricter than for DELETE, which may delete
     * a part.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > It is effectively an atomic form of a MOVE request, and MUST be treated the same way as MOVE for the purpose of
     * > determining access permissions.
     *
     * The file is in a read-only directory, so its old name cannot be removed. The new name is that of a file, that of
     * a collection, and a free one. In no case may the server make the new binding, or remove what is there, and then
     * fail.
     */
    @Test
    fun `2_4 and 2_5 the source of a REBIND must be removable`() = webDavTest {
        create("/closed/", "/closed/a", "/b", "/c/")
        directory.resolve("closed").toFile().setWritable(false)
        for (segment in listOf("b", "c", "new")) assertUnchanged(segment) {
            assertEquals(403, changeBinding("REBIND", "/", segment, "/closed/a").status.value)
        }
    }

    /**
     * [RFC 4918 section 10.4.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.4):
     *
     * > The resource is identified by the URI along with the token, in tagged list production, or by the Request-URI in
     * > untagged list production.
     *
     * The `If` header has a lock token that the collection does not have, so the condition is false and the answer is
     * 412. Nothing may have changed, although every request would be fine without the header.
     */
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
