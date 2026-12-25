package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.checkIn
import io.bouckaert.kdav.checkedIn
import io.bouckaert.kdav.checkedOut
import io.bouckaert.kdav.nextVersion
import io.bouckaert.kdav.property
import io.bouckaert.kdav.update
import io.bouckaert.kdav.versionControl
import io.bouckaert.kdav.versionHrefs
import io.bouckaert.kdav.versionTree
import io.bouckaert.kdav.versionedFile
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateTest {
    private fun set(value: String, name: String = "x") =
        "<propertyupdate xmlns='DAV:'><set><prop><$name xmlns='urn:x'>$value</$name></prop></set></propertyupdate>"

    @Test
    fun `7_1 the file gets the content and dead properties of the version`() = webDavTest {
        send("PUT", "/a", "one") {
            headers["Content-Type"] = "application/x-one"
            headers["Content-Language"] = "en"
        }
        proppatch("/a", set("1"))
        val first = versionControl("/a")
        send("PUT", "/a", "second") {
            headers["Content-Type"] = "application/x-two"
            headers["Content-Language"] = "nl"
        }
        proppatch("/a", set("2"))
        proppatch("/a", set("only in the second", "y"))
        val second = checkIn("/a")

        val response = update("/a", first)
        assertEquals("no-cache", response.headers["Cache-Control"])
        val result = multiStatus(response)
        assertEquals(listOf("/a"), result.hrefs)
        assertEquals("HTTP/1.1 200 OK", result.status("/a"))

        val content = send("GET", "/a")
        assertEquals("one", text("/a"))
        assertEquals("application/x-one", content.headers["Content-Type"])
        assertEquals("en", content.headers["Content-Language"])
        assertEquals("1", property("/a", "x", "urn:x").textContent)
        assertFalse(propfind("/a").properties("/a").keys.any { it.localPart == "y" })
        assertEquals(first, checkedIn("/a"))
        assertEquals(listOf(first, second), versionTree("/a").hrefs)

        // And forward again.
        multiStatus(update("/a", second))
        assertEquals("second", text("/a"))
        assertEquals("only in the second", property("/a", "y", "urn:x").textContent)
        assertEquals(second, checkedIn("/a"))
        assertEquals(listOf(first, second), versionTree("/a").hrefs)
    }

    @Test
    fun `7_1 the properties that were asked for are reported`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "second")
        val result = multiStatus(update("/a", first, "<checked-in/><getcontentlength/><x xmlns='urn:x'/>"))
        assertEquals(first, result.value("/a", "checked-in"))
        assertEquals("3", result.value("/a", "getcontentlength"))
        assertEquals(listOf("x"), result.properties("/a", 404).keys.map { it.localPart })
    }

    @Test
    fun `7_1 the version that the file is already`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(listOf("/a"), multiStatus(update("/a", version)).hrefs)
        assertEquals(version, checkedIn("/a"))
    }

    @Test
    fun `7_1 the file must be checked in`() = webDavTest {
        val first = versionedFile("/a")
        val second = nextVersion("/a", "two")
        send("PUT", "/a", "not in any version")
        val response = update("/a", first)
        assertEquals(409, response.status.value)
        assertEquals("must-be-checked-in", error(response).first)
        assertEquals("not in any version", text("/a"))
        assertEquals(second, checkedOut("/a"))
    }

    @Test
    fun `7_1 the version must be one of this file`() = webDavTest {
        val version = versionedFile("/a")
        val other = versionedFile("/b", "other")
        val unknown = version.replaceAfterLast("-", "0".repeat(32)) + "/a"
        val wrongPath = version.replace("/a", "/b")
        for (href in listOf(other, unknown, "/b", "/nothing", wrongPath, "http://example.com$version")) {
            val response = update("/a", href)
            assertEquals(403, response.status.value, href)
            assertEquals("update-content-and-properties", error(response).first)
        }
        assertEquals("one", text("/a"))
        assertEquals(version, checkedIn("/a"))
    }

    @Test
    fun `7_1 the body must name a version`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(400, status("UPDATE", "/a"))
        assertEquals(400, status("UPDATE", "/a", body = "<update xmlns='DAV:'/>"))
        assertEquals(400, status("UPDATE", "/a", body = "<checkin xmlns='DAV:'/>"))
        assertEquals(404, update("/nothing", version).status.value)
        assertEquals(405, update("/", version).status.value)
    }

    @Test
    fun `7_1 the next version comes from the one that the file was changed back to`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "two")
        nextVersion("/a", "three")
        multiStatus(update("/a", first))
        send("PUT", "/a", "four")
        assertEquals(first, checkedOut("/a"))
        val fourth = checkIn("/a")
        assertEquals(listOf(first), versionHrefs(fourth, "predecessor-set"))
    }

    @Test
    fun `1_8 a locked file needs the token`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "two")
        val token = lockToken("/a")
        assertEquals(423, update("/a", first).status.value)
        assertEquals("two", text("/a"))
        assertEquals(207, update("/a", first, null, "If" to "(<$token>)").status.value)
        assertTrue(activeLocks("/a").any { it.token == token })
        assertEquals("one", text("/a"))
    }

    @Test
    fun `the conditions in a request count`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "two")
        assertEquals(412, update("/a", first, null, "If-Match" to "\"other\"").status.value)
        assertEquals("two", text("/a"))
    }
}
