package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.checkIn
import io.bouckaert.kdav.checkedIn
import io.bouckaert.kdav.checkedOut
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.nextVersion
import io.bouckaert.kdav.property
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.update
import io.bouckaert.kdav.versionHrefs
import io.bouckaert.kdav.versionTree
import io.bouckaert.kdav.versionedFile
import io.bouckaert.kdav.webDavTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The properties for versioning (RFC 3253 [section 3.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1) to
 * [section 3.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.4)): which resource has which of them, and with
 * what value.
 */
class VersionPropertyTest {
    /** A PROPPATCH body that sets the property [name], in the namespace `DAV:`. */
    private fun set(name: String, value: String = "x") =
        "<propertyupdate xmlns='DAV:'><set><prop><$name>$value</$name></prop></set></propertyupdate>"

    /**
     * [Section 3.1.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.1):
     *
     * > This property is used to track a brief comment about a resource that is suitable for presentation to a user.
     * > The DAV:comment of a version can be used to indicate why that version was created.
     *
     * The property is required on every resource, and so on versions. The test would set it on a file and read it back.
     */
    @Ignore(
        "The property is required on versions too, and a client would mostly want to comment on those. But a version " +
            "is a file in a ZFS snapshot, to which nothing can be added, and kdav deliberately keeps no metadata " +
            "besides the snapshots. So a comment on a version cannot be stored. kdav refuses to set the property at " +
            "all, so that no client believes that its comment has been kept.",
    )
    @Test
    fun `3_1_1 a comment can be set`() = webDavTest {
        send("PUT", "/a", "one")
        assertEquals("x", proppatch("/a", set("comment")).run { propfind("/a").value("/a", "comment") })
    }

    /**
     * [Section 3.1.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.2):
     *
     * > This property contains a description of the creator of the resource that is suitable for presentation to a
     * > user. The DAV:creator-displayname of a version can be used to indicate who created that version.
     *
     * The property is required on every resource. The test would look for it on a version.
     */
    @Ignore(
        "ZFS records when a snapshot was made, but not for whom, and kdav deliberately keeps no metadata besides the " +
            "snapshots. So it does not know who created a version, and does not have the property.",
    )
    @Test
    fun `3_1_2 a version says who created it`() = webDavTest {
        val version = versionedFile("/a")
        assertNotNull(property(version, "creator-displayname"))
    }

    /**
     * [Section 3.1.3](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.3):
     *
     * > This property identifies the methods that are supported by the resource.
     *
     * A file has the three methods that kdav supports, and a collection has none of them. The list of a version is
     * compared as a whole. It has only methods that read, and COPY.
     */
    @Test
    fun `3_1_3 supported-method-set lists the versioning methods`() = webDavTest {
        val version = versionedFile("/a")
        send("MKCOL", "/c")
        suspend fun methods(path: String) =
            property(path, "supported-method-set").childElements.map { it.getAttribute("name") }.toSet()
        val versioning = setOf("VERSION-CONTROL", "CHECKIN", "UPDATE")
        assertTrue(methods("/a").containsAll(versioning))
        assertEquals(emptySet(), methods("/c/") intersect versioning)
        assertEquals(setOf("OPTIONS", "GET", "HEAD", "PROPFIND", "REPORT", "COPY"), methods(version))
    }

    /**
     * [Section 3.1.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.4):
     *
     * > The value of this property MUST identify all live properties defined by this document that are supported by the
     * > resource
     *
     * Which properties a file has depends on its state: none without version control, `checked-in` while it is checked
     * in, and `checked-out` with its predecessor while it is not. A version has four others.
     */
    @Test
    fun `3_1_4 supported-live-property-set lists the versioning properties`() = webDavTest {
        suspend fun live(path: String) = property(path, "supported-live-property-set").childElements
            .map { it.childElements.single().childElements.single().localName }.toSet()

        val all = setOf(
            "checked-in", "checked-out", "auto-version", "predecessor-set", "successor-set", "checkout-set",
            "version-name",
        )
        send("PUT", "/a", "one")
        assertEquals(emptySet(), live("/a") intersect all)
        val version = versionedFile("/b")
        assertEquals(setOf("checked-in", "auto-version"), live("/b") intersect all)
        send("PUT", "/b", "two")
        assertEquals(setOf("checked-out", "auto-version", "predecessor-set"), live("/b") intersect all)
        val ofVersion = setOf("predecessor-set", "successor-set", "checkout-set", "version-name")
        assertEquals(ofVersion, live(version) intersect all)
    }

