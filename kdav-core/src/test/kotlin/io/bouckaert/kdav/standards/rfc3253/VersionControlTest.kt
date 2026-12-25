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

/**
 * VERSION-CONTROL (RFC 3253 [section 3.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.5)), and what a version
 * is ([section 2.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-2.2)).
 *
 * A version is a resource of its own with a copy of what the file was at one moment. In kdav this is the file in a ZFS
 * snapshot. What a client can do with versions is in the other classes of this package.
 */
class VersionControlTest {
    /** A PROPPATCH body that sets a dead property. */
    private val property =
        "<propertyupdate xmlns='DAV:'><set><prop><x xmlns='urn:x'>1</x></prop></set></propertyupdate>"

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.5):
     *
     * > (DAV:put-under-version-control): If the request-URL identified a versionable resource at the time of the
     * > request, the request MUST have created a new version history and MUST have created a new version resource in
     * > that version history. The resource MUST have a DAV:checked-in property that identifies the new version. The
     * > content, dead properties, and DAV:resourcetype of the new version MUST be the same as those of the resource.
     *
     * The file has a media type and a dead property. Before the request there is no `checked-in`. Afterwards it has the
     * URL of a version, which must have the same content, type and property, and be the only one in the report of all
     * versions.
     */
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

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.5):
     *
     * > If a request body is included, it MUST be a DAV:version-control XML element.
     *
     * Another element and broken XML get 400, and the file must not be under version control after them. The right
     * element must be accepted, just like no body.
     */
    @Test
    fun `3_5 the body can be a version-control element`() = webDavTest {
        send("PUT", "/a", "one")
        assertEquals(400, status("VERSION-CONTROL", "/a", body = "<checkin xmlns='DAV:'/>"))
        assertEquals(400, status("VERSION-CONTROL", "/a", body = "<version-control"))
        assertNull(checkedIn("/a"))
        assertEquals(200, status("VERSION-CONTROL", "/a", body = "<version-control xmlns='DAV:'/>"))
        assertNotNull(checkedIn("/a"))
    }

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.5):
     *
     * > (DAV:must-not-change-existing-checked-in-out): If the request-URL identified a resource already under version
     * > control at the time of the request, the request MUST NOT change the DAV:checked-in or DAV:checked-out property
     * > of that version-controlled resource.
     *
     * "This allows a client to be unaware of whether or not a server automatically puts a resource under version
     * control when it is created." So the request must succeed, once while the file is checked in and once while it is
     * checked out, and create no version either time.
     */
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

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.5):
     *
     * > It can be applied to a versionable resource or to a version-controlled resource.
     *
     * Where nothing exists, the answer is 404. A collection cannot have versions in kdav (D-3253-16 in PLAN.md), so the
     * method is not allowed there, and must not be in `Allow` either.
     */
    @Test
    fun `3_5 there has to be something that can have versions`() = webDavTest {
        assertEquals(404, status("VERSION-CONTROL", "/a"))
        send("MKCOL", "/c")
        val response = send("VERSION-CONTROL", "/c/")
        assertEquals(405, response.status.value)
        assertFalse("VERSION-CONTROL" in response.headers["Allow"]!!)
    }

    /**
     * [Section 2.2.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-2.2.1):
     *
     * > Since the version-controlled resource and the version resource are separate, distinct resources, when a method
     * > is applied to a version-controlled resource, it is only applied to that version-controlled resource, and is not
     * > applied to the version resource
     *
     * The file gets new content and a property. The version must have the old content and no property. The two also
     * have different ids (RFC 5842).
     */
    @Test
    fun `2_2_1 the version and the file are separate resources`() = webDavTest {
        val version = versionedFile("/a")
        send("PUT", "/a", "two")
        proppatch("/a", property)
        assertEquals("one", text(version))
        assertFalse(propfind(version).properties(version).keys.any { it.localPart == "x" })
        assertNotEquals(resourceId("/a"), resourceId(version))
    }

    /**
     * [Section 1.3](https://www.rfc-editor.org/rfc/rfc3253.html#section-1.3):
     *
     * > The server allocates a distinct new URL for each new version, and this URL will never be used to identify any
     * > resource other than that version. The content and dead properties of a version never change.
     *
     * The file has two versions and is deleted. Both must still be readable. Then another file is created at the same
     * URL and put under version control. Its version must get a third URL, the old ones must have their old content,
     * and the two histories must not be mixed.
     */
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

    /**
     * [Section 2.2.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-2.2.2):
     *
     * > When the checked-out resource is checked in, a new version is created in the version history of that
     * > version-controlled resource. The version that was checked out is remembered as the predecessor of the new
     * > version.
     *
     * The second version comes from a change of the content, and the third from a change of a property only. The report
     * must have all three in the order in which they were made, with the right content.
     */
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

    /**
     * [Section 1.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-1.8):
     *
     * > the method MUST fail with a 423 (Locked) status if the resource is write-locked and the appropriate token is
     * > not specified in an If request header.
     *
     * Without the token the file must not be under version control afterwards. The last request would change nothing,
     * because the file has a version already, and still needs the token.
     */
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

    /**
     * [RFC 9110 section 13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1):
     *
     * > An origin server that evaluates an If-Match condition MUST NOT perform the requested method if the condition
     * > evaluates to false.
     *
     * RFC 3253 does not mention conditions, but they apply to every method. A false `If-Match` gets 412, and the file
     * must not be under version control.
     */
    @Test
    fun `the conditions in a request count`() = webDavTest {
        send("PUT", "/a", "one")
        assertEquals(412, status("VERSION-CONTROL", "/a", "If-Match" to "\"other\""))
        assertNull(checkedIn("/a"))
        versionControl("/a")
    }
}
