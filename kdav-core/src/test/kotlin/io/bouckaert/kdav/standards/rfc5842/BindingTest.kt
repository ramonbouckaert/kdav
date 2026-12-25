package io.bouckaert.kdav.standards.rfc5842

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.property
import io.bouckaert.kdav.webDavTest
import javax.xml.namespace.QName
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * How other methods treat a resource with several bindings, and how clients recognise one (RFC 5842
 * [section 2](https://www.rfc-editor.org/rfc/rfc5842.html#section-2) and
 * [section 3](https://www.rfc-editor.org/rfc/rfc5842.html#section-3)).
 *
 * The methods that make bindings are in [BindMethodsTest].
 */
class BindingTest {
    /** The dead property that the tests set. */
    private val note = QName("urn:x", "note")

    /** Sets [note] on a resource to this [value]. */
    private suspend fun WebDavTestScope.annotate(path: String, value: String) = proppatch(
        path,
        "<propertyupdate xmlns='DAV:'><set><prop><note xmlns='urn:x'>$value</note></prop></set></propertyupdate>",
    )

    /** The value of the dead property at [path]. */
    private suspend fun WebDavTestScope.note(path: String) = propfind(path).properties(path)[note]?.textContent

    /** Creates files, and collections for the [paths] that end in a slash. The content of each file is its own path. */
    private suspend fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) if (path.endsWith("/")) send("MKCOL", path) else send("PUT", path, path)
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5842.html#section-2):
     *
     * > There is no difference between an initial binding added by PUT, COPY, or MKCOL and additional bindings added
     * > with BIND.
     *
     * A file is changed through its second name, and the first must have the new content. The entity tag and the date
     * must be equal too, since both are about the same file.
     */
    @Test
    fun `2 every binding leads to the same resource`() = webDavTest {
        create("/x/", "/y/", "/x/a")
        bind("/y/", "b", "/x/a")
        send("PUT", "/y/b", "new")
        assertEquals("new", text("/x/a"))
        val (one, other) = listOf("/x/a", "/y/b").map { send("HEAD", it).headers }
        for (name in listOf("ETag", "Last-Modified")) assertEquals(one[name], other[name], name)
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc5842.html#section-2):
     *
     * > the removal of one binding to a resource (e.g., with a DELETE or a MOVE) MUST NOT disrupt another binding to
     * > that resource, e.g., by turning that binding into a dangling path segment. The server MUST NOT reclaim system
     * > resources after removing one binding, while other bindings to the resource remain.
     *
     * This tries all the ways to remove a name: directly, with its collection, and by putting something else in its
     * place. The content, the dead property and the identity of the file must be the same at the other name. With a
     * symbolic link instead of a hard link it would now lead nowhere.
     */
    @Test
    fun `2 removing one binding does not disrupt another`() = webDavTest {
        create("/x/", "/other")
        val removals = mapOf<String, suspend () -> Int>(
            "DELETE" to { status("DELETE", "/x/a") },
            "DELETE of its collection" to { status("DELETE", "/x/") },
            "UNBIND" to { changeBinding("UNBIND", "/x/", "a").status.value },
            "MOVE" to { transfer("MOVE", "/x/a", "/x/b").status.value },
            "MOVE over it" to { transfer("MOVE", "/other", "/x/a").status.value },
            "BIND over it" to { changeBinding("BIND", "/x/", "a", "/other").status.value },
            "REBIND over it" to { changeBinding("REBIND", "/x/", "a", "/other").status.value },
        )
        for ((name, remove) in removals) {
            create("/x/", "/other", "/kept")
            annotate("/kept", "kept")
            val id = resourceId("/kept")
            bind("/x/", "a", "/kept")
            assertTrue(remove() in 201..204, name)
            assertEquals("/kept", text("/kept"), name)
            assertEquals("kept", note("/kept"), name)
            assertEquals(id, resourceId("/kept"), name)
            for (path in listOf("/x/", "/other", "/kept")) send("DELETE", path)
        }
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.3):
     *
     * > COPY causes the resource identified by the Request-URI to be duplicated and makes the new resource accessible
     * > using the URI specified in the Destination header.
     *
     * The copy has another id, and a change to it must not appear at either name of the source.
     */
    @Test
    fun `2_3 COPY makes a new resource with one new binding`() = webDavTest {
        create("/a")
        bind("/", "b", "/a")
        assertEquals(201, transfer("COPY", "/b", "/copy").status.value)
        assertNotEquals(resourceId("/a"), resourceId("/copy"))
        send("PUT", "/copy", "new")
        assertEquals(listOf("/a", "/a"), listOf(text("/a"), text("/b")))
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.3):
     *
     * > If a COPY request causes an existing resource to be updated, the bindings to that resource MUST be unaffected
     * > by the COPY request.
     *
     * The destination is one of two names of a file. Afterwards both must still lead to the file that was there before,
     * now with the new content and the new property. A server that deleted the file and made another one would separate
     * the two names. This is where the RFC goes further than
     * [RFC 4918 section 9.8.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.4), which would allow that.
     */
    @Test
    fun `2_3 COPY over a resource updates it and keeps its bindings`() = webDavTest {
        create("/new", "/a")
        annotate("/new", "new")
        annotate("/a", "old")
        bind("/", "b", "/a")
        val id = resourceId("/a")
        assertEquals(204, transfer("COPY", "/new", "/b").status.value)
        for (path in listOf("/a", "/b")) {
            assertEquals("/new", text(path), path)
            assertEquals("new", note(path), path)
            assertEquals(id, resourceId(path), path)
        }
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.3):
     *
     * > If a COPY request causes an existing resource to be updated, the bindings to that resource MUST be unaffected
     * > by the COPY request.
     *
     * The same, for everything in a collection. Files and collections that exist in both must keep their ids, and get
     * the content and the properties of the source. The names that lead there from outside must show this.
     *
     * What exists only in the source is added. What exists only at the destination is removed, because RFC 4918 demands
     * the same members as in the source
     * ([RFC 4918 section 9.8.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.8.4)). But the file that is
     * removed has a name outside, and must live on there with its old content.
     */
    @Test
    fun `2_3 COPY over a collection updates its members and keeps their bindings`() = webDavTest {
        create("/new/", "/new/a", "/new/c/", "/new/c/a", "/new/added")
        create("/old/", "/old/a", "/old/c/", "/old/c/a", "/old/x")
        annotate("/new/c/", "new")
        val outside = mapOf("a" to "/old/a", "ca" to "/old/c/a", "x" to "/old/x")
        for ((name, path) in outside) bind("/", name, path)
        val ids = listOf("/old/", "/old/a", "/old/c/", "/old/c/a").associateWith { resourceId(it) }

        assertEquals(204, transfer("COPY", "/new/", "/old/").status.value)
        for ((path, id) in ids) assertEquals(id, resourceId(path), path)
        assertEquals("new", note("/old/c/"))
        assertEquals(listOf("/new/a", "/new/c/a"), listOf(text("/a"), text("/ca")))
        // RFC 4918 section 9.8.4: afterwards the members are those of the source.
        assertFalse(isMapped("/old/x"))
        assertEquals("/old/x", text("/x"))
        assertEquals("/new/added", text("/old/added"))
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.3):
     *
     * > Consequently, a COPY with "Depth: 0" does not duplicate the bindings contained by the collection.
     */
    @Test
    fun `2_3 COPY with Depth 0 does not copy bindings`() = webDavTest {
        create("/x/", "/x/a")
        transfer("COPY", "/x/", "/y/", "Depth" to "0")
        assertEquals(listOf("/y/"), propfind("/y/", "infinity").hrefs)
    }

    /**
     * [Section 2.3.2](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.3.2):
     *
     * > A COPY of /CollX with "Depth: infinity" to /CollY will not result in a changed hierarchy, and Resource R3 will
     * > be updated with the content of either Resource R1 or Resource R2.
     *
     * This is the example of the RFC. At the destination, both names lead to one file, and in the source to two. The
     * names must still be together afterwards, and the content must be one of the two, not a mixture.
     */
    @Test
    fun `2_3_2 COPY can update one resource from several`() = webDavTest {
        create("/x/", "/x/x.gif", "/x/y.gif", "/y/", "/y/x.gif")
        bind("/y/", "y.gif", "/y/x.gif")
        val id = resourceId("/y/x.gif")
        assertEquals(204, transfer("COPY", "/x/", "/y/").status.value)
        for (path in listOf("/y/x.gif", "/y/y.gif")) assertEquals(id, resourceId(path), path)
        assertEquals(text("/y/x.gif"), text("/y/y.gif"))
        assertTrue(text("/y/x.gif") in listOf("/x/x.gif", "/x/y.gif"))
        assertEquals(setOf("/y/", "/y/x.gif", "/y/y.gif"), propfind("/y/", "infinity").hrefs.toSet())
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.3):
     *
     * > If a COPY request would cause a new resource to be created as a copy of an existing resource, and that COPY
     * > request has already created a copy of that existing resource, the COPY request instead creates another binding
     * > to the previous copy, instead of creating a new resource
     *
     * This is the example of [section 2.3.3](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.3.3), with a third
     * name in an inner collection. The copy must have one new file with three names. The test changes it through one
     * name and reads it through all of them. The source must stay as it was.
     */
    @Test
    fun `2_3_3 COPY of a collection copies a resource with several bindings once`() = webDavTest {
        create("/x/", "/x/c/", "/x/x.gif")
        bind("/x/", "y.gif", "/x/x.gif")
        bind("/x/c/", "z.gif", "/x/x.gif")
        assertEquals(201, transfer("COPY", "/x/", "/y/").status.value)
        val copies = listOf("/y/x.gif", "/y/y.gif", "/y/c/z.gif")
        assertEquals(1, copies.map { resourceId(it) }.toSet().size)
        assertNotEquals(resourceId("/x/x.gif"), resourceId("/y/x.gif"))
        send("PUT", "/y/x.gif", "new")
        assertEquals(listOf("new", "new", "new"), copies.map { text(it) })
        assertEquals("/x/x.gif", text("/x/x.gif"))
    }

    /**
     * [Section 2.4](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.4):
     *
     * > When DELETE is applied to a collection, it MUST NOT modify the membership of any other collection that is not
     * > itself a member of the collection being deleted.
     *
     * A file two levels down in the deleted collection has a name in another one. Both the name and the file must still
     * be there.
     */
    @Test
    fun `2_4 DELETE of a collection does not change other collections`() = webDavTest {
        create("/a/", "/a/c/", "/a/c/x", "/b/")
        bind("/b/", "y", "/a/c/x")
        assertEquals(204, status("DELETE", "/a/"))
        assertEquals("/a/c/x", text("/b/y"))
        assertEquals(setOf("/b/", "/b/y"), propfind("/b/", "infinity").hrefs.toSet())
    }

    /**
     * [Section 2.5](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.5):
     *
     * > if the resource being moved is a collection, the bindings to any members of that collection MUST be unaffected.
     *
     * After the MOVE, the file in the collection and its name outside must still be the same resource. If the server
     * had made a copy and deleted the original, they would be two.
     */
    @Test
    fun `2_5 MOVE of a collection does not affect other bindings to its members`() = webDavTest {
        create("/a/", "/a/x", "/b/")
        bind("/b/", "y", "/a/x")
        assertEquals(201, transfer("MOVE", "/a/", "/c/").status.value)
        assertEquals(resourceId("/c/x"), resourceId("/b/y"))
        send("PUT", "/c/x", "new")
        assertEquals("new", text("/b/y"))
    }

    /**
     * [Section 2.5](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.5):
     *
     * > applying a MOVE to a Request-URI and a Destination URI has the effect of removing a binding to a resource (at
     * > the Request-URI) and creating a new binding to that resource (at the Destination URI).
     *
     * This is the example of [section 2.5.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.5.1): only the name
     * in the request changes, and the other still leads to the same resource.
     */
    @Test
    fun `2_5_1 MOVE replaces one binding with another`() = webDavTest {
        create("/3")
        bind("/", "1", "/3")
        val id = resourceId("/3")
        assertEquals(201, transfer("MOVE", "/3", "/X").status.value)
        assertFalse(isMapped("/3"))
        assertEquals(listOf(id, id), listOf(resourceId("/1"), resourceId("/X")))
    }

    /**
     * [Section 2.6](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.6):
     *
     * > the value of a dead property MUST be independent of the number of bindings to its host resource or of the path
     * > submitted to PROPFIND.
     *
     * The property is set through each name and read through the other.
     */
    @Test
    fun `2_6 a dead property is the same through every binding`() = webDavTest {
        create("/a")
        bind("/", "b", "/a")
        for ((writer, reader) in listOf("/a" to "/b", "/b" to "/a")) {
            annotate(writer, "set at $writer")
            assertEquals("set at $writer", note(reader))
        }
    }

    /**
     * [Section 2.7](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.7):
     *
     * > Two resources might have identical contents and properties, but not be the same resource (e.g., an update to
     * > one resource does not affect the other resource).
     *
     * [Section 2.7](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.7):
     *
     * > If the values of DAV:resource-id returned by PROPFIND requests through two bindings are identical character by
     * > character, the client can be assured that the two bindings are to the same resource.
     *
     * Five resources have five ids, although two of them are files with the same content. The two names of one file
     * have the same id.
     */
    @Test
    fun `2_7 resource-id tells whether two bindings are to the same resource`() = webDavTest {
        create("/x/", "/y/")
        for (path in listOf("/a", "/twin")) send("PUT", path, "same content")
        bind("/", "b", "/a")
        val ids = listOf("/", "/x/", "/y/", "/a", "/twin").map { resourceId(it) }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(resourceId("/a"), resourceId("/b"))
    }

    /**
     * [Section 2.7](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.7):
     *
     * > a PUT or a COPY that updates an existing resource must not change the value of its DAV:resource-id property. A
     * > REBIND, since it does not create a new resource, but only changes the location of an existing resource, must
     * > not change the value of the DAV:resource-id property.
     *
     * A file and a collection go through everything that changes a resource or its place: PUT, PROPPATCH, COPY over
     * them, MOVE and REBIND. At the end both must have the id that they had at the beginning.
     */
    @Test
    fun `2_7 resource-id never changes`() = webDavTest {
        create("/a", "/other", "/c/", "/d/", "/d/a")
        val id = resourceId("/a")
        val collection = resourceId("/c/")
        send("PUT", "/a", "new")
        annotate("/a", "new")
        annotate("/c/", "new")
        transfer("COPY", "/other", "/a")
        transfer("COPY", "/d/", "/c/")
        assertEquals(id, resourceId("/a"))
        assertEquals(collection, resourceId("/c/"))
        transfer("MOVE", "/a", "/b")
        changeBinding("REBIND", "/d/", "c", "/b")
        transfer("MOVE", "/c/", "/e/")
        assertEquals(id, resourceId("/d/c"))
        assertEquals(collection, resourceId("/e/"))
    }

    /**
     * [Section 2.7](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.7):
     *
     * > Even after the resource is no longer accessible through any URI, that value MUST NOT be reassigned to another
     * > resource's DAV:resource-id property.
     *
     * A file system uses the number of a deleted file again for a new one, so the number alone is not enough for an id.
     * The test creates and deletes a resource at the same URL 80 times, in four ways, and must never see an id twice.
     */
    @Test
    fun `2_7 a new resource never gets the resource-id of an old one`() = webDavTest {
        val seen = mutableSetOf<String>()
        send("PUT", "/source", "x")
        repeat(20) {
            for (create in listOf<suspend () -> Unit>(
                { send("PUT", "/a", "x") },
                { send("MKCOL", "/a") },
                { lock("/a").also { unlock("/a", activeLocks(it).single().token) } },
                { transfer("COPY", "/source", "/a") },
            )) {
                create()
                assertTrue(seen.add(resourceId("/a")))
                assertEquals(204, status("DELETE", "/a"))
            }
        }
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc5842.html#section-3):
     *
     * > A DAV:allprop PROPFIND request SHOULD NOT return any of the properties defined by this document.
     *
     * `propname` must list `resource-id`, which shows that it is there. kdav does not have `parent-set`.
     */
    @Test
    fun `3 allprop leaves these properties out`() = webDavTest {
        send("PUT", "/a", "x")
        val names = setOf("resource-id", "parent-set").map { QName("DAV:", it) }.toSet()
        assertEquals(emptySet(), propfind("/a").properties("/a").keys intersect names)
        val all = propfind("/a", body = "<propfind xmlns='DAV:'><propname/></propfind>").properties("/a").keys
        assertTrue(QName("DAV:", "resource-id") in all)
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-3.1):
     *
     * > The value of DAV:resource-id is a URI, and may use any registered URI scheme that guarantees the uniqueness of
     * > the value across all resources for all time (e.g., the urn:uuid: URN namespace defined in \[RFC4122\]
     *
     * kdav uses UUIDs of version 5, which are calculated from other data and not random (RFC 9562 §5.5). So it does not
     * have to store them, and files that another program has created have one too.
     */
    @Test
    fun `3_1 resource-id is a URI in a scheme that guarantees uniqueness`() = webDavTest {
        create("/c/", "/c/a")
        // Version 5 UUIDs (RFC 9562 section 5.5).
        val uuid = Regex("urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
        for (path in listOf("/", "/c/", "/c/a")) assertTrue(resourceId(path).matches(uuid), resourceId(path))
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc5842.html#section-3.2):
     *
     * > It contains an href/segment pair for each collection that has a binding to the resource.
     *
     * The test would give a file a name in a second collection. The property must then have both collections, each with
     * the name that the file has there.
     */
    @Ignore(
        "This property is optional. ZFS counts the names of a file, but does not say where they are. To find them, " +
            "kdav would have to look through the whole dataset for every request, or keep a list of its own, which " +
            "would be wrong as soon as another program adds or removes a hard link.",
    )
    @Test
    fun `3_2 parent-set has every collection with a binding to the resource`() = webDavTest {
        create("/a", "/c/")
        bind("/c/", "b", "/a")
        val parents = property("/a", "parent-set").childElements.map { parent ->
            parent.child(davName("href"))?.textContent to parent.child(davName("segment"))?.textContent
        }
        assertEquals(setOf<Pair<String?, String?>>("/" to "a", "/c/" to "b"), parents.toSet())
    }

    /**
     * [Section 2.7](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.7):
     *
     * > The value of DAV:resource-id MUST NOT be changed.
     *
     * PROPPATCH must refuse it with 403, and the id must be the same afterwards.
     */
    @Test
    fun `2_7 resource-id cannot be changed`() = webDavTest {
        create("/a")
        val id = resourceId("/a")
        val property = "<resource-id><href>urn:uuid:f81d4fae-7dec-11d0-a765-00a0c91e6bf6</href></resource-id>"
        val patch = "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>"
        assertEquals(setOf(QName("DAV:", "resource-id")), proppatch("/a", patch).properties("/a", 403).keys)
        assertEquals(id, resourceId("/a"))
    }

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-8.1):
     *
     * > If the server supports bindings, it MUST return the compliance class name "bind" as a field in the "DAV"
     * > response header (see \[RFC4918\], Section 10.1) from an OPTIONS request on any resource implemented by that
     * > server.
     *
     * This includes files, although BIND only works on collections, and URLs where nothing exists.
     */
    @Test
    fun `8_1 OPTIONS advertises bind on every resource`() = webDavTest {
        create("/c/", "/a")
        for (path in listOf("/", "/c/", "/a", "/unmapped")) {
            assertTrue("bind" in send("OPTIONS", path).headers["DAV"]!!.split(", "), path)
        }
    }
}
