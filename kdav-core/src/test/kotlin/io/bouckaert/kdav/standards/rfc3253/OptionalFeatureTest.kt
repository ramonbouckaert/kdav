package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.checkIn
import io.bouckaert.kdav.checkedIn
import io.bouckaert.kdav.checkedOut
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.hrefs
import io.bouckaert.kdav.nextVersion
import io.bouckaert.kdav.property
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.update
import io.bouckaert.kdav.versionControl
import io.bouckaert.kdav.versionHrefs
import io.bouckaert.kdav.versionedFile
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The features that a server may leave out, and what it has to do if it has them. kdav has none of these. */
class OptionalFeatureTest {
    /** Every feature has a section that says this, like 4.6. */
    private suspend fun WebDavTestScope.assertAdvertised(feature: String) =
        assertContains(send("OPTIONS", "/").headers["DAV"]!!.split(",").map { it.trim() }, feature)

    @Ignore("D-3253-11: a snapshot has versions of many files")
    @Test
    fun `3_13 a version can be deleted`() = webDavTest {
        val first = versionedFile("/a")
        val second = nextVersion("/a", "two")
        val third = nextVersion("/a", "three")
        assertEquals(204, status("DELETE", second))
        assertEquals(404, status("GET", second))
        assertEquals(listOf(first), versionHrefs(third, "predecessor-set"))
    }

    @Ignore("D-3253-5: there is nowhere to store that a file is checked out")
    @Test
    fun `4_3 and 4_5 a file can be checked out, and that can be undone`() = webDavTest {
        assertAdvertised("checkout-in-place")
        val version = versionedFile("/a")
        assertEquals(200, status("CHECKOUT", "/a"))
        assertEquals(version, checkedOut("/a"))
        assertNull(checkedIn("/a"))
        assertEquals(204, status("PUT", "/a", body = "two"))
        assertEquals(200, status("UNCHECKOUT", "/a"))
        assertEquals(version, checkedIn("/a"))
        assertNull(checkedOut("/a"))
        assertEquals("one", text("/a"))
    }

    @Ignore("D-3253-5: there is nowhere to store that a file is checked out")
    @Test
    fun `4_4 a file can stay checked out after CHECKIN`() = webDavTest {
        versionedFile("/a")
        send("PUT", "/a", "two")
        val response = send("CHECKIN", "/a", "<checkin xmlns='DAV:'><keep-checked-out/></checkin>")
        assertEquals(201, response.status.value)
        assertEquals(response.headers["Location"], checkedOut("/a"))
        assertNull(checkedIn("/a"))
    }

    @Ignore("D-3253-14: version histories are not wanted")
    @Test
    fun `5 a version history has every version, and stays when the file is deleted`() = webDavTest {
        assertAdvertised("version-history")
        val versions = listOf(versionedFile("/a"), nextVersion("/a", "two"))
        val history = hrefs("/a", "version-history").single()
        for (version in versions) assertEquals(listOf(history), hrefs(version, "version-history"))
        send("DELETE", "/a")
        assertEquals(versions.toSet(), hrefs(history, "version-set").toSet())
        assertEquals(versions.take(1), hrefs(history, "root-version"))
    }

    @Ignore("D-3253-7: the history from snapshots has no branches, which are what workspaces are for")
    @Test
    fun `6_3 MKWORKSPACE creates a workspace`() = webDavTest {
        assertAdvertised("workspace")
        assertEquals(201, status("MKWORKSPACE", "/w"))
        assertEquals(davName("collection"), property("/w", "resourcetype").childElements.single().qName)
        assertEquals("/w", hrefs("/w", "workspace").single().removeSuffix("/"))
    }

    @Ignore("D-3253-6: there is nowhere to store a label")
    @Test
    fun `8_2 and 8_5 a version can be found by its label`() = webDavTest {
        assertAdvertised("label")
        val version = versionedFile("/a")
        val label = "<label xmlns='DAV:'><add><label-name>release</label-name></add></label>"
        assertEquals(200, status("LABEL", "/a", body = label))
        nextVersion("/a", "two")
        assertEquals(listOf("release"), property(version, "label-name-set").childElements.map { it.textContent })
        val labelled = send("GET", "/a") { headers["Label"] = "release" }
        assertEquals("one", labelled.bodyAsText())
        assertEquals("two", text("/a"))
    }

    @Ignore("D-3253-8: the history from snapshots has no branches, which are what working resources are for")
    @Test
    fun `9_3 and 9_4 CHECKOUT of a version creates a working resource`() = webDavTest {
        assertAdvertised("working-resource")
        val version = versionedFile("/a")
        val response = send("CHECKOUT", version)
        assertEquals(201, response.status.value)
        val working = assertNotNull(response.headers["Location"])
        assertEquals("one", text(working))
        assertEquals(version, checkedOut(working))
        assertEquals(204, status("PUT", working, body = "two"))
        val next = checkIn(working)
        assertEquals("two", text(next))
        assertEquals(listOf(version), versionHrefs(next, "predecessor-set"))
        assertEquals("one", text("/a"))
    }

    @Ignore("D-3253-9: the history from snapshots has no branches that could be merged")
    @Test
    fun `11_2 MERGE of a version from another branch`() = webDavTest {
        assertAdvertised("merge")
        val first = versionedFile("/a")
        val source = nextVersion("/a", "two")
        update("/a", first)
        val target = nextVersion("/a", "three")
        val body = "<merge xmlns='DAV:'><source><href>$source</href></source></merge>"
        assertContains(multiStatus(send("MERGE", "/a", body)).hrefs, "/a")
        assertEquals(target, checkedOut("/a"))
        val sources = listOf("merge-set", "auto-merge-set").flatMap { versionHrefs("/a", it).orEmpty() }
        assertEquals(listOf(source), sources)
    }

    @Ignore("D-3253-15: baselines are not wanted")
    @Test
    fun `12_6 BASELINE-CONTROL creates a baseline of a collection`() = webDavTest {
        assertAdvertised("baseline")
        send("MKCOL", "/c")
        versionedFile("/c/a")
        assertEquals(200, status("BASELINE-CONTROL", "/c/"))
        val configuration = hrefs("/c/", "version-controlled-configuration").single()
        assertEquals(listOf("/c/"), hrefs(configuration, "baseline-controlled-collection"))
        assertNotNull(checkedIn(configuration))
    }

    @Ignore("D-3253-10: the history from snapshots has no branches, which are what activities are for")
    @Test
    fun `13_5 MKACTIVITY creates an activity`() = webDavTest {
        assertAdvertised("activity")
        assertEquals(201, status("MKACTIVITY", "/x"))
        assertEquals(davName("activity"), property("/x", "resourcetype").childElements.single().qName)
    }

    @Ignore("D-3253-16: versions of collections are not wanted")
    @Test
    fun `14_10 a version of a collection has the names of its members`() = webDavTest {
        assertAdvertised("version-controlled-collection")
        send("MKCOL", "/c")
        versionedFile("/c/a")
        val version = versionControl("/c/")
        val binding = property(version, "version-controlled-binding-set").childElements.single()
        assertEquals("a", binding.child(davName("binding-name"))?.textContent)
        assertNotNull(binding.child(davName("version-history")))
    }
}