    /**
     * [Section 3.1.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.5):
     *
     * > This property identifies the reports that are supported by the resource.
     *
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.7):
     *
     * > The DAV:version-tree report MUST be supported by all version resources and all version-controlled resources.
     *
     * It must not be in the list of a collection or of a file without versions, because it is refused there.
     */
    @Test
    fun `3_1_5 supported-report-set lists version-tree where it is supported`() = webDavTest {
        suspend fun reports(path: String) = property(path, "supported-report-set").childElements
            .map { it.childElements.single().childElements.single().localName }

        send("PUT", "/a", "one")
        val version = versionedFile("/b")
        assertFalse("version-tree" in reports("/"))
        assertFalse("version-tree" in reports("/a"))
        assertTrue("version-tree" in reports("/b"))
        assertTrue("version-tree" in reports(version))
    }

    /**
     * [Section 3.2.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.2.1):
     *
     * > This property is removed when the resource is checked out, and then added back (identifying a new version) when
     * > the resource is checked back in.
     */
    @Test
    fun `3_2_1 checked-in goes away while the file is checked out`() = webDavTest {
        val first = versionedFile("/a")
        assertEquals(first, checkedIn("/a"))
        assertNull(checkedOut("/a"))
        send("PUT", "/a", "two")
        assertNull(checkedIn("/a"))
        val second = checkIn("/a")
        assertEquals(second, checkedIn("/a"))
        assertNull(checkedOut("/a"))
    }

    /**
     * [Section 3.2.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.2.2):
     *
     * > If the DAV:auto-version value is DAV:checkout, when a modification request is applied to a checked-in
     * > version-controlled resource, the request is automatically preceded by a checkout operation.
     *
     * [Section 3.2.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.2.2):
     *
     * > A server MAY refuse to allow the value of the DAV:auto-version property to be modified
     *
     * Only files under version control have the property, and versions don't. From it a client learns that it can
     * simply write to the file, and that it has to send CHECKIN itself. An attempt to change it is refused.
     */
    @Test
    fun `3_2_2 auto-version says that a change checks the file out`() = webDavTest {
        send("PUT", "/a", "one")
        assertNull(propfind("/a", body = names("auto-version")).properties("/a")[davName("auto-version")])
        val version = versionedFile("/b")
        assertEquals(davName("checkout"), property("/b", "auto-version").childElements.single().qName)
        assertNull(versionHrefs(version, "auto-version"))
        // The server may refuse to have this changed.
        val result = proppatch("/b", set("auto-version", "<checkout-checkin/>"))
        assertTrue(davName("auto-version") in result.properties("/b", 403))
    }

    /**
     * [Section 3.3.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.3.1):
     *
     * > This property identifies the version that was identified by the DAV:checked-in property at the time the
     * > resource was checked out. This property is removed when the resource is checked in.
     *
     * [Section 3.3.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.3.2):
     *
     * > This property determines the DAV:predecessor-set property of the version that results from checking in this
     * > resource.
     *
     * While the file is checked in, it has neither. After CHECKIN the new version has what the file had as its
     * predecessor.
     */
    @Test
    fun `3_3 a file that is checked out has the version it was, also as its predecessor`() = webDavTest {
        val version = versionedFile("/a")
        assertNull(versionHrefs("/a", "predecessor-set"))
        send("PUT", "/a", "two")
        assertEquals(version, checkedOut("/a"))
        assertEquals(listOf(version), versionHrefs("/a", "predecessor-set"))
        val next = checkIn("/a")
        assertNull(versionHrefs("/a", "predecessor-set"))
        assertEquals(listOf(version), versionHrefs(next, "predecessor-set"))
    }

    /**
     * [Section 3.4.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.4.1):
     *
     * > Except for the root version, which has no predecessors, each version has at least one predecessor.
     *
     * [Section 3.4.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.4.2):
     *
     * > This property identifies each version whose DAV:predecessor-set identifies this version.
     *
     * The file is changed back to its first version and then changed in another way. So the second and the third
     * version both come from the first, which has two successors. The two properties must agree with each other for
     * every version.
     */
    @Test
    fun `3_4 predecessors and successors of versions, with a fork`() = webDavTest {
        val first = versionedFile("/a")
        val second = nextVersion("/a", "two")
        assertEquals(207, update("/a", first).status.value)
        val third = nextVersion("/a", "three")
        assertEquals(emptyList(), versionHrefs(first, "predecessor-set"))
        assertEquals(listOf(first), versionHrefs(second, "predecessor-set"))
        assertEquals(listOf(first), versionHrefs(third, "predecessor-set"))
        assertEquals(listOf(second, third), versionHrefs(first, "successor-set"))
        assertEquals(emptyList(), versionHrefs(second, "successor-set"))
        assertEquals(emptyList(), versionHrefs(third, "successor-set"))
    }

