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

/**
 * The features that a server may leave out, and what it has to do if it has them (RFC 3253
 * [section 2.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-2.1)). kdav has none of these, so all tests here
 * are ignored.
 *
 * [Section 2.1](https://www.rfc-editor.org/rfc/rfc3253.html#section-2.1):
 *
 * > A server MAY support any combination of versioning features.
 *
 * Each is recorded in PLAN.md as a deviation. If kdav should get one of the features some day, its test here is a
 * start, but far from complete. Nearly all of them are left out because the history of a file comes from ZFS snapshots.
 * Snapshots follow each other in time, belong to the whole dataset, and have no place for further information.
 */
class OptionalFeatureTest {
    /**
     * Checks that `DAV` in the answer to OPTIONS has the token of the [feature]. Every feature has a section that
     * demands this, like [section 4.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.6).
     */
    private suspend fun WebDavTestScope.assertAdvertised(feature: String) =
        assertContains(send("OPTIONS", "/").headers["DAV"]!!.split(",").map { it.trim() }, feature)

    /**
     * [Section 3.13](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.13):
     *
     * > (DAV:update-predecessor-set): If a version was deleted, the server MUST have replaced any reference to that
     * > version in a DAV:predecessor-set by a copy of the DAV:predecessor-set of the deleted version.
     *
     * A version is a file in a snapshot. Nothing can be removed from a snapshot, and destroying it would delete the
     * versions of other files as well. This is deviation D-3253-11 in PLAN.md, and the reason why the test is ignored.
     * kdav refuses the request with `no-version-delete`.
     *
     * The test would delete the second of three versions. The third must then have the first as its predecessor.
     */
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

    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.3):
     *
     * > A CHECKOUT request can be applied to a checked-in version-controlled resource to allow modifications to the
     * > content and dead properties of that version-controlled resource.
     *
     * [Section 4.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.5):
     *
     * > An UNCHECKOUT request can be applied to a checked-out version-controlled resource to cancel the CHECKOUT and
     * > restore the pre-CHECKOUT state of the version-controlled resource.
     *
     * kdav sees that a file is checked out by its difference from the latest version. After CHECKOUT there is no
     * difference yet, so the state would have to be stored. This is deviation D-3253-5 in PLAN.md, and the reason why
     * the test is ignored.
     *
     * The test would check a file out, change it, and undo everything. The file must then be checked in again as the
     * same version, with its old content.
     */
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

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-4.4):
     *
     * > (DAV:keep-checked-out): If DAV:keep-checked-out is specified in the request body, the DAV:checked-out property
     * > of the checked-out resource MUST have been updated to identify the new version.
     *
     * This is part of the same deviation, D-3253-5 in PLAN.md, and the test is ignored for the same reason: right after
     * CHECKIN the file is the same as the new version, and nothing would show that it is still checked out.
     * [CheckinTest] shows how kdav refuses it.
     */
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

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc3253.html#section-5):
     *
     * > A version history resource is a resource that exists in a server defined namespace and therefore is unaffected
     * > by any deletion or movement of version-controlled resources.
     *
     * This is deviation D-3253-14 in PLAN.md: the feature is not wanted, which is why the test is ignored. A client can
     * find the versions with the report `version-tree`, also when the file is gone, if it knows the URL of one of them.
     *
     * The test would look for the history of a file with two versions, delete the file, and expect both versions still
     * to be in there.
     */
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

    /**
     * [Section 6.3](https://www.rfc-editor.org/rfc/rfc3253.html#section-6.3):
     *
     * > (DAV:initialize-workspace): A new workspace exists at the request-URL. The DAV:resourcetype of the workspace
     * > MUST be DAV:collection. The DAV:workspace of the workspace MUST identify the workspace.
     *
     * A workspace is a collection in which somebody can work on other versions of the same files than everybody else.
     * This needs a history with branches that are changed at the same time, and that of kdav is one line of snapshots.
     * This is deviation D-3253-7 in PLAN.md, and the reason why the test is ignored.
     */
    @Ignore("D-3253-7: the history from snapshots has no branches, which are what workspaces are for")
    @Test
    fun `6_3 MKWORKSPACE creates a workspace`() = webDavTest {
        assertAdvertised("workspace")
        assertEquals(201, status("MKWORKSPACE", "/w"))
        assertEquals(davName("collection"), property("/w", "resourcetype").childElements.single().qName)
        assertEquals("/w", hrefs("/w", "workspace").single().removeSuffix("/"))
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-8.2):
     *
     * > (DAV:add-or-set-label): If DAV:add or DAV:set is specified in the request body, the specified label MUST appear
     * > in the DAV:label-name-set of the specified version
     *
     * [Section 8.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-8.5):
     *
     * > (DAV:apply-request-to-labeled-version): If the request-URL identifies a version-controlled resource and a Label
     * > request header is included, the response MUST contain the content of the specified version rather than that of
     * > the version-controlled resource.
     *
     * A label is a name that a client gives to a version, like `release`. A file in a snapshot cannot be given one
     * later, and kdav keeps no data elsewhere. This is deviation D-3253-6 in PLAN.md, and the reason why the test is
     * ignored.
     *
     * The test would label the first version, make a second one, and read the first by its label from the URL of the
     * file.
     */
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

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc3253.html#section-9.3):
     *
     * > (DAV:create-working-resource): If the request-URL identified a version, the Location response header MUST
     * > contain the URL of a new working resource. The DAV:checked-out property of the new working resource MUST
     * > identify the version that was checked out.
     *
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc3253.html#section-9.4):
     *
     * > A CHECKIN request can be applied to a working resource to produce a new version whose content and dead
     * > properties are a copy of those of the working resource.
     *
     * A working resource is a private copy, from which a new version is made without changing the file. In kdav a new
     * version can only come from the file itself, because that is what the next snapshot has at its path. This is
     * deviation D-3253-8 in PLAN.md, and the reason why the test is ignored.
     */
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

    /**
     * [Section 11.2](https://www.rfc-editor.org/rfc/rfc3253.html#section-11.2):
     *
     * > If the merge source is neither an ancestor nor a descendant of the DAV:checked-in or DAV:checked-out version of
     * > the merge target, the MERGE checks out the merge target (if it is not already checked out) and adds the URL of
     * > the merge source to the DAV:merge-set of the merge target.
     *
     * A merged version has two predecessors, and kdav can work out only one from the snapshots. This is deviation
     * D-3253-9 in PLAN.md, and the reason why the test is ignored.
     *
     * The test would make two versions that both come from the first, and merge one into the other. The RFC lets the
     * server do the work itself or leave it to the client, so either of the two properties may have the source.
     */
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

    /**
     * [Section 12.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-12.6):
     *
     * > (DAV:create-new-baseline): If no baseline is specified in the request body, the request MUST have created a new
     * > baseline history at a server-defined URL, and MUST have created a new baseline in that baseline history.
     *
     * A baseline is a version of a whole collection with everything in it. A ZFS snapshot is something similar, but the
     * feature is not wanted. This is deviation D-3253-15 in PLAN.md, and the reason why the test is ignored.
     */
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

    /**
     * [Section 13.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-13.5):
     *
     * > (DAV:initialize-activity): A new activity exists at the request-URL. The DAV:resourcetype of the activity MUST
     * > be DAV:activity.
     *
     * An activity is a set of versions of different files that belong to one change, each on a branch of its own. The
     * history from snapshots has no such branches. This is deviation D-3253-10 in PLAN.md, and the reason why the test
     * is ignored.
     */
    @Ignore("D-3253-10: the history from snapshots has no branches, which are what activities are for")
    @Test
    fun `13_5 MKACTIVITY creates an activity`() = webDavTest {
        assertAdvertised("activity")
        assertEquals(201, status("MKACTIVITY", "/x"))
        assertEquals(davName("activity"), property("/x", "resourcetype").childElements.single().qName)
    }

    /**
     * [Section 14](https://www.rfc-editor.org/rfc/rfc3253.html#section-14):
     *
     * > As with any versionable resource, when a collection is put under version control, a version history resource is
     * > created to contain versions for that version-controlled collection.
     *
     * This is deviation D-3253-16 in PLAN.md: versions of collections are not wanted, which is why the test is ignored.
     * Only files have versions in kdav.
     *
     * The test would put a collection with one file under version control. The version must have the name of that file,
     * and the history to which it leads.
     */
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
