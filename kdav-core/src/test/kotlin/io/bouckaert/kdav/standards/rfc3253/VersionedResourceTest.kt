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

/**
 * What version control changes about other methods (RFC 3253
 * [section 3.9](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.9) to
 * [section 3.16](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.16)).
 *
 * kdav checks a file out as soon as it is changed, and leaves it checked out until a client sends CHECKIN. This is the
 * value `checkout` of the property `auto-version`
 * ([section 3.2.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.2.2)).
 */
class VersionedResourceTest {
    /** A PROPPATCH body that sets a dead property to [value]. */
    private fun set(value: String) =
        "<propertyupdate xmlns='DAV:'><set><prop><x xmlns='urn:x'>$value</x></prop></set></propertyupdate>"

    /**
     * [Section 3.9](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.9):
     *
     * > If the server supports the version-control feature, it MUST include "version-control" as a field in the DAV
     * > response header from an OPTIONS request on any resource that supports any versioning properties, reports, or
     * > methods.
     *
     * [Section 7.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-7.2):
     *
     * > If the server supports the update feature, it MUST include "update" as a field in the DAV response header
     *
     * Every resource has some of these properties, so the tokens are needed on collections, files and versions. "Only
     * once" is there because the header is put together from several parts.
     */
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

    /**
     * [Section 3.10](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.10):
     *
     * > (DAV:auto-checkout): If the resource was a checked-in version-controlled resource whose DAV:auto-version
     * > property indicates it should be automatically checked out but not automatically checked in for a modification
     * > request, then the server MUST have automatically checked out the resource prior to executing the request. In
     * > particular, the value of the DAV:checked-out property of the resource MUST be that of the DAV:checked-in
     * > property prior to the request, the DAV:checked-in property MUST have been removed, and the DAV:predecessor-set
     * > property MUST be initialized to be the same as the DAV:checked-out property.
     *
     * All three properties are checked after the PUT. A second PUT must not change them, because the file is checked
     * out already.
     */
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

