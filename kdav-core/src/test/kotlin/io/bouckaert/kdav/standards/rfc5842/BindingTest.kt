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

/** How other methods treat a resource with several bindings, and how clients recognise one. */
class BindingTest {
    private val note = QName("urn:x", "note")

    private suspend fun WebDavTestScope.annotate(path: String, value: String) = proppatch(
        path,
        "<propertyupdate xmlns='DAV:'><set><prop><note xmlns='urn:x'>$value</note></prop></set></propertyupdate>",
    )

    private suspend fun WebDavTestScope.note(path: String) = propfind(path).properties(path)[note]?.textContent

    private suspend fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) if (path.endsWith("/")) send("MKCOL", path) else send("PUT", path, path)
    }

    @Test
    fun `2 every binding leads to the same resource`() = webDavTest {
        create("/x/", "/y/", "/x/a")
        bind("/y/", "b", "/x/a")
        send("PUT", "/y/b", "new")
        assertEquals("new", text("/x/a"))
        val (one, other) = listOf("/x/a", "/y/b").map { send("HEAD", it).headers }
        for (name in listOf("ETag", "Last-Modified")) assertEquals(one[name], other[name], name)
    }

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

    @Test
    fun `2_3 COPY makes a new resource with one new binding`() = webDavTest {
        create("/a")
        bind("/", "b", "/a")
        assertEquals(201, transfer("COPY", "/b", "/copy").status.value)
        assertNotEquals(resourceId("/a"), resourceId("/copy"))
        send("PUT", "/copy", "new")
        assertEquals(listOf("/a", "/a"), listOf(text("/a"), text("/b")))
    }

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

    @Test
    fun `2_3 COPY with Depth 0 does not copy bindings`() = webDavTest {
        create("/x/", "/x/a")
        transfer("COPY", "/x/", "/y/", "Depth" to "0")
        assertEquals(listOf("/y/"), propfind("/y/", "infinity").hrefs)
    }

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

    @Test
    fun `2_4 DELETE of a collection does not change other collections`() = webDavTest {
        create("/a/", "/a/c/", "/a/c/x", "/b/")
        bind("/b/", "y", "/a/c/x")
        assertEquals(204, status("DELETE", "/a/"))
        assertEquals("/a/c/x", text("/b/y"))
        assertEquals(setOf("/b/", "/b/y"), propfind("/b/", "infinity").hrefs.toSet())
    }

    @Test
    fun `2_5 MOVE of a collection does not affect other bindings to its members`() = webDavTest {
        create("/a/", "/a/x", "/b/")
        bind("/b/", "y", "/a/x")
        assertEquals(201, transfer("MOVE", "/a/", "/c/").status.value)
        assertEquals(resourceId("/c/x"), resourceId("/b/y"))
        send("PUT", "/c/x", "new")
        assertEquals("new", text("/b/y"))
    }

    @Test
    fun `2_5_1 MOVE replaces one binding with another`() = webDavTest {
        create("/3")
        bind("/", "1", "/3")
        val id = resourceId("/3")
        assertEquals(201, transfer("MOVE", "/3", "/X").status.value)
        assertFalse(isMapped("/3"))
        assertEquals(listOf(id, id), listOf(resourceId("/1"), resourceId("/X")))
    }

    @Test
    fun `2_6 a dead property is the same through every binding`() = webDavTest {
        create("/a")
        bind("/", "b", "/a")
        for ((writer, reader) in listOf("/a" to "/b", "/b" to "/a")) {
            annotate(writer, "set at $writer")
            assertEquals("set at $writer", note(reader))
        }
    }

    @Test
    fun `2_7 resource-id tells whether two bindings are to the same resource`() = webDavTest {
        create("/x/", "/y/")
        for (path in listOf("/a", "/twin")) send("PUT", path, "same content")
        bind("/", "b", "/a")
        val ids = listOf("/", "/x/", "/y/", "/a", "/twin").map { resourceId(it) }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(resourceId("/a"), resourceId("/b"))
    }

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

    @Test
    fun `3 allprop leaves these properties out`() = webDavTest {
        send("PUT", "/a", "x")
        val names = setOf("resource-id", "parent-set").map { QName("DAV:", it) }.toSet()
        assertEquals(emptySet(), propfind("/a").properties("/a").keys intersect names)
        val all = propfind("/a", body = "<propfind xmlns='DAV:'><propname/></propfind>").properties("/a").keys
        assertTrue(QName("DAV:", "resource-id") in all)
    }

    @Test
    fun `3_1 resource-id is a URI in a scheme that guarantees uniqueness`() = webDavTest {
        create("/c/", "/c/a")
        // Version 5 UUIDs (RFC 9562 section 5.5).
        val uuid = Regex("urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
        for (path in listOf("/", "/c/", "/c/a")) assertTrue(resourceId(path).matches(uuid), resourceId(path))
    }

    @Ignore("D-5842-3: ZFS does not say where the hard links of a file are")
    @Test
    fun `3_2 parent-set has every collection with a binding to the resource`() = webDavTest {
        create("/a", "/c/")
        bind("/c/", "b", "/a")
        val parents = property("/a", "parent-set").childElements.map { parent ->
            parent.child(davName("href"))?.textContent to parent.child(davName("segment"))?.textContent
        }
        assertEquals(setOf<Pair<String?, String?>>("/" to "a", "/c/" to "b"), parents.toSet())
    }

    @Test
    fun `2_7 resource-id cannot be changed`() = webDavTest {
        create("/a")
        val id = resourceId("/a")
        val property = "<resource-id><href>urn:uuid:f81d4fae-7dec-11d0-a765-00a0c91e6bf6</href></resource-id>"
        val patch = "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>"
        assertEquals(setOf(QName("DAV:", "resource-id")), proppatch("/a", patch).properties("/a", 403).keys)
        assertEquals(id, resourceId("/a"))
    }

    @Test
    fun `8_1 OPTIONS advertises bind on every resource`() = webDavTest {
        create("/c/", "/a")
        for (path in listOf("/", "/c/", "/a", "/unmapped")) {
            assertTrue("bind" in send("OPTIONS", path).headers["DAV"]!!.split(", "), path)
        }
    }
}
