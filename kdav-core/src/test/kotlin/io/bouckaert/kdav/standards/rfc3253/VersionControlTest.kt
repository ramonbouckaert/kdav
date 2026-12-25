package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.checkIn
import io.bouckaert.kdav.checkedIn
import io.bouckaert.kdav.checkedOut
import io.bouckaert.kdav.nextVersion
import io.bouckaert.kdav.property
import io.bouckaert.kdav.versionControl
import io.bouckaert.kdav.versionTree
import io.bouckaert.kdav.versionedFile
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VersionControlTest {
    private val property =
        "<propertyupdate xmlns='DAV:'><set><prop><x xmlns='urn:x'>1</x></prop></set></propertyupdate>"

    @Test
    fun `3_5 a file is put under version control`() = webDavTest {
        send("PUT", "/a", "one") { headers["Content-Type"] = "application/x-test" }
        proppatch("/a", property)
        assertNull(checkedIn("/a"))
        val response = send("VERSION-CONTROL", "/a")
        assertEquals(200, response.status.value)

        // put-under-version-control: the new version is the same as the file.
        val version = assertNotNull(checkedIn("/a"))
        assertNotEquals("/a", version)
        val content = send("GET", version)
        assertEquals("one", text(version))
        assertEquals("application/x-test", content.headers["Content-Type"])
        assertEquals("1", property(version, "x", "urn:x").textContent)
        assertEquals(0, property(version, "resourcetype").childNodes.length)
        assertEquals(listOf(version), versionTree("/a").hrefs)
    }

    @Test
    fun `3_5 the body can be a version-control element`() = webDavTest {
        send("PUT", "/a", "one")
        assertEquals(400, status("VERSION-CONTROL", "/a", body = "<checkin xmlns='DAV:'/>"))
        assertEquals(400, status("VERSION-CONTROL", "/a", body = "<version-control"))
        assertNull(checkedIn("/a"))
        assertEquals(200, status("VERSION-CONTROL", "/a", body = "<version-control xmlns='DAV:'/>"))
        assertNotNull(checkedIn("/a"))
    }

    @Test
    fun `3_5 a file that is already under version control stays as it is`() = webDavTest {
        val first = versionedFile("/a")
        assertEquals(200, status("VERSION-CONTROL", "/a"))
        assertEquals(first, checkedIn("/a"))
        send("PUT", "/a", "two")
        assertEquals(200, status("VERSION-CONTROL", "/a"))
        assertEquals(first, checkedOut("/a")) // must-not-change-existing-checked-in-out
        assertNull(checkedIn("/a"))
        assertEquals(listOf(first), versionTree("/a").hrefs)
    }

    @Test
    fun `3_5 there has to be something that can have versions`() = webDavTest {
        assertEquals(404, status("VERSION-CONTROL", "/a"))
        send("MKCOL", "/c")
        val response = send("VERSION-CONTROL", "/c/")
        assertEquals(405, response.status.value)
        assertFalse("VERSION-CONTROL" in response.headers["Allow"]!!)
    }

    @Test
    fun `2_2_1 the version and the file are separate resources`() = webDavTest {
        val version = versionedFile("/a")
        send("PUT", "/a", "two")
        proppatch("/a", property)
        assertEquals("one", text(version))
        assertFalse(propfind(version).properties(version).keys.any { it.localPart == "x" })
        assertNotEquals(resourceId("/a"), resourceId(version))
    }

    @Test
    fun `2_2_1 a version stays when the file is deleted, and its URL never leads to anything else`() = webDavTest {
        val version = versionedFile("/a")
        val second = nextVersion("/a", "two")
        assertEquals(204, status("DELETE", "/a"))
        assertEquals("one", text(version))
        val other = versionedFile("/a", "other")
        assertEquals(3, setOf(version, second, other).size)
        assertEquals("one", text(version))
        assertEquals("two", text(second))
        assertEquals(listOf(other), versionTree("/a").hrefs)
        assertEquals(listOf(version, second), versionTree(version).hrefs)
    }

    @Test
    fun `2_2_2 each version has the one that was changed as its predecessor`() = webDavTest {
        val first = versionedFile("/a")
        val second = nextVersion("/a", "two")
        assertEquals(second, checkedIn("/a"))
        proppatch("/a", property)
        assertEquals(second, checkedOut("/a"))
        val third = checkIn("/a")
        assertEquals(listOf(first, second, third), versionTree("/a").hrefs)
        assertEquals(listOf("one", "two", "two"), listOf(first, second, third).map { text(it) })
    }

    @Test
    fun `1_8 a locked file needs the token`() = webDavTest {
        send("PUT", "/a", "one")
        val token = lockToken("/a")
        val refused = send("VERSION-CONTROL", "/a")
        assertEquals(423, refused.status.value)
        assertEquals("lock-token-submitted" to listOf("/a"), error(refused))
        assertNull(checkedIn("/a"))
        assertEquals(200, status("VERSION-CONTROL", "/a", "If" to "(<$token>)"))
        assertNotNull(checkedIn("/a"))
        assertEquals(423, status("VERSION-CONTROL", "/a"))
    }

    @Test
    fun `the conditions in a request count`() = webDavTest {
        send("PUT", "/a", "one")
        assertEquals(412, status("VERSION-CONTROL", "/a", "If-Match" to "\"other\""))
        assertNull(checkedIn("/a"))
        versionControl("/a")
    }
}