    /**
     * [Section 3.10](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.10):
     *
     * > the server MUST have automatically checked out the resource prior to executing the request.
     *
     * This depends on the request and not on whether the content is different. It matters for kdav because it finds out
     * by comparing the file with its latest version, where the content alone would show no difference. CHECKIN must
     * then create a version.
     */
    @Test
    fun `3_10 PUT of the same content checks the file out too`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(204, status("PUT", "/a", body = "one"))
        assertEquals(version, checkedOut("/a"))
        assertNotEquals(version, checkIn("/a"))
    }

    /**
     * [Section 3.10](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.10):
     *
     * > If any part of the checkout/update sequence failed, the status from the failed part of the request MUST be
     * > returned, and the server state preceding the request sequence MUST be restored.
     */
    @Test
    fun `3_10 a request that fails does not check the file out`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(412, status("PUT", "/a", "If-Match" to "\"other\"", body = "two"))
        assertEquals(version, checkedIn("/a"))
    }

    /**
     * [Section 3.10](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.10):
     *
     * > (DAV:cannot-modify-version): If the request-URL identifies a version, the request MUST fail.
     *
     * [Section 3.15](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.15):
     *
     * > (DAV:cannot-rename-version): If the request-URL identifies a version, the request MUST fail.
     *
     * [Section 3.13](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.13):
     *
     * > (DAV:no-version-delete): A server MAY fail an attempt to DELETE a version.
     *
     * Each method has its own condition code. The version must have its content at the end, and nothing may be at the
     * destination of the MOVE. An ignored test in [OptionalFeatureTest] says why a version cannot be deleted.
     */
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

    /**
     * [Section 3.12](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.12):
     *
     * > (DAV:auto-checkout): If the request modified a dead property, same semantics as PUT (see Section 3.10).
     *
     * Dead properties are part of a version, so changing one is a change of the file.
     */
    @Test
    fun `3_12 PROPPATCH checks the file out`() = webDavTest {
        val version = versionedFile("/a")
        proppatch("/a", set("1"))
        assertEquals(version, checkedOut("/a"))
        assertNull(checkedIn("/a"))
    }

    /**
     * [Section 3.2.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.2.1):
     *
     * > This property is removed when the resource is checked out, and then added back (identifying a new version) when
     * > the resource is checked back in.
     *
     * The test would change a property and change it back. The file must still be checked out, since nobody has sent
     * CHECKIN.
     */
    @Ignore(
        "kdav does not store whether a file is checked out. It compares the file with its latest version in the " +
            "snapshots. If somebody changes a property and changes it back, the file is the same as that version " +
            "again, so it looks as if it had never been changed, and counts as checked in. To know better, kdav " +
            "would have to record every change, but it deliberately keeps no metadata besides the snapshots. This " +
            "only concerns properties and the content type: writing the content always counts as a change.",
    )
    @Test
    fun `3_12 a file stays checked out when a property is changed back`() = webDavTest {
        send("PUT", "/a", "one")
        proppatch("/a", set("1"))
        val version = versionControl("/a")
        proppatch("/a", set("2"))
        proppatch("/a", set("1"))
        assertEquals(version, checkedOut("/a"))
    }

    /**
     * [Section 3.12](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.12):
     *
     * > If the request modified a dead property
     *
     * kdav stores a lock in an attribute of the file, next to the dead properties. A lock that is taken out and removed
     * must not look like a change of the file.
     */
    @Test
    fun `3_12 locks and permissions are not dead properties`() = webDavTest {
        val version = versionedFile("/a")
        val token = lockToken("/a")
        assertEquals(version, checkedIn("/a"))
        unlock("/a", token)
        assertEquals(version, checkedIn("/a"))
    }

    /**
     * [Section 3.14](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.14):
     *
     * > (DAV:must-not-copy-versioning-property): A property defined by this document MUST NOT have been copied to the
     * > new resource created by this request
     *
     * [Section 3.14](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.14):
     *
     * > the resulting version-controlled resource MUST be associated with a new version history created for that new
     * > version-controlled resource
     *
     * The copy is not under version control. When it is put there, its history has one version, while the original
     * still has two.
     */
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

    /**
     * [Section 3.14](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.14):
     *
     * > that property of the new resource MUST have the default initial value it would have had if the new resource had
     * > been created by a non-versioning method such as PUT or a MKCOL.
     *
     * kdav looks for versions at the path of a file in the snapshots. There is another file at this path in them, so
     * kdav must notice that it is not the same one.
     */
    @Test
    fun `3_14 a copy where a file was deleted does not get its history`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/b", "two")
        send("DELETE", "/a")
        assertEquals(201, transfer("COPY", "/b", "/a").status.value)
        assertNull(checkedIn("/a"))
        assertNull(checkedOut("/a"))
    }

    /**
     * [Section 3.14](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.14):
     *
     * > (DAV:auto-checkout): If the destination is a version-controlled resource, same semantics as PUT (see Section
     * > 3.10).
     *
     * So the file at the destination keeps its history. The next version must have the copied content, and the old
     * version as its predecessor.
     */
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

    /**
     * [Section 3.14](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.14):
     *
     * > (DAV:copy-creates-new-resource): If the source of a COPY is a version-controlled resource or version, and if
     * > there is no resource at the destination of the COPY, then the COPY creates a new non-version-controlled
     * > resource at the destination of the COPY.
     *
     * This is how a client can get back an old version without changing the file. The copy has the content and the
     * property of the version. The last request shows that it can be written to, although everything in a snapshot is
     * read-only.
     */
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

    /**
     * [Section 3.15](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.15):
     *
     * > (DAV:preserve-versioning-properties): When a resource is moved from a source URL to a destination URL, a
     * > property defined by this document MUST have the same value at the destination URL as it had at the source URL.
     *
     * The test would move a file that has a version. The file must have the same version at its new URL.
     */
    @Ignore(
        "kdav finds the versions of a file by looking for its path in the ZFS snapshots, and a snapshot has the file " +
            "only at the path that it had at that time. After a MOVE nothing leads from the new path to the old one, " +
            "so the file has no earlier versions. kdav would have to record every move to follow the file, but it " +
            "deliberately keeps no metadata besides the snapshots. Nothing is lost: the earlier versions can still " +
            "be read at their own URLs.",
    )
    @Test
    fun `3_15 MOVE keeps the versions`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(201, transfer("MOVE", "/a", "/b").status.value)
        assertEquals(version, checkedIn("/b"))
    }

    /**
     * [Section 3.15](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.15):
     *
     * > When a resource is moved from a source URL to a destination URL, a property defined by this document MUST have
     * > the same value at the destination URL as it had at the source URL.
     *
     * The moved file had no versions, so it must have none afterwards. The versions at this path belong to the file
     * that it has replaced.
     */
    @Test
    fun `3_15 a file that is moved does not get the versions of the one that it replaces`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/b", "two")
        assertEquals(204, transfer("MOVE", "/b", "/a").status.value)
        assertNull(checkedIn("/a"))
        assertNull(checkedOut("/a"))
    }

    /**
     * [Section 3.16](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.16):
     *
     * > (DAV:auto-checkin): If the request-URL identified a checked-out version-controlled resource that had been
     * > automatically checked out because of its DAV:auto-version property, the request MUST have created a new version
     * > in the version history of the DAV:checked-out version.
     *
     * The test would change a file under a lock and then remove the lock. The file must be checked in, as a new
     * version.
     */
    @Ignore(
        "kdav makes a version only when a client asks for one, because each needs a snapshot of the whole dataset. " +
            "Programs like Office lock every file that they open, so if UNLOCK made versions, every session would " +
            "leave a snapshot behind that keeps deleted data on the disk. The file stays checked out until a client " +
            "sends CHECKIN, or until something else makes a snapshot.",
    )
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
