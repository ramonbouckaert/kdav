package io.bouckaert.kdav.standards.rfc3648

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val COMPASS = "http://example.org/orderings/compass.html"

/** A request with some more headers, which returns its status. */
private typealias Request = suspend (Array<Pair<String, String>>) -> Int

class OrderedCollectionTest {
    /** Every way to add something to `/c` that kdav has, with the name that it gets. `/x` and `/y/` can be used. */
    private val additions: Map<String, suspend WebDavTestScope.(Array<Pair<String, String>>) -> Int> = mapOf(
        "PUT" to { status("PUT", "/c/new", *it, body = "x") },
        "POST" to { status("POST", "/c/", "Slug" to "new", *it, body = "x") },
        "MKCOL" to { status("MKCOL", "/c/new", *it) },
        "COPY" to { transfer("COPY", "/x", "/c/new", *it).status.value },
        "COPY of a collection" to { transfer("COPY", "/y/", "/c/new", *it).status.value },
        "MOVE" to { transfer("MOVE", "/x", "/c/new", *it).status.value },
        "MOVE of a collection" to { transfer("MOVE", "/y/", "/c/new", *it).status.value },
        "LOCK" to { status("LOCK", "/c/new", *it, body = lockInfo()) },
        "BIND" to { changeBinding("BIND", "/c/", "new", "/x", *it).status.value },
        "REBIND" to { changeBinding("REBIND", "/c/", "new", "/x", *it).status.value },
        "MKREDIRECTREF" to { changeRedirect("MKREDIRECTREF", "/c/new", "/x", null, *it).status.value },
    )

    /** `/x` and `/y/` are older than anything in `/c`. */
    private fun additionsTest(test: suspend WebDavTestScope.(String, Request) -> Unit) {
        for ((method, add) in additions) webDavTest {
            send("PUT", "/x", "x")
            send("MKCOL", "/y")
            test(method) { add(it) }
        }
    }

    private suspend fun WebDavTestScope.names(path: String) = members(path).map { it.removeSuffix("/") }

    @Test
    fun `4 each member is in the ordering once, and removing one leaves the rest alone`() = webDavTest {
        orderedCollection("/c", "d", "a", "c", "b")
        assertEquals(listOf("d", "a", "c", "b"), members("/c"))
        send("DELETE", "/c/a")
        assertEquals(listOf("d", "c", "b"), members("/c"))
        changeBinding("UNBIND", "/c/", "d")
        assertEquals(listOf("c", "b"), members("/c"))
        transfer("MOVE", "/c/c", "/c2")
        assertEquals(listOf("b"), members("/c"))
        send("PUT", "/c/a", "x") // a new member, although there was one with this name before
        assertEquals(listOf("b", "a"), members("/c"))
    }

    @Test
    fun `4 the ordering is protected by a lock on the collection`() = webDavTest {
        orderedCollection("/c", "b", "a")
        val token = lockToken("/c/", "Depth" to "0")
        assertEquals(423, status("PUT", "/c/a", "Position" to "first", body = "x"))
        assertEquals(423, transfer("COPY", "/c/b", "/c/a", "Position" to "first").status.value)
        assertEquals(listOf("b", "a"), members("/c"))
        assertEquals(204, status("PUT", "/c/a", "Position" to "first", "If" to "</c/> (<$token>)", body = "x"))
        assertEquals(listOf("a", "b"), members("/c"))
    }

    @Test
    fun `4_1 allprop leaves out the property`() = webDavTest {
        orderedCollection("/c")
        val result = propfind("/c/", body = "<propfind xmlns='DAV:'><allprop/></propfind>")
        assertFalse(davName("ordering-type") in result.properties("/c/"))
    }

    @Test
    fun `4_1_1 ordering-type is protected`() = webDavTest {
        orderedCollection("/c", type = COMPASS)
        val property = "<ordering-type><href>DAV:unordered</href></ordering-type>"
        val result = proppatch("/c/", "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>")
        assertEquals(setOf(davName("ordering-type")), result.properties("/c/", 403).keys)
        assertEquals(COMPASS, orderingType("/c/"))
    }

