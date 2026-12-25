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

/** The ordering type from the example in [section 5.2](https://www.rfc-editor.org/rfc/rfc3648.html#section-5.2). */
private const val COMPASS = "http://example.org/orderings/compass.html"

/** A request with some more headers, which returns its status. */
private typealias Request = suspend (Array<Pair<String, String>>) -> Int

/**
 * Collections whose members have an order that clients decide (RFC 3648): how they are created, where new members go,
 * and in which order they are listed.
 *
 * Changing the order with ORDERPATCH is in [OrderpatchTest]. That both are recorded in versions
 * ([section 9](https://www.rfc-editor.org/rfc/rfc3648.html#section-9)) does not concern kdav, which has versions of
 * files only.
 */
class OrderedCollectionTest {
    /**
     * Every way to add something to `/c` that kdav has, with the name that it gets. `/x` and `/y/` can be used.
     *
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > When a new member is added to a collection with a client-maintained ordering (for example, with PUT, COPY, or
     * > MKCOL), its position in the ordering can be set with the new Position header.
     *
     * The RFC names three methods as examples and means all of them. So the rules about positions are tested with every
     * entry of this list. A new method that creates resources belongs in here.
     */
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

    /**
     * Runs [test] once for each way to add something, each time on an empty server. `/x` and `/y/` are older than
     * anything in `/c`, so an order by age would be noticed.
     */
    private fun additionsTest(test: suspend WebDavTestScope.(String, Request) -> Unit) {
        for ((method, add) in additions) webDavTest {
            send("PUT", "/x", "x")
            send("MKCOL", "/y")
            test(method) { add(it) }
        }
    }

    /**
     * The members of a collection without the slash at the end of collections, so that every method gives the same
     * name.
     */
    private suspend fun WebDavTestScope.names(path: String) = members(path).map { it.removeSuffix("/") }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc3648.html#section-4):
     *
     * > each of its internal member URIs MUST appear in the ordering exactly once, and the ordering MUST NOT include
     * > any URIs that are not internal members of the collection.
     *
     * [Section 4](https://www.rfc-editor.org/rfc/rfc3648.html#section-4):
     *
     * > The server MUST remove an internal member URI from the ordering when it is removed from the collection.
     * > Removing an internal member MUST NOT affect the ordering of the remaining internal members.
     *
     * Members are removed in three ways: by DELETE, UNBIND and MOVE. At the end a new file gets the name of one that
     * was deleted. It must go to the end, and not to the place that the old one had, which would show that the old name
     * was still in the ordering.
     */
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

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc3648.html#section-4):
     *
     * > An ordering is considered to be part of the state of a collection resource. Consequently, the ordering is the
     * > same no matter which URI is used to access the collection and is protected by locks or access control
     * > constraints on the collection.
     *
     * A PUT over an existing file does not need the token of a lock on its collection, because it leaves the names in
     * there alone. With `Position` it changes the order, and so it does need it. The same goes for COPY.
     */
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

    /**
     * [Section 4.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-4.1):
     *
     * > A DAV:allprop PROPFIND request SHOULD NOT return any of the properties defined in this document.
     */
    @Test
    fun `4_1 allprop leaves out the property`() = webDavTest {
        orderedCollection("/c")
        val result = propfind("/c/", body = "<propfind xmlns='DAV:'><allprop/></propfind>")
        assertFalse(davName("ordering-type") in result.properties("/c/"))
    }

    /**
     * [Section 4.1.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-4.1.1):
     *
     * > This property cannot be set using PROPPATCH. Its value can only be set by including the Ordering-Type header
     * > with a MKCOL request or by submitting an ORDERPATCH request.
     */
    @Test
    fun `4_1_1 ordering-type is protected`() = webDavTest {
        orderedCollection("/c", type = COMPASS)
        val property = "<ordering-type><href>DAV:unordered</href></ordering-type>"
        val result = proppatch("/c/", "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>")
        assertEquals(setOf(davName("ordering-type")), result.properties("/c/", 403).keys)
        assertEquals(COMPASS, orderingType("/c/"))
    }

    /**
     * [Section 4.1.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-4.1.1):
     *
     * > The DAV:ordering-type property indicates whether the collection is ordered
     *
     * A file has no members to put in an order, so it must answer 404 for the property.
     */
    @Test
    fun `4_1_1 only collections have an ordering-type`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/a", body = "<propfind xmlns='DAV:'><prop><ordering-type/></prop></propfind>")
        assertEquals(setOf(davName("ordering-type")), result.properties("/a", 404).keys)
    }

