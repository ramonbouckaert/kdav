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
 * Each test says why kdav does not have the feature. Nearly always it is because the history of a file comes from ZFS
 * snapshots. They follow each other in time, belong to the whole dataset, and have no place for further information. If
 * kdav should get one of the features some day, its test here is a start, but far from complete.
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
     * The test would delete the second of three versions. The third must then have the first as its predecessor.
     */
    @Ignore(
        "A version is a file in a ZFS snapshot. Nothing can be removed from a snapshot, so the only way to delete " +
            "one version would be to destroy the whole snapshot, and with it the versions that all other files have " +
            "in it. kdav refuses the request with the condition no-version-delete, which the RFC allows.",
    )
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
     * The test would check a file out, change it, and undo everything. The file must then be checked in again as the
     * same version, with its old content.
     */
    @Ignore(
        "This feature is optional. kdav recognises a checked-out file only by its difference from the latest " +
            "version. Right after CHECKOUT there is no difference yet, so kdav would have to store somewhere that " +
            "the file is checked out, but kdav deliberately keeps no metadata besides the snapshots. Instead, a file " +
            "is checked out by changing it, and CHECKIN then makes the next version.",
    )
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
     * The test would change a file and check it in like that. The file must then be checked out from the new version.
     * [CheckinTest] shows how kdav refuses the request.
     */
    @Ignore(
        "This feature is optional. kdav recognises a checked-out file only by its difference from the latest " +
            "version, and deliberately keeps no metadata besides the snapshots. Right after CHECKIN the file is the " +
            "same as the new version, so nothing would show that it is still checked out. kdav refuses such a " +
            "request, so that the client does not believe that the file is in another state than it is.",
    )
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
     * The test would look for the history of a file with two versions, delete the file, and expect both versions still
     * to be in there.
     */
    @Ignore(
        "This feature is optional, and was left out on purpose. kdav has only what is needed to make, list, read and " +
            "restore versions. A client can find the versions of a file with the report version-tree, even after the " +
            "file has been deleted, if it knows the URL of one of them.",
    )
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
     * The test would create one, which must be a collection and name itself as its workspace.
     */
    @Ignore(
        "This feature is optional. A workspace needs a history with branches that are changed at the same time. The " +
            "versions in kdav come from ZFS snapshots, which follow each other in time and always contain the " +
            "whole dataset, so the history of a file is a single line. It has no place for a second state of the " +
            "same file that somebody else is working on.",
    )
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
     * A label is a name that a client gives to a version, like `release`.
     *
     * The test would label the first version, make a second one, and read the first by its label from the URL of the
     * file.
     */
    @Ignore(
        "This feature is optional. A label is given to a version that exists already. But a version is a file in a " +
            "ZFS snapshot, which cannot be changed any more, and kdav deliberately keeps no metadata besides the " +
            "snapshots. So there is no place where a label could be stored.",
    )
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
     * A working resource is a private copy, from which a new version is made without changing the file. The test would
     * make one from a version, change it, and check it in. The file itself must keep its content.
     */
    @Ignore(
        "This feature is optional. In kdav a new version can only come from the file itself, because a version is " +
            "what a ZFS snapshot has at the path of the file. A version that is made from a private copy, while the " +
            "file stays as it is, would need a history with branches. That of kdav is a single line of snapshots.",
    )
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
     * A merged version has two predecessors: the latest version of the file, and the one that was merged into it.
     *
     * The test would make two versions that both come from the first, and merge one into the other. The RFC lets the
     * server do the work itself or leave it to the client, so either of the two properties may have the source.
     */
    @Ignore(
        "This feature is optional. A merge needs two versions that were both made from the same earlier one. The " +
            "versions in kdav come from ZFS snapshots, which follow each other in time, so there are no such " +
            "branches. kdav works out the predecessor of a version from the order of the snapshots, which can only " +
            "give one, and it has no place to record a second.",
    )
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
     * A baseline is a version of a whole collection with everything in it. The test would ask for one of a collection
     * with one file. The collection must then have a configuration, which leads back to it and is checked in.
     */
    @Ignore(
        "This feature is optional, and was left out on purpose: only single files have versions in kdav. A ZFS " +
            "snapshot is something similar to a baseline, but it always contains the whole dataset, not one " +
            "collection.",
    )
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
     * An activity is a set of versions of different files that belong to one change, each on a branch of its own.
     */
    @Ignore(
        "This feature is optional. The versions in kdav come from ZFS snapshots, which follow each other in time, so " +
            "no file has a branch that an activity could use. There is also no place to record which versions belong " +
            "to the same change, because kdav deliberately keeps no metadata besides the snapshots.",
    )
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
     * The test would put a collection with one file under version control. The version must have the name of that file,
     * and the history to which it leads.
     */
    @Ignore(
        "This feature is optional, and was left out on purpose: only files have versions in kdav. A version of a " +
            "collection would also have to lead to the version histories of its members, which is another optional " +
            "feature that kdav does not have.",
    )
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
