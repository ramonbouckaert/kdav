package io.bouckaert.kdav.standards.rfc3648

import io.bouckaert.kdav.after
import io.bouckaert.kdav.before
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.place
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** An instruction to change the ordering type to this [uri]. */
private fun type(uri: String) = "<ordering-type><href>$uri</href></ordering-type>"

/**
 * ORDERPATCH (RFC 3648 [section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7)), which changes the order of
 * the members in a collection, or what the order means.
 *
 * [OrderedCollectionTest] has everything else about ordered collections.
 */
class OrderpatchTest {
    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc3648.html#section-7.1):
     *
     * > As the DAV:order-member elements are required to be processed in the order they appear in the request, two.html
     * > is moved to the beginning of the ordering, and then one.html is moved to the beginning of the ordering. Then
     * > three.html is moved to the end of the ordering, and finally four.html is moved to the end of the ordering.
     *
     * The collection starts in the order of the RFC, and must end in the one that the RFC gives, with the new type.
     */
    @Test
    fun `7_1 the example`() = webDavTest {
        orderedCollection("/coll-1", "three.html", "four.html", "one.html", "two.html")
        val response = orderpatch(
            "/coll-1/",
            type("http://example.org/inorder.ord") +
                place("two.html", "<first/>") + place("one.html", "<first/>") +
                place("three.html", "<last/>") + place("four.html", "<last/>"),
        )
        assertEquals(200, response.status.value)
        assertEquals("http://example.org/inorder.ord", orderingType("/coll-1/"))
        assertEquals(listOf("one.html", "two.html", "three.html", "four.html"), members("/coll-1"))
    }