    /**
     * [Section 5.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-5.1):
     *
     * > (DAV:ordering-type-set): if the Ordering-Type header was present, the request MUST have created a new
     * > collection resource with the DAV:ordering-type being set according to the Ordering-Type request header.
     *
     * [Section 5.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-5.1):
     *
     * > If the Ordering-Type header is not present, the collection will be unordered.
     *
     * The type can be any URI, which says what the order means, or one of the two that the RFC defines. An unordered
     * collection has the property too, so that a client can tell it from a server that knows nothing about ordering.
     */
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

    /**
     * [Section 5.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-5.1):
     *
     * > Ordering-Type = "Ordering-Type" ":" absoluteURI ; absoluteURI: see RFC2396, section 3
     *
     * The values are a word, a path, something with spaces, and nothing. All get 400, and no collection may be created.
     */
    @Test
    fun `5_1 the ordering type must be a URI`() = webDavTest {
        for (type in listOf("compass", "/orderings/compass", "not a uri", "")) {
            assertEquals(400, status("MKCOL", "/c/", "Ordering-Type" to type), type)
            assertFalse(isMapped("/c/"), type)
        }
    }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > If the request is adding a new internal member URI to the collection, the server MUST append the new member to
     * > the end of the ordering.
     *
     * This is for requests without the header, which includes all clients that don't know about ordering. The names `b`
     * and `a` are not in alphabetical order, so the result cannot come from a normal listing.
     */
    @Test
    fun `6_1 a new member goes to the end`() = additionsTest { method, add ->
        orderedCollection("/c", "b", "a")
        assertEquals(201, add(emptyArray()), method)
        assertEquals(listOf("b", "a", "new"), names("/c"), method)
    }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > (DAV:position-set): if a Position header is present, the request MUST create the new collection member at the
     * > specified position.
     *
     * Each of the four forms is tried with every method: `first`, `last`, `before` and `after`, the last two both in
     * the middle and at an end.
     */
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

    /** Runs [test] for each way to replace the file `/c/new`. The methods that are left out only create resources. */
    private fun replacementsTest(test: suspend WebDavTestScope.(String, Request) -> Unit) {
        val adding = setOf("POST", "MKCOL", "LOCK", "MKREDIRECTREF")
        additionsTest { method, add -> if (method !in adding) test(method, add) }
    }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > If the request is replacing an existing resource, the server MUST preserve the present ordering.
     *
     * The replaced file is in the middle. If a server deleted the old one and added the new one, it would go to the
     * end.
     */
    @Test
    fun `6_1 a replacement keeps the position without the header`() = replacementsTest { method, add ->
        orderedCollection("/c", "b", "new", "a")
        assertEquals(204, add(emptyArray()), method)
        assertEquals(listOf("b", "new", "a"), names("/c"), method)
    }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > If the request is replacing an existing resource and the Position header is present, the server MUST remove the
     * > internal member URI from its current position, and insert it at the newly requested position.
     *
     * The name must be in the listing once, at the new place only.
     */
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

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > (DAV:collection-must-be-ordered): the target collection MUST be ordered.
     *
     * The status is the 409 of the example in [section 6.2](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.2),
     * because the client could change the collection and try again. The listings afterwards show that nothing was
     * added, and that the source of a MOVE is still where it was.
     */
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

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > (DAV:segment-must-identify-member): the referenced segment MUST identify a resource that exists and is
     * > different from the affected resource.
     *
     * The segments are names that don't exist, the new member itself, the collection above, and a name with a slash in
     * it. The last request replaces an existing file and wants to put it before itself. The status is 403, as in
     * [section 7.2](https://www.rfc-editor.org/rfc/rfc3648.html#section-7.2). Nothing may have changed.
     */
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

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > segment is defined in Section 3.3 of \[RFC2396\].
     *
     * The names have a space, an accent and a percent sign, which all need an escape. The second request has the digits
     * of the escapes and the word `BEFORE` in the other case, and both mean the same.
     */
    @Test
    fun `6_1 a segment is encoded as in a URL`() = webDavTest {
        orderedCollection("/c", "a%20b", "%C3%A9%25", "z")
        assertEquals(201, status("PUT", "/c/1", "Position" to "after a%20b", body = "x"))
        assertEquals(201, status("PUT", "/c/2", "Position" to "BEFORE %c3%a9%25", body = "x"))
        assertEquals(listOf("a%20b", "1", "2", "%C3%A9%25", "z"), members("/c"))
    }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1):
     *
     * > Position = "Position" ":" ("first" | "last" | (("before" | "after") segment))
     *
     * A word that is not defined, a segment that is missing, too much text, nothing, and a broken escape get 400. A
     * server that ignored them would put the member in a place that the client did not mean.
     */
    @Test
    fun `6_1 a malformed header is refused`() = webDavTest {
        orderedCollection("/c", "a")
        for (position in listOf("middle", "before", "after a b", "first a", "", "after %zz")) {
            assertEquals(400, status("PUT", "/c/new", "Position" to position, body = "x"), position)
        }
        assertEquals(listOf("a"), members("/c"))
    }

