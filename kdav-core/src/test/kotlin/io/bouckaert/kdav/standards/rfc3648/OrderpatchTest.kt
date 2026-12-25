package io.bouckaert.kdav.standards.rfc3648

import io.bouckaert.kdav.after
import io.bouckaert.kdav.before
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.place
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

private fun type(uri: String) = "<ordering-type><href>$uri</href></ordering-type>"

class OrderpatchTest {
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

    @Test
    fun `7 members can go before and after others, and the rest do not move`() = webDavTest {
        orderedCollection("/c", "1", "2", "3", "4", "5")
        assertEquals(200, orderpatch("/c", place("5", before("2")) + place("1", after("3"))).status.value)
        assertEquals(listOf("5", "2", "3", "1", "4"), members("/c"))
        assertEquals("DAV:custom", orderingType("/c/"))
    }

    @Test
    fun `7 changes are made in the order that they are in`() = webDavTest {
        orderedCollection("/c", "1", "2", "3")
        val instructions = place("3", "<first/>") + place("1", before("3")) + place("3", "<last/>")
        assertEquals(200, orderpatch("/c", instructions).status.value)
        assertEquals(listOf("1", "2", "3"), members("/c"))
    }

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

    @Test
    fun `7 members without a position come last when the type changes`() = webDavTest {
        orderedCollection("/c", "1", "2", "3", "4")
        val content = type("urn:new") + place("4", "<last/>") + place("3", "<last/>")
        assertEquals(200, orderpatch("/c", content).status.value)
        assertEquals(listOf("4", "3"), members("/c").take(2))
        assertEquals(setOf("1", "2"), members("/c").drop(2).toSet())
    }

    @Test
    fun `7 members without a position do not move when the type is the same`() = webDavTest {
        orderedCollection("/c", "1", "2", "3")
        assertEquals(200, orderpatch("/c", type("DAV:custom") + place("1", "<last/>")).status.value)
        assertEquals(listOf("2", "3", "1"), members("/c"))
    }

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

    @Test
    fun `7 segments are encoded as in a URL`() = webDavTest {
        orderedCollection("/c", "1", "a%20%C3%A9")
        assertEquals(200, orderpatch("/c", place("a%20%C3%A9", before("1"))).status.value)
        assertEquals(listOf("a%20%C3%A9", "1"), members("/c"))
    }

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

    @Test
    fun `7 only collections have an order`() = webDavTest {
        send("PUT", "/a", "x")
        val response = orderpatch("/a", type("DAV:custom"))
        assertEquals(405, response.status.value)
        assertContains(response.headers["Allow"]!!, "PROPFIND")
        assertEquals(404, orderpatch("/missing", type("DAV:custom")).status.value)
    }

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
