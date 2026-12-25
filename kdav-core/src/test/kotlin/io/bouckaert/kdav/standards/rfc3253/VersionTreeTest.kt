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

/**
 * The report `version-tree` (RFC 3253 [section 3.7](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.7)), which
 * lists all versions of a file.
 *
 * This is the only way to find them, because no collection has them as members. Reports in general are in [ReportTest].
 */
class VersionTreeTest {
    /**
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.7):
     *
     * > The DAV:version-tree report describes the requested properties of all the versions in the version history of a
     * > version. ... MUST contain a DAV:response element for each version in the version history of the version
     * > identified by the request-URL.
     *
     * The two versions have content of different length, so a server that reported the file itself twice would be
     * noticed. The successor of the first must be the second. The last property does not exist in kdav (D-3253-2 in
     * PLAN.md) and is reported with 404.
     */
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

    /**
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.7):
     *
     * > If the report is requested for a version-controlled resource, it is redirected to its DAV:checked-in or
     * > DAV:checked-out version.
     *
     * The report is requested from the file and from each version. It must be the same while the file has changes that
     * are in no version yet, because those are not a version. After CHECKIN there is one more.
     */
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

    /**
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.7):
     *
     * > ANY value: a sequence of zero or more elements, with at most one DAV:prop element.
     *
     * There are no properties to report, so each `response` has the URL and a status.
     */
    @Test
    fun `3_7 without a prop element the report only lists the versions`() = webDavTest {
        val version = versionedFile("/a")
        val result = multiStatus(send("REPORT", "/a", "<version-tree xmlns='DAV:'/>"))
        assertEquals(listOf(version), result.hrefs)
        assertEquals("HTTP/1.1 200 OK", result.status(version))
    }

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.6):
     *
     * > (DAV:supported-report): The specified report MUST be supported by the resource identified by the request-URL.
     *
     * The same goes for a collection. Both must have the condition code.
     */
    @Test
    fun `3_6 a file that is not under version control has no version tree`() = webDavTest {
        send("PUT", "/a", "one")
        for (path in listOf("/a", "/")) {
            val response = send("REPORT", path, "<version-tree xmlns='DAV:'/>")
            assertEquals(403, response.status.value)
            assertEquals("supported-report", error(response).first)
        }
    }

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.6):
     *
     * > The request MUST be applied separately to the collection itself and to all members of the collection that
     * > satisfy the Depth value.
     *
     * A file is not a collection, so the header must neither be an error nor change anything.
     */
    @Test
    fun `3_6 a file has no members, so any depth is the same`() = webDavTest {
        val version = versionedFile("/a")
        for (depth in listOf("0", "1", "infinity")) {
            val response = send("REPORT", "/a", "<version-tree xmlns='DAV:'/>") { headers["Depth"] = depth }
            assertEquals(listOf(version), multiStatus(response).hrefs, depth)
        }
    }

    /**
     * [Section 3.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.8):
     *
     * > If there are DAV:property elements nested within a DAV:property element, then every DAV:href in the value of
     * > the corresponding property is replaced by a DAV:response element whose DAV:prop elements report the values of
     * > the properties identified by the nested DAV:property elements.
     *
     * One request goes from the file to its present version, from there to the one before, and asks for its length.
     * "first" has five letters, and "two" has three.
     */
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