    /**
     * [Section 6.2](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.2):
     *
     * > The Position header in this example caused the server to set its position in the ordering of the /~slein/dav/
     * > collection immediately after requirements.html.
     *
     * [Section 6.2](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.2):
     *
     * > In this case, the server returned a 409 (Conflict) status code because the /~user/dav/ collection is an
     * > unordered collection.
     *
     * These are the COPY and the MOVE from the RFC, with shorter paths. The collection has another member after
     * `requirements.html`, so "immediately after" is not the same as "at the end".
     */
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

    /**
     * [Section 6.3](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.3):
     *
     * > The following sequence of requests will rename a collection member while preserving its position, independently
     * > of how the server implements the MOVE operation
     *
     * A client looks where the member is, and sends this position along with the MOVE. The test has the third step of
     * the sequence. Without the header kdav keeps the position as well, but other servers may not
     * ([section 6.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-6.1)).
     */
    @Test
    fun `6_3 a member can be renamed without losing its position`() = webDavTest {
        orderedCollection("/c", "c", "a", "b")
        assertEquals(201, transfer("MOVE", "/c/a", "/c/z", "Position" to "after c").status.value)
        assertEquals(listOf("c", "z", "b"), members("/c"))
    }

    /**
     * [Section 8](https://www.rfc-editor.org/rfc/rfc3648.html#section-8):
     *
     * > when responding to a PROPFIND on an ordered collection, the server MUST order the response elements according
     * > to the ordering defined on the collection.
     *
     * [Section 8](https://www.rfc-editor.org/rfc/rfc3648.html#section-8):
     *
     * > The only requirement is that the members of any ordered collection appear in the order defined for that
     * > collection.
     *
     * There are three ordered collections, two of them inside the first. The members of different ones may be mixed in
     * the answer, so each is checked for itself. At the end the test makes sure that all ten resources are there, once
     * each.
     */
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

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-8.1):
     *
     * > In this example, the server responded with a list of the collection members in the order defined for the
     * > collection.
     *
     * The collection, its members and the request are from the RFC, except for a dead property that has nothing to do
     * with the order. The collection has its type `DAV:custom`, and the files answer 404 for that property.
     */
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

    /**
     * [Section 10](https://www.rfc-editor.org/rfc/rfc3648.html#section-10):
     *
     * > When responding to an OPTIONS request, only a collection or a null resource can include ordered-collections in
     * > the value of the DAV header.
     *
     * [Section 10](https://www.rfc-editor.org/rfc/rfc3648.html#section-10):
     *
     * > by listing the new ORDERPATCH method as one it supports, and by listing the new ordered-collections compliance
     * > class in the DAV header.
     *
     * A null resource is a URL where nothing exists. MKCOL with `Ordering-Type` is possible there, but ORDERPATCH is
     * not, so only the class is listed. A file and a redirect reference must have neither.
     */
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

    /**
     * [Section 10](https://www.rfc-editor.org/rfc/rfc3648.html#section-10):
     *
     * > RFC 3253 \[RFC3253\] introduces the live properties DAV:supported-method-set (section 3.1.3) and
     * > DAV:supported-live-property-set (section 3.1.4). Servers MUST support these properties as defined in RFC 3253.
     *
     * `ordering-type` must be in the list of live properties. The methods must be exactly those that `Allow` has for
     * the same resource. This is compared for a collection and for a file, whose methods differ.
     */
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