    @Test
    fun `4_1_1 only collections have an ordering-type`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/a", body = "<propfind xmlns='DAV:'><prop><ordering-type/></prop></propfind>")
        assertEquals(setOf(davName("ordering-type")), result.properties("/a", 404).keys)
    }

    @Test
    fun `5_1 MKCOL sets the ordering type`() = webDavTest {
        val types = mapOf(
            COMPASS to COMPASS,
            "DAV:custom" to "DAV:custom",
            "DAV:unordered" to "DAV:unordered",
            null to "DAV:unordered",
        )
        for ((i, entry) in types.entries.withIndex()) {
            val (header, expected) = entry
            val headers = listOfNotNull(header?.let { "Ordering-Type" to it }).toTypedArray()
            assertEquals(201, status("MKCOL", "/c$i/", *headers))
            assertEquals(expected, orderingType("/c$i/"))
        }
    }

    @Test
    fun `5_1 the ordering type must be a URI`() = webDavTest {
        for (type in listOf("compass", "/orderings/compass", "not a uri", "")) {
            assertEquals(400, status("MKCOL", "/c/", "Ordering-Type" to type), type)
            assertFalse(isMapped("/c/"), type)
        }
    }

    @Test
    fun `6_1 a new member goes to the end`() = additionsTest { method, add ->
        orderedCollection("/c", "b", "a")
        assertEquals(201, add(emptyArray()), method)
        assertEquals(listOf("b", "a", "new"), names("/c"), method)
    }

    @Test
    fun `6_1 a new member goes to the position in the header`() {
        val expected = mapOf(
            "first" to listOf("new", "b", "a", "c"),
            "last" to listOf("b", "a", "c", "new"),
            "before a" to listOf("b", "new", "a", "c"),
            "before b" to listOf("new", "b", "a", "c"),
            "after a" to listOf("b", "a", "new", "c"),
            "after c" to listOf("b", "a", "c", "new"),
        )
        for ((position, order) in expected) additionsTest { method, add ->
            orderedCollection("/c", "b", "a", "c")
            assertEquals(201, add(arrayOf("Position" to position)), "$method $position")
            assertEquals(order, names("/c"), "$method $position")
        }
    }

    /** What can replace the file `/c/new`. */
    private fun replacementsTest(test: suspend WebDavTestScope.(String, Request) -> Unit) {
        val adding = setOf("POST", "MKCOL", "LOCK", "MKREDIRECTREF")
        additionsTest { method, add -> if (method !in adding) test(method, add) }
    }

    @Test
    fun `6_1 a replacement keeps the position without the header`() = replacementsTest { method, add ->
        orderedCollection("/c", "b", "new", "a")
        assertEquals(204, add(emptyArray()), method)
        assertEquals(listOf("b", "new", "a"), names("/c"), method)
    }

    @Test
    fun `6_1 a replacement goes to the position in the header`() {
        val expected = mapOf(
            "first" to listOf("new", "b", "a"),
            "last" to listOf("b", "a", "new"),
            "before a" to listOf("b", "new", "a"),
            "after a" to listOf("b", "a", "new"),
        )
        for ((position, order) in expected) replacementsTest { method, add ->
            orderedCollection("/c", "b", "new", "a")
            assertEquals(204, add(arrayOf("Position" to position)), "$method $position")
            assertEquals(order, names("/c"), "$method $position")
        }
    }

    @Test
    fun `6_1 a position needs an ordered collection`() = additionsTest { method, add ->
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertEquals(409, add(arrayOf("Position" to "first")), method)
        assertEquals(listOf("a"), names("/c"), method)
        assertEquals(setOf("x", "y", "c"), names("/").toSet(), method)
        val response = send("PUT", "/c/new", "x") { headers["Position"] = "first" }
        assertEquals("collection-must-be-ordered", error(response).first)
    }

    @Test
    fun `6_1 the segment must identify another member`() = additionsTest { method, add ->
        orderedCollection("/c", "b", "a")
        for (position in listOf("before missing", "after missing", "after new", "after ..", "after b%2Fa")) {
            assertEquals(403, add(arrayOf("Position" to position)), "$method $position")
        }
        assertEquals(listOf("b", "a"), names("/c"), method)
        assertEquals(setOf("x", "y", "c"), names("/").toSet(), method)
        val response = send("PUT", "/c/b", "x") { headers["Position"] = "before b" }
        assertEquals("segment-must-identify-member", error(response).first)
    }

    @Test
    fun `6_1 a segment is encoded as in a URL`() = webDavTest {
        orderedCollection("/c", "a%20b", "%C3%A9%25", "z")
        assertEquals(201, status("PUT", "/c/1", "Position" to "after a%20b", body = "x"))
        assertEquals(201, status("PUT", "/c/2", "Position" to "BEFORE %c3%a9%25", body = "x"))
        assertEquals(listOf("a%20b", "1", "2", "%C3%A9%25", "z"), members("/c"))
    }

    @Test
    fun `6_1 a malformed header is refused`() = webDavTest {
        orderedCollection("/c", "a")
        for (position in listOf("middle", "before", "after a b", "first a", "", "after %zz")) {
            assertEquals(400, status("PUT", "/c/new", "Position" to position, body = "x"), position)
        }
        assertEquals(listOf("a"), members("/c"))
    }

    @Test
    fun `6_2 the examples`() = webDavTest {
        send("PUT", "/spec08.html", "x")
        orderedCollection("/dav", "requirements.html", "z.html")
        val copy = transfer("COPY", "/spec08.html", "/dav/spec08.html", "Position" to "after requirements.html")
        assertEquals(201, copy.status.value)
        assertEquals(listOf("requirements.html", "spec08.html", "z.html"), members("/dav"))

        send("MKCOL", "/unordered")
        val move = transfer("MOVE", "/spec08.html", "/unordered/spec08.html", "Position" to "first")
        assertEquals(409, move.status.value)
        assertEquals("collection-must-be-ordered", error(move).first)
    }

    @Test
    fun `6_3 a member can be renamed without losing its position`() = webDavTest {
        orderedCollection("/c", "c", "a", "b")
        assertEquals(201, transfer("MOVE", "/c/a", "/c/z", "Position" to "after c").status.value)
        assertEquals(listOf("c", "z", "b"), members("/c"))
    }

    @Test
    fun `8 members of ordered collections come in order at any depth`() = webDavTest {
        orderedCollection("/a", "z")
        orderedCollection("/a/b", "3", "1", "2")
        orderedCollection("/a/c", "y", "x")
        assertEquals(201, status("PUT", "/a/0", body = "x"))
        val all = propfind("/a", "infinity").hrefs
        for (order in listOf(
            listOf("/a/z", "/a/b/", "/a/c/", "/a/0"),
            listOf("/a/b/3", "/a/b/1", "/a/b/2"),
            listOf("/a/c/y", "/a/c/x"),
        )) assertEquals(order, all.filter { it in order })
        assertEquals(10, all.size)
        assertEquals(all.size, all.distinct().size)
    }

    @Test
    fun `8_1 the example`() = webDavTest {
        val order = listOf("lakehazen.html", "siorapaluk.html", "iqaluit.html", "newyork.html")
        orderedCollection("/MyColl", *order.toTypedArray())
        val body = "<propfind xmlns='DAV:'><prop><ordering-type/><resourcetype/></prop></propfind>"
        val result = propfind("/MyColl/", "1", body)
        assertEquals(listOf("/MyColl/") + order.map { "/MyColl/$it" }, result.hrefs)
        assertEquals("DAV:custom", result.value("/MyColl/", "ordering-type"))
        assertEquals(setOf(davName("ordering-type")), result.properties("/MyColl/iqaluit.html", 404).keys)
    }

    @Test
    fun `10 OPTIONS advertises ordered-collections where there is or could be a collection`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/a", "x")
        redirect("/ref", "/a")
        val paths = mapOf("/" to true, "/c/" to true, "/missing" to true, "/a" to false, "/ref" to false)
        for ((path, expected) in paths) {
            val headers = send("OPTIONS", path) { headers["Apply-To-Redirect-Ref"] = "T" }.headers
            assertEquals(expected, "ordered-collections" in headers["DAV"]!!.split(", "), path)
            assertEquals(expected && path != "/missing", "ORDERPATCH" in headers["Allow"]!!.split(", "), path)
        }
    }

    @Test
    fun `10_2 live properties tell what is supported`() = webDavTest {
        send("PUT", "/a", "x")
        val prop = "<prop><supported-live-property-set/><supported-method-set/></prop>"
        val body = "<propfind xmlns='DAV:'>$prop</propfind>"
        val collection = propfind("/", body = body).properties("/")
        val live = collection.getValue(davName("supported-live-property-set")).childElements
            .map { it.child(davName("prop"))!!.childElements.single().qName }
        assertContains(live, davName("ordering-type"))
        assertContains(live, davName("supported-method-set"))

        for ((path, properties) in mapOf("/" to collection, "/a" to propfind("/a", body = body).properties("/a"))) {
            val methods = properties.getValue(davName("supported-method-set")).childElements
            assertEquals(setOf(davName("supported-method")), methods.map { it.qName }.toSet())
            val allowed = send("OPTIONS", path).headers["Allow"]!!.split(", ")
            assertEquals(allowed, methods.map { it.getAttribute("name") })
        }
    }
}
