package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.checkIn
import io.bouckaert.kdav.checkedIn
import io.bouckaert.kdav.checkedOut
import io.bouckaert.kdav.property
import io.bouckaert.kdav.versionControl
import io.bouckaert.kdav.versionHrefs
import io.bouckaert.kdav.versionTree
import io.bouckaert.kdav.versionedFile
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** CHECKIN, which is the one part of `checkout-in-place` that kdav has (D-3253-5). */
class CheckinTest {
    private val property =
        "<propertyupdate xmlns='DAV:'><set><prop><x xmlns='urn:x'>1</x></prop></set></propertyupdate>"

    @Test
    fun `4_4 CHECKIN creates a version from the file`() = webDavTest {
        val first = versionedFile("/a")
        send("PUT", "/a", "two") { headers["Content-Type"] = "application/x-test" }
        proppatch("/a", property)
        val response = send("CHECKIN", "/a", "<checkin xmlns='DAV:'/>")
        assertEquals(201, response.status.value)
        assertEquals("no-cache", response.headers["Cache-Control"])
        val second = response.headers["Location"]!!
        assertNotEquals(first, second)

        // initialize-version-content-and-properties
        assertEquals("two", text(second))
        assertEquals("application/x-test", send("GET", second).headers["Content-Type"])
        assertEquals("1", property(second, "x", "urn:x").textContent)
        assertEquals(listOf(first), versionHrefs(second, "predecessor-set"))
        // checked-in
        assertEquals(second, checkedIn("/a"))
        assertNull(checkedOut("/a"))
    }

    @Test
    fun `4_4 the file must be checked out`() = webDavTest {
        send("PUT", "/a", "one")
        val version = versionedFile("/b")
        for (path in listOf("/a", "/b")) {
            val response = send("CHECKIN", path)
            assertEquals(409, response.status.value)
            assertEquals("must-be-checked-out", error(response).first)
        }
        assertNull(checkedIn("/a"))
        assertEquals(listOf(version), versionTree("/b").hrefs)
    }

    @Test
    fun `4_4 a file cannot be kept checked out`() = webDavTest {
        val version = versionedFile("/a")
        send("PUT", "/a", "two")
        val response = send("CHECKIN", "/a", "<checkin xmlns='DAV:'><keep-checked-out/></checkin>")
        assertEquals(403, response.status.value)
        assertEquals("keep-checked-out", error(response).first)
        assertEquals(version, checkedOut("/a"))
    }

    @Test
    fun `4_4 forks are always allowed`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/a", "two")
        assertEquals(201, status("CHECKIN", "/a", body = "<checkin xmlns='DAV:'><fork-ok/></checkin>"))
    }

    @Test
    fun `4_4 every version gets a new URL, even if it is the same as an old one`() = webDavTest {
        send("PUT", "/a", "one")
        proppatch("/a", property)
        val first = versionControl("/a")
        proppatch("/a", property.replace("1", "2"))
        val second = checkIn("/a")
        proppatch("/a", property)
        val third = checkIn("/a")
        assertEquals(listOf(first, second, third), versionTree("/a").hrefs)
        assertEquals(3, setOf(first, second, third).size)
        assertEquals(listOf(second), versionHrefs(third, "predecessor-set"))
        val values = listOf(first, second, third).map { property(it, "x", "urn:x").textContent }
        assertEquals(listOf("1", "2", "1"), values)
    }

    @Test
    fun `4_4 a request that makes no sense`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/a", "two")
        assertEquals(400, status("CHECKIN", "/a", body = "<update xmlns='DAV:'/>"))
        assertEquals(404, status("CHECKIN", "/b"))
        assertEquals(405, status("CHECKIN", "/"))
        assertEquals(412, status("CHECKIN", "/a", "If-Match" to "\"other\""))
    }

    @Test
    fun `1_8 a locked file needs the token`() = webDavTest {
        val version = versionedFile("/a")
        val token = lockToken("/a")
        send("PUT", "/a", "two") { headers["If"] = "(<$token>)" }
        assertEquals(423, status("CHECKIN", "/a"))
        assertEquals(version, checkedOut("/a"))
        checkIn("/a", "If" to "(<$token>)")
    }
}
