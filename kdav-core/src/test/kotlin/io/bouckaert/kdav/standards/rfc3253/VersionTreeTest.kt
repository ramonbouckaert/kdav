package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.checkIn
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.nextVersion
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.versionTree
import io.bouckaert.kdav.versionedFile
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VersionTreeTest {
    @Test
    fun `3_7 the report has every version with the properties that were asked for`() = webDavTest {
        val first = versionedFile("/a")
        val second = nextVersion("/a", "second")
        val result = versionTree("/a", "<getcontentlength/><successor-set/><creator-displayname/>")
        assertEquals(listOf(first, second), result.hrefs)
        assertEquals("3", result.value(first, "getcontentlength"))
        assertEquals("6", result.value(second, "getcontentlength"))
        val successors = result.properties(first).getValue(davName("successor-set")).childElements
        assertEquals(listOf(davName("href") to second), successors.map { it.qName to it.textContent })
        assertEquals(setOf(davName("creator-displayname")), result.properties(first, 404).keys)
    }

    @Test
    fun `3_7 any version gives the same report as the file, checked in or out`() = webDavTest {
        val first = versionedFile("/a")
        val second = nextVersion("/a", "two")
        for (path in listOf("/a", first, second)) assertEquals(listOf(first, second), versionTree(path).hrefs, path)
        send("PUT", "/a", "three")
        for (path in listOf("/a", first, second)) assertEquals(listOf(first, second), versionTree(path).hrefs, path)
        val third = checkIn("/a")
        assertEquals(listOf(first, second, third), versionTree(first).hrefs)
    }

    @Test
    fun `3_7 without a prop element the report only lists the versions`() = webDavTest {
        val version = versionedFile("/a")
        val result = multiStatus(send("REPORT", "/a", "<version-tree xmlns='DAV:'/>"))
        assertEquals(listOf(version), result.hrefs)
        assertEquals("HTTP/1.1 200 OK", result.status(version))
    }

    @Test
    fun `3_6 a file that is not under version control has no version tree`() = webDavTest {
        send("PUT", "/a", "one")
        for (path in listOf("/a", "/")) {
            val response = send("REPORT", path, "<version-tree xmlns='DAV:'/>")
            assertEquals(403, response.status.value)
            assertEquals("supported-report", error(response).first)
        }
    }

    @Test
    fun `3_6 a file has no members, so any depth is the same`() = webDavTest {
        val version = versionedFile("/a")
        for (depth in listOf("0", "1", "infinity")) {
            val response = send("REPORT", "/a", "<version-tree xmlns='DAV:'/>") { headers["Depth"] = depth }
            assertEquals(listOf(version), multiStatus(response).hrefs, depth)
        }
    }

    @Test
    fun `3_8 expand-property follows the links between versions`() = webDavTest {
        versionedFile("/a", "first")
        nextVersion("/a", "two")
        val body = "<expand-property xmlns='DAV:'><property name='checked-in'><property name='predecessor-set'>" +
            "<property name='getcontentlength'/></property></property></expand-property>"
        val checkedIn = multiStatus(send("REPORT", "/a", body)).properties("/a").getValue(davName("checked-in"))
        assertTrue(checkedIn.textContent.contains("5"), checkedIn.textContent)
        assertEquals(davName("response"), checkedIn.childElements.single().qName)
    }
}
