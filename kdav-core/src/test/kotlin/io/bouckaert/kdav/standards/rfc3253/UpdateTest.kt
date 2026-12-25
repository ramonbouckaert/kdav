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

/**
 * UPDATE (RFC 3253 [section 7](https://www.rfc-editor.org/rfc/rfc3253.html#section-7)), which changes a file back to
 * one of its versions.
 */
class UpdateTest {
    /** A PROPPATCH body that sets the dead property [name] to [value]. */
    private fun set(value: String, name: String = "x") =
        "<propertyupdate xmlns='DAV:'><set><prop><$name xmlns='urn:x'>$value</$name></prop></set></propertyupdate>"

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-7.1):
     *
     * > (DAV:update-content-and-properties): If the DAV:version element in the request body identified a version that
     * > is in the same version history as the DAV:checked-in version of a version-controlled resource identified by the
     * > request-URL, then the content and dead properties of that version-controlled resource MUST be the same as those
     * > of the version specified by the DAV:version element, and the DAV:checked-in property of the version-controlled
     * > resource MUST identify that version. The request-URL MUST appear in a DAV:response element in the response
     * > body.
     *
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-7.1):
     *
     * > The response MUST include a Cache-Control:no-cache header.
     *
     * The two versions differ in content, media type, language and one property, and the second has another property
     * that the first does not. After the update, everything must be as in the first version, and the additional
     * property must be gone.
     *
     * No version is created by this. The file is simply in the state of an existing one, so it can also be changed
     * forward again, to the second.
     */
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

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-7.1):
     *
     * > (DAV:report-properties): If DAV:prop is specified in the request body, the properties specified in the DAV:prop
     * > element MUST be reported in the DAV:response elements in the response body.
     *
     * This saves the client a PROPFIND. The values must be those after the change. A property that does not exist must
     * be reported with 404.
     */
    @Test
    fun `7_1 the properties that were asked for are reported`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "second")
        val result = multiStatus(update("/a", first, "<checked-in/><getcontentlength/><x xmlns='urn:x'/>"))
        assertEquals(first, result.value("/a", "checked-in"))
        assertEquals("3", result.value("/a", "getcontentlength"))
        assertEquals(listOf("x"), result.properties("/a", 404).keys.map { it.localPart })
    }

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-7.1):
     *
     * > the DAV:checked-in property of the version-controlled resource MUST identify that version.
     *
     * There is nothing to do, but this is not an error, and the URL must be in the answer all the same.
     */
    @Test
    fun `7_1 the version that the file is already`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(listOf("/a"), multiStatus(update("/a", version)).hrefs)
        assertEquals(version, checkedIn("/a"))
    }

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-7.1):
     *
     * > The UPDATE method modifies the content and dead properties of a checked-in version-controlled resource (the
     * > "update target")
     *
     * The file has changes that are in no version, and the update would lose them for good. So kdav refuses it with
     * 409. The RFC has no condition code for this in the section on UPDATE, and kdav uses the one from
     * [section 4.3](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.3). The client can send CHECKIN first and try
     * again.
     */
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

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-7.1):
     *
     * > a specified version (the "update source") from the version history of that version-controlled resource.
     *
     * The URLs lead to the version of another file, to a version that does not exist, to a file that is no version, to
     * nothing, to the version of the other file at the same time, and to another server. If one of them were accepted,
     * a file could get content that its user is not allowed to see.
     */
    @Test
    fun `7_1 the version must be one of this file`() = webDavTest {
        val version = versionedFile("/a")
        val other = versionedFile("/b", "other")
        val unknown = version.replaceAfterLast("-", "0".repeat(32)) + "/a"
        val wrongPath = version.removeSuffix("/a") + "/b"
        for (href in listOf(other, unknown, "/b", "/nothing", wrongPath, "http://example.com$version")) {
            val response = update("/a", href)
            assertEquals(403, response.status.value, href)
            assertEquals("update-content-and-properties", error(response).first)
        }
        assertEquals("one", text("/a"))
        assertEquals(version, checkedIn("/a"))
    }

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-7.1):
     *
     * > The request body MUST be a DAV:update element.
     *
     * There is no body, no version in it, or it is for another method. The RFC allows a body without a version, for
     * extensions, but then kdav has nothing to do. A request for a file that does not exist gets 404, and one for a
     * collection 405.
     */
    @Test
    fun `7_1 the body must name a version`() = webDavTest {
        val version = versionedFile("/a")
        assertEquals(400, status("UPDATE", "/a"))
        assertEquals(400, status("UPDATE", "/a", body = "<update xmlns='DAV:'/>"))
        assertEquals(400, status("UPDATE", "/a", body = "<checkin xmlns='DAV:'/>"))
        assertEquals(404, update("/nothing", version).status.value)
        assertEquals(405, update("/", version).status.value)
    }

    /**
     * [Section 2.2.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-2.2.2):
     *
     * > The version that was checked out is remembered as the predecessor of the new version.
     *
     * There are three versions, and the file is changed back to the first and then edited. The new version must have
     * the first as its predecessor, and not the third, which was the latest. This creates a branch in the history.
     */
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

    /**
     * [Section 1.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-1.8):
     *
     * > the method MUST fail with a 423 (Locked) status if the resource is write-locked and the appropriate token is
     * > not specified in an If request header.
     *
     * The lock must still be there after the update. kdav stores locks in the attributes of a file, and the version has
     * none, so a simple copy of all attributes would remove it.
     */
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

    /**
     * [RFC 9110 section 13.1.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1):
     *
     * > An origin server that evaluates an If-Match condition MUST NOT perform the requested method if the condition
     * > evaluates to false.
     *
     * With a false `If-Match`, the file must keep its content.
     */
    @Test
    fun `the conditions in a request count`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "two")
        assertEquals(412, update("/a", first, null, "If-Match" to "\"other\"").status.value)
        assertEquals("two", text("/a"))
    }
}