    /**
     * [Section 3.4.3](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.4.3):
     *
     * > This property identifies each checked-out resource whose DAV:checked-out property identifies this version.
     *
     * The property is empty while the file is checked in, and the file is only in that of the version that it was. The
     * name of the file has a space, which must be escaped in the URL.
     */
    @Test
    fun `3_4_3 checkout-set has the file while it is checked out from this version`() = webDavTest {
        val first = versionedFile("/a b")
        val second = nextVersion("/a b", "two")
        assertEquals(emptyList(), versionHrefs(second, "checkout-set"))
        send("PUT", "/a b", "three")
        assertEquals(listOf("/a%20b"), versionHrefs(second, "checkout-set"))
        assertEquals(emptyList(), versionHrefs(first, "checkout-set"))
        checkIn("/a b")
        assertEquals(emptyList(), versionHrefs(second, "checkout-set"))
    }

    /**
     * [Section 3.4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.4.4):
     *
     * > This property contains a server-defined string that is different for each version in a given version history.
     * > This string is intended for display for a user
     */
    @Test
    fun `3_4_4 every version of a file has another name`() = webDavTest {
        versionedFile("/a")
        nextVersion("/a", "two")
        nextVersion("/a", "three")
        val result = versionTree("/a")
        val names = result.hrefs.map { assertNotNull(result.value(it, "version-name")) }
        assertEquals(3, names.toSet().size)
        assertTrue(names.all { it.isNotBlank() })
    }

    /**
     * [Section 3.11](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.11):
     *
     * > A DAV:allprop PROPFIND request SHOULD NOT return any of the properties defined by this document.
     *
     * This is checked for a file and for a version, with the names of all properties from sections 3.1 to 3.4.
     */
    @Test
    fun `3_11 allprop leaves the properties out`() = webDavTest {
        val version = versionedFile("/a")
        val versioning = setOf(
            "comment", "creator-displayname", "supported-method-set", "supported-live-property-set",
            "supported-report-set", "checked-in", "auto-version", "checked-out", "predecessor-set", "successor-set",
            "checkout-set", "version-name",
        )
        for (path in listOf("/a", version)) {
            val found = propfind(path).properties(path).keys.map { it.localPart }
            assertEquals(emptySet(), found intersect versioning, path)
        }
    }

    /**
     * [Section 3.11](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.11):
     *
     * > (DAV:supported-live-property): If the request attempts to access a property defined by this document, the
     * > semantics of that property MUST be supported by the server.
     *
     * kdav has neither `comment` nor labels. Both are reported with 404 and this condition code, while the property
     * that exists is returned as usual. So a client can tell "this file has no comment" from "this server has no
     * comments".
     */
    @Test
    fun `3_11 a property that is not supported`() = webDavTest {
        send("PUT", "/a", "one")
        val result = propfind("/a", body = names("comment", "label-name-set", "getetag"))
        assertEquals(setOf(davName("comment"), davName("label-name-set")), result.properties("/a", 404).keys)
        assertEquals(davName("supported-live-property"), result.condition("/a", 404))
        assertTrue(davName("getetag") in result.properties("/a"))
    }

    /**
     * [Section 3.12](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.12):
     *
     * > (DAV:supported-live-property): An attempt to modify a property defined by this document, but whose semantics
     * > are not enforced by the server, MUST fail. This helps ensure that a client will be notified when it is trying
     * > to use a property whose semantics are not supported by the server.
     *
     * The five properties are from the parts of the RFC that kdav does not have. Normally a server stores any property
     * that it does not know as a dead one. For these, that would look as if they had an effect.
     */
    @Test
    fun `3_12 a property that is not supported cannot be set`() = webDavTest {
        send("PUT", "/a", "one")
        for (name in listOf("comment", "creator-displayname", "checkout-fork", "workspace", "version-history")) {
            assertEquals(davName("supported-live-property"), proppatch("/a", set(name)).condition("/a", 403), name)
        }
    }

    /**
     * [Section 3.12](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.12):
     *
     * > (DAV:cannot-modify-protected-property): An attempt to modify a property that is defined by this document, as
     * > being protected for that kind of resource, MUST fail.
     */
    @Test
    fun `3_12 the protected properties cannot be set`() = webDavTest {
        versionedFile("/a")
        for (name in listOf("checked-in", "checked-out", "supported-method-set", "supported-report-set")) {
            val result = proppatch("/a", set(name))
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/a", 403), name)
        }
    }

    /** A PROPFIND body that asks for the properties with these [names]. */
    private fun names(vararg names: String) =
        "<propfind xmlns='DAV:'><prop>${names.joinToString("") { "<$it/>" }}</prop></propfind>"
}
