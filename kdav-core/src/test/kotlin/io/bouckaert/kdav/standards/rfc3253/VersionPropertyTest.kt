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

class VersionPropertyTest {
    private fun set(name: String, value: String = "x") =
        "<propertyupdate xmlns='DAV:'><set><prop><$name>$value</$name></prop></set></propertyupdate>"

    @Ignore("D-3253-1: kdav has nowhere to keep a comment on a version")
    @Test
    fun `3_1_1 a comment can be set`() = webDavTest {
        send("PUT", "/a", "one")
        assertEquals("x", proppatch("/a", set("comment")).run { propfind("/a").value("/a", "comment") })
    }

    @Ignore("D-3253-2: kdav does not record who creates files or versions")
    @Test
    fun `3_1_2 a version says who created it`() = webDavTest {
        val version = versionedFile("/a")
        assertNotNull(property(version, "creator-displayname"))
    }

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

    @Test
    fun `3_11 a property that is not supported`() = webDavTest {
        send("PUT", "/a", "one")
        val result = propfind("/a", body = names("comment", "label-name-set", "getetag"))
        assertEquals(setOf(davName("comment"), davName("label-name-set")), result.properties("/a", 404).keys)
        assertEquals(davName("supported-live-property"), result.condition("/a", 404))
        assertTrue(davName("getetag") in result.properties("/a"))
    }

    @Test
    fun `3_12 a property that is not supported cannot be set`() = webDavTest {
        send("PUT", "/a", "one")
        for (name in listOf("comment", "creator-displayname", "checkout-fork", "workspace", "version-history")) {
            assertEquals(davName("supported-live-property"), proppatch("/a", set(name)).condition("/a", 403), name)
        }
    }

    @Test
    fun `3_12 the protected properties cannot be set`() = webDavTest {
        versionedFile("/a")
        for (name in listOf("checked-in", "checked-out", "supported-method-set", "supported-report-set")) {
            val result = proppatch("/a", set(name))
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/a", 403), name)
        }
    }

    private fun names(vararg names: String) =
        "<propfind xmlns='DAV:'><prop>${names.joinToString("") { "<$it/>" }}</prop></propfind>"
}
