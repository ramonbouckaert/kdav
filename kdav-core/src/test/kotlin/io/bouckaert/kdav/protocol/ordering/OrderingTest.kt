package io.bouckaert.kdav.protocol.ordering

import io.bouckaert.kdav.Privilege.Bind
import io.bouckaert.kdav.namesRoot
import io.bouckaert.kdav.place
import io.bouckaert.kdav.userWithout
import io.bouckaert.kdav.webDavTest
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** kdav's own choices in ordering collections. RFC conformance is tested in `standards`. */
class OrderingTest {
    @Test
    fun `an order that is too big is reported for what could not be changed`() = webDavTest {
        orderedCollection("/c", "a", "b")
        val type = "<ordering-type><href>urn:${"x".repeat(20_000)}</href></ordering-type>"
        val result = multiStatus(orderpatch("/c", type + place("b", "<first/>")))
        assertEquals(listOf("/c/"), result.hrefs)
        assertEquals("HTTP/1.1 507 Insufficient Storage", result.status("/c/"))
        assertEquals(507, status("MKCOL", "/d", "Ordering-Type" to "urn:" + "x".repeat(7_000).repeat(3)))
        assertFalse(isMapped("/d"))
        assertEquals(listOf("a", "b"), members("/c"))
    }

    @Test
    fun `everything that fails has the path that the client has used`() = webDavTest(dataset = namesRoot) {
        orderedCollection("/c", "a")
        val type = "<ordering-type><href>urn:${"x".repeat(20_000)}</href></ordering-type>"
        assertEquals(listOf("/C/"), multiStatus(orderpatch("/C", type)).hrefs)
        assertEquals(listOf("/C/b"), multiStatus(orderpatch("/C", place("b", "<first/>"))).hrefs)
    }

    @Test
    fun `a position needs permission to change the collection`() {
        webDavTest(user = { userWithout("alice", setOf(Bind)) }) {
            directory.resolve("a").writeText("x")
            Files.setAttribute(directory, "user:kdav.order", ByteBuffer.wrap("DAV:custom\na".toByteArray()))
            assertEquals(204, status("PUT", "/a", body = "x"))
            assertEquals(403, status("PUT", "/a", "Position" to "first", body = "x"))
        }
    }

    @Test
    fun `a position is one of those that are known`() = webDavTest {
        orderedCollection("/c", "a", "b")
        val unknown = "<x xmlns='urn:x'/>"
        assertEquals(400, orderpatch("/c", place("b", unknown)).status.value)
        assertEquals(400, orderpatch("/c", place("b", "<first/><last/>")).status.value)
        assertEquals(listOf("a", "b"), members("/c"))
        assertEquals(200, orderpatch("/c", place("b", "$unknown<first/>")).status.value)
        assertEquals(listOf("b", "a"), members("/c"))
    }
}