    /**
     * [Section 7.2](https://www.rfc-editor.org/rfc/rfc3648.html#section-7.2):
     *
     * > Because ORDERPATCH is an atomic method, the request to reposition nunavut.desc (which would otherwise have
     * > succeeded) failed as well, but does not need to be expressed in the multistatus response body.
     *
     * The second instruction names a file that does not exist. The answer must have only the member that could not be
     * moved, with 403 and the condition code. The first instruction must not have had an effect either.
     *
     * The RFC puts the condition code into the description. RFC 4918 has an `error` element for it
     * ([RFC 4918 section 14.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.5)), and that is where kdav puts
     * it.
     */
    @Test
    fun `7_2 the example of a failure`() = webDavTest {
        val order = listOf(
            "nunavut.map", "nunavut.img", "baffin.map", "baffin.desc", "baffin.img", "iqaluit.map", "nunavut.desc",
            "iqaluit.img", "iqaluit.desc",
        )
        orderedCollection("/coll-1", *order.toTypedArray())
        val instructions =
            place("nunavut.desc", after("nunavut.map")) + place("iqaluit.map", after("pangnirtung.img"))
        val result = multiStatus(orderpatch("/coll-1/", instructions))
        assertEquals(listOf("/coll-1/iqaluit.map"), result.hrefs)
        assertEquals("HTTP/1.1 403 Forbidden", result.status("/coll-1/iqaluit.map"))
        assertEquals(davName("segment-must-identify-member"), result.error("/coll-1/iqaluit.map"))
        assertEquals(order, members("/coll-1")) // nothing was changed
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > If an ORDERPATCH request does not change the ordering semantics, any member positions not specified in the
     * > request MUST remain unchanged.
     *
     * The examples of the RFC have only `first`, `last` and `after`. Here one of five members goes before another and
     * one goes after another. The other three must stay in the same order, and the type must stay the same.
     */
    @Test
    fun `7 members can go before and after others, and the rest do not move`() = webDavTest {
        orderedCollection("/c", "1", "2", "3", "4", "5")
        assertEquals(200, orderpatch("/c", place("5", before("2")) + place("1", after("3"))).status.value)
        assertEquals(listOf("5", "2", "3", "1", "4"), members("/c"))
        assertEquals("DAV:custom", orderingType("/c/"))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > The server MUST apply the changes in the order they appear in the order XML element.
     *
     * One member is moved twice: to the beginning, and at last to the end. In between, another is put before it, which
     * only has the right effect if the first change has been made. The result happens to be the order at the start, so
     * a server that looked only at the last instruction for each member would get another one.
     */
    @Test
    fun `7 changes are made in the order that they are in`() = webDavTest {
        orderedCollection("/c", "1", "2", "3")
        val instructions = place("3", "<first/>") + place("1", before("3")) + place("3", "<last/>")
        assertEquals(200, orderpatch("/c", instructions).status.value)
        assertEquals(listOf("1", "2", "3"), members("/c"))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > A request to reposition a collection member to the same place in the ordering is not an error.
     *
     * All four kinds of positions are tried with a member that is there already.
     */
    @Test
    fun `7 it is not an error to put a member where it is`() = webDavTest {
        orderedCollection("/c", "1", "2", "3")
        for (instruction in listOf(
            place("1", "<first/>"), place("3", "<last/>"), place("1", before("2")), place("2", after("1")),
        )) {
            assertEquals(200, orderpatch("/c", instruction).status.value, instruction)
            assertEquals(listOf("1", "2", "3"), members("/c"), instruction)
        }
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > If an ORDERPATCH request changes the ordering semantics, but does not completely specify the order of the
     * > collection members, the server MUST assign a position in the ordering to each collection member for which a
     * > position was not specified. These server-assigned positions MUST follow the last position specified by the
     * > client.
     *
     * Both members in the request are put last. As the collection has four, they would come after the other two if
     * nothing else were done. The new type gives the order another meaning, so the members that the client has not
     * looked at must come after those that it has. The order of the rest is up to the server, so the test compares them
     * without it.
     */
    @Test
    fun `7 members without a position come last when the type changes`() = webDavTest {
        orderedCollection("/c", "1", "2", "3", "4")
        val content = type("urn:new") + place("4", "<last/>") + place("3", "<last/>")
        assertEquals(200, orderpatch("/c", content).status.value)
        assertEquals(listOf("4", "3"), members("/c").take(2))
        assertEquals(setOf("1", "2"), members("/c").drop(2).toSet())
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > If an ORDERPATCH request does not change the ordering semantics, any member positions not specified in the
     * > request MUST remain unchanged.
     *
     * The request has a type, but it is the one that the collection has already. So this is not a change, and the rule
     * of the test above does not apply.
     */
    @Test
    fun `7 members without a position do not move when the type is the same`() = webDavTest {
        orderedCollection("/c", "1", "2", "3")
        assertEquals(200, orderpatch("/c", type("DAV:custom") + place("1", "<last/>")).status.value)
        assertEquals(listOf("2", "3", "1"), members("/c"))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > The ORDERPATCH method is used to change the ordering semantics of a collection, to change the order of the
     * > collection's members in the ordering, or both.
     *
     * The members existed before there was an order. The one in the request must come first, and the order of the
     * others is up to the server. When the collection has become unordered again, `Position` must be refused, so the
     * change is more than a new value of the property.
     */
    @Test
    fun `7 an unordered collection can become ordered, and the reverse`() = webDavTest {
        send("MKCOL", "/c")
        for (name in listOf("1", "2", "3")) send("PUT", "/c/$name", "x")
        assertEquals(200, orderpatch("/c/", type("DAV:custom") + place("3", "<first/>")).status.value)
        assertEquals("DAV:custom", orderingType("/c/"))
        assertEquals("3", members("/c").first())
        assertEquals(200, orderpatch("/c/", type("DAV:unordered")).status.value)
        assertEquals("DAV:unordered", orderingType("/c/"))
        assertEquals(409, status("PUT", "/c/4", "Position" to "first", body = "x"))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > (DAV:collection-must-be-ordered): see Section 6.1.
     *
     * This also applies if the request sets the type to `DAV:unordered` and wants an order at the same time. Every
     * member that could not be moved must be in the answer with the condition code. A collection must have the slash at
     * the end of its URL, as in every listing.
     */
    @Test
    fun `7 members of an unordered collection cannot be moved`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/1")
        send("PUT", "/c/2", "x")
        val instructions = place("1", "<first/>") + place("2", "<first/>")
        for (content in listOf(instructions, type("DAV:unordered") + instructions)) {
            val result = multiStatus(orderpatch("/c", content))
            assertEquals(listOf("/c/1/", "/c/2"), result.hrefs)
            for (href in result.hrefs) {
                assertEquals("HTTP/1.1 409 Conflict", result.status(href))
                assertEquals(davName("collection-must-be-ordered"), result.error(href))
            }
        }
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > (DAV:segment-must-identify-member): see Section 6.1.
     *
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > If an ORDERPATCH request fails, the server state preceding the request MUST be restored.
     *
     * The member does not exist, or is to go before or after itself, or before one that does not exist. In each request
     * there is a new type and a valid instruction before the bad one. Neither may have an effect, and only the bad one
     * is in the answer.
     */
    @Test
    fun `7 only other members can be used for a position`() = webDavTest {
        orderedCollection("/c", "1", "2")
        for ((segment, position) in listOf(
            "missing" to "<first/>", "1" to after("1"), "1" to before("1"), "1" to before("missing"),
        )) {
            val content = type("urn:new") + place("2", "<first/>") + place(segment, position)
            val result = multiStatus(orderpatch("/c", content))
            assertEquals(listOf("/c/$segment"), result.hrefs)
            assertEquals(davName("segment-must-identify-member"), result.error("/c/$segment"))
        }
        assertEquals(listOf("1", "2"), members("/c"))
        assertEquals("DAV:custom", orderingType("/c/"))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > PCDATA value: segment, as defined in section 3.3 of \[RFC2396\].
     *
     * The name has a space and an accent, both escaped. A name without its escapes would not be valid here.
     */
    @Test
    fun `7 segments are encoded as in a URL`() = webDavTest {
        orderedCollection("/c", "1", "a%20%C3%A9")
        assertEquals(200, orderpatch("/c", place("a%20%C3%A9", before("1"))).status.value)
        assertEquals(listOf("a%20%C3%A9", "1"), members("/c"))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > The request body MUST be DAV:orderpatch element. `<!ELEMENT orderpatch (ordering-type?, order-member*) >`
     * > `<!ELEMENT order-member (segment, position) >` `<!ELEMENT position (first | last | before | after)>`
     *
     * The first list has mistakes inside the element: a part is missing, a position is empty or there are two, a
     * segment has a slash, or the type is not a URI. The second has bodies that are no `orderpatch` at all: nothing,
     * another element, the right one without its namespace, and plain text. The order must be the same at the end.
     */
    @Test
    fun `7 the body must be an orderpatch`() = webDavTest {
        orderedCollection("/c", "1", "2")
        for (content in listOf(
            "<order-member><segment>1</segment></order-member>",
            "<order-member><position><last/></position></order-member>",
            place("1", ""),
            place("1", "<first/><last/>"),
            place("1", "<after/>"),
            place("a/b", "<last/>"),
            "<ordering-type/>",
            type("not a uri"),
        )) {
            assertEquals(400, orderpatch("/c", content).status.value, content)
        }
        for (body in listOf("", "<propfind xmlns='DAV:'/>", "<orderpatch/>", "text")) {
            assertEquals(400, status("ORDERPATCH", "/c", body = body), body)
        }
        assertEquals(listOf("1", "2"), members("/c"))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc3648.html#section-7):
     *
     * > The ORDERPATCH method is used to change the ordering semantics of a collection
     *
     * A file does not support the method. So the answer is 405, with the methods that it does support in `Allow`
     * ([RFC 9110 section 15.5.6](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.6)). Where nothing exists, it
     * is 404.
     */
    @Test
    fun `7 only collections have an order`() = webDavTest {
        send("PUT", "/a", "x")
        val response = orderpatch("/a", type("DAV:custom"))
        assertEquals(405, response.status.value)
        assertContains(response.headers["Allow"]!!, "PROPFIND")
        assertEquals(404, orderpatch("/missing", type("DAV:custom")).status.value)
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc3648.html#section-4):
     *
     * > An ordering is considered to be part of the state of a collection resource. Consequently, the ordering ... is
     * > protected by locks or access control constraints on the collection.
     *
     * The order cannot be changed without the token of the collection's lock, and can with it.
     */
    @Test
    fun `4 a locked collection needs its token`() = webDavTest {
        orderedCollection("/c", "1", "2")
        val token = lockToken("/c/", "Depth" to "0")
        val response = orderpatch("/c/", place("1", "<last/>"))
        assertEquals(423, response.status.value)
        assertEquals("lock-token-submitted", error(response).first)
        assertEquals(200, orderpatch("/c/", place("1", "<last/>"), "If" to "(<$token>)").status.value)
        assertEquals(listOf("2", "1"), members("/c"))
    }
}
