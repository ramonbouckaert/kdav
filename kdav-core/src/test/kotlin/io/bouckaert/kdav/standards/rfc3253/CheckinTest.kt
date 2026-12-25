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

/**
 * CHECKIN (RFC 3253 [section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4)), which creates a new
 * version from a file that has been changed.
 *
 * In the RFC it belongs to the feature `checkout-in-place`, and it is the one part of that which kdav has (D-3253-5 in
 * PLAN.md). A file is checked out by changing it, not by CHECKOUT. [OptionalFeatureTest] has the ignored tests for the
 * rest.
 */
class CheckinTest {
    /** A PROPPATCH body that sets a dead property to `1`. */
    private val property =
        "<propertyupdate xmlns='DAV:'><set><prop><x xmlns='urn:x'>1</x></prop></set></propertyupdate>"

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > (DAV:create-version): The request MUST have created a new version in the version history of the DAV:checked-out
     * > version. ... The URL for the new version MUST be returned in a Location response header.
     *
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > (DAV:initialize-version-content-and-properties): The content, dead properties, DAV:resourcetype, and
     * > DAV:predecessor-set of the new version MUST be copied from the checked-out resource.
     *
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > The response MUST include a Cache-Control:no-cache header.
     *
     * The file has new content, another media type and a new property, and the version must have all three. Its
     * predecessor is the version that the file had before. The file is checked in again and no longer checked out.
     */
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

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > (DAV:must-be-checked-out): The request-URL MUST identify a resource with a DAV:checked-out property.
     *
     * One file is not under version control, and the other has not been changed since its last version. Both get 409
     * with the condition code, and no version is created.
     */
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

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > (DAV:keep-checked-out): If DAV:keep-checked-out is specified in the request body, the DAV:checked-out property
     * > of the checked-out resource MUST have been updated to identify the new version.
     *
     * kdav cannot do this, because it has no place to store that an unchanged file is checked out (D-3253-5). It must
     * say so and not create a version, because the client would otherwise believe that the file is in another state
     * than it is.
     */
    @Test
    fun `4_4 a file cannot be kept checked out`() = webDavTest {
        val version = versionedFile("/a")
        send("PUT", "/a", "two")
        val response = send("CHECKIN", "/a", "<checkin xmlns='DAV:'><keep-checked-out/></checkin>")
        assertEquals(403, response.status.value)
        assertEquals("keep-checked-out", error(response).first)
        assertEquals(version, checkedOut("/a"))
    }

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > ANY value: A sequence of elements with at most one DAV:keep-checked-out element and at most one DAV:fork-ok
     * > element.
     *
     * `fork-ok` means that the client agrees to a branch in the history, if the server would normally advise against
     * it. kdav never does, so the element changes nothing, but must be accepted.
     */
    @Test
    fun `4_4 forks are always allowed`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/a", "two")
        assertEquals(201, status("CHECKIN", "/a", body = "<checkin xmlns='DAV:'><fork-ok/></checkin>"))
    }

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > The request MUST have allocated a distinct new URL for the new version, and that URL MUST NOT ever identify any
     * > resource other than that version.
     *
     * A property is changed from 1 to 2 and back to 1. The third version has the same content and properties as the
     * first, but is another version. It has its own URL, and the second as its predecessor.
     */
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

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > If a request body is included, it MUST be a DAV:checkin XML element.
     *
     * The body is for another method, there is no file, the request is for a collection, or the condition in the header
     * is false.
     */
    @Test
    fun `4_4 a request that makes no sense`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/a", "two")
        assertEquals(400, status("CHECKIN", "/a", body = "<update xmlns='DAV:'/>"))
        assertEquals(404, status("CHECKIN", "/b"))
        assertEquals(405, status("CHECKIN", "/"))
        assertEquals(412, status("CHECKIN", "/a", "If-Match" to "\"other\""))
    }

    /**
     * [Section 1.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-1.8):
     *
     * > the method MUST fail with a 423 (Locked) status if the resource is write-locked and the appropriate token is
     * > not specified in an If request header.
     *
     * The file is changed with the token of its lock. It must then stay checked out until CHECKIN has the token as
     * well.
     */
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
