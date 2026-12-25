package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.checkIn
import io.bouckaert.kdav.checkedIn
import io.bouckaert.kdav.checkedOut
import io.bouckaert.kdav.nextVersion
import io.bouckaert.kdav.versionControl
import io.bouckaert.kdav.versionHrefs
import io.bouckaert.kdav.versionTree
import io.bouckaert.kdav.versionedFile
import io.bouckaert.kdav.webDavTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What version control changes about other methods (sections 3.9 to 3.16). */
class VersionedResourceTest {
    private fun set(value: String) =
        "<propertyupdate xmlns='DAV:'><set><prop><x xmlns='urn:x'>$value</x></prop></set></propertyupdate>"

    @Test
    fun `3_9 OPTIONS has version-control everywhere, and only once`() = webDavTest {
        val version = versionedFile("/a")
        send("MKCOL", "/c")
        for (path in listOf("/", "/c/", "/a", version)) {
            val classes = send("OPTIONS", path).headers["DAV"]!!.split(",").map { it.trim() }
            assertEquals(1, classes.count { it == "version-control" }, path)
            assertEquals(1, classes.count { it == "update" }, path) // section 7.2
        }
    }

    @Test
    fun `3_10 PUT checks the file out`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(204, status("PUT", "/a", body = "two"))
        assertEquals(version, checkedOut("/a"))
        assertNull(checkedIn("/a"))
        assertEquals(listOf(version), versionHrefs("/a", "predecessor-set"))
        // A further change makes no difference.
        assertEquals(204, status("PUT", "/a", body = "three"))
        assertEquals(version, checkedOut("/a"))
    }

    @Test
    fun `3_10 PUT of the same content checks the file out too`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(204, status("PUT", "/a", body = "one"))
        assertEquals(version, checkedOut("/a"))
        assertNotEquals(version, checkIn("/a"))
    }

    @Test
    fun `3_10 a request that fails does not check the file out`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(412, status("PUT", "/a", "If-Match" to "\"other\"", body = "two"))
        assertEquals(version, checkedIn("/a"))
    }

    @Test
    fun `3_10 3_12 3_13 3_15 a version cannot be changed, moved or deleted`() = webDavTest {
        val version = versionedFile("/a")
        suspend fun refusal(method: String, body: String? = null) =
            send(method, version, body) { headers["Destination"] = "/b" }.let { it.status.value to error(it).first }

        assertEquals(403 to "cannot-modify-version", refusal("PUT", "two"))
        assertEquals(403 to "cannot-modify-version", refusal("PROPPATCH", set("1")))
        assertEquals(403 to "cannot-rename-version", refusal("MOVE"))
        assertEquals(403 to "no-version-delete", refusal("DELETE"))
        assertEquals("one", text(version))
        assertEquals(404, status("GET", "/b"))
    }

    @Test
    fun `3_12 PROPPATCH checks the file out`() = webDavTest {
        val version = versionedFile("/a")
        proppatch("/a", set("1"))
        assertEquals(version, checkedOut("/a"))
        assertNull(checkedIn("/a"))
    }

    @Ignore("D-3253-13: kdav knows only that the file is the same as its version again")
    @Test
    fun `3_12 a file stays checked out when a property is changed back`() = webDavTest {
        send("PUT", "/a", "one")
        proppatch("/a", set("1"))
        val version = versionControl("/a")
        proppatch("/a", set("2"))
        proppatch("/a", set("1"))
        assertEquals(version, checkedOut("/a"))
    }

    @Test
    fun `3_12 locks and permissions are not dead properties`() = webDavTest {
        val version = versionedFile("/a")
        val token = lockToken("/a")
        assertEquals(version, checkedIn("/a"))
        unlock("/a", token)
        assertEquals(version, checkedIn("/a"))
    }

    @Test
    fun `3_14 COPY does not take the versions along`() = webDavTest {
        versionedFile("/a")
        nextVersion("/a", "two")
        assertEquals(201, transfer("COPY", "/a", "/b").status.value)
        assertNull(checkedIn("/b"))
        assertNull(checkedOut("/b"))
        assertEquals(200, status("VERSION-CONTROL", "/b"))
        assertEquals(1, versionTree("/b").hrefs.size)
        assertEquals(2, versionTree("/a").hrefs.size)
    }

    @Test
    fun `3_14 a copy where a file was deleted does not get its history`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/b", "two")
        send("DELETE", "/a")
        assertEquals(201, transfer("COPY", "/b", "/a").status.value)
        assertNull(checkedIn("/a"))
        assertNull(checkedOut("/a"))
    }

    @Test
    fun `3_14 COPY over a file checks it out`() = webDavTest {
        val version = versionedFile("/a")
        send("PUT", "/b", "two")
        assertEquals(204, transfer("COPY", "/b", "/a").status.value)
        assertEquals(version, checkedOut("/a"))
        val next = checkIn("/a")
        assertEquals("two", text(next))
        assertEquals(listOf(version), versionHrefs(next, "predecessor-set"))
    }

    @Test
    fun `3_14 COPY of a version creates an ordinary file`() = webDavTest {
        send("PUT", "/a", "one")
        proppatch("/a", set("1"))
        val version = versionControl("/a")
        send("PUT", "/a", "two")
        assertEquals(201, transfer("COPY", version, "/b").status.value)
        assertEquals("one", text("/b"))
        assertTrue(propfind("/b").properties("/b").keys.any { it.localPart == "x" })
        assertNull(checkedIn("/b"))
        assertNull(checkedOut("/b"))
        assertEquals(204, status("PUT", "/b", body = "changed"))
    }

    @Ignore("D-3253-3: snapshots have the file only at its old path")
    @Test
    fun `3_15 MOVE keeps the versions`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(201, transfer("MOVE", "/a", "/b").status.value)
        assertEquals(version, checkedIn("/b"))
    }

    @Test
    fun `3_15 a file that is moved does not get the versions of the one that it replaces`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/b", "two")
        assertEquals(204, transfer("MOVE", "/b", "/a").status.value)
        assertNull(checkedIn("/a"))
        assertNull(checkedOut("/a"))
    }

    @Ignore("D-3253-12: a version is made only when a client asks")
    @Test
    fun `3_16 UNLOCK checks in a file that was changed while it was locked`() = webDavTest {
        val version = versionedFile("/a")
        val token = lockToken("/a")
        assertEquals(204, status("PUT", "/a", "If" to "(<$token>)", body = "two"))
        assertEquals(version, checkedOut("/a"))
        assertEquals(204, unlock("/a", token).status.value)
        assertNotEquals(version, assertNotNull(checkedIn("/a")))
    }
}
