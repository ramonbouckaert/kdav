package io.bouckaert.kdav.standards.rfc6578

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.testRoot
import io.bouckaert.kdav.webDavTest
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * How deep a sync report goes (RFC 6578 [section 3.3](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.3)): only
 * the direct members of the collection, or everything below it.
 */
class SyncLevelTest {
    /** Creates the collections `/c/` and `/c/d/`, and one file on each of the three levels. */
    private suspend fun WebDavTestScope.createTree() {
        for (path in listOf("/c", "/c/d")) send("MKCOL", path)
        for (path in listOf("/a", "/c/b", "/c/d/e")) send("PUT", path, "x")
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.3):
     *
     * > When the client specifies the DAV:sync-level XML element with a value of "1", only appropriate internal member
     * > URLs (immediate children) of the collection specified as the request-URI are reported.
     *
     * A change one level further down must not be in the report. The collection in between must not be reported either,
     * because it has not changed itself.
     */
    @Test
    fun `3_3 level 1 has only the internal members`() = webDavTest {
        createTree()
        val report = sync("/")
        assertEquals(listOf("/a", "/c/"), report.changed)
        send("PUT", "/c/b", "longer")
        assertEquals(emptyList(), sync("/", report.token).hrefs)
        assertEquals(listOf("/c/b", "/c/d/"), sync("/c/").changed)
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.3):
     *
     * > When the client specifies the DAV:sync-level XML element with a value of "infinite", all appropriate member
     * > URLs of the collection specified as the request-URI are reported, provided child collections themselves also
     * > support the DAV:sync-collection report.
     *
     * First everything is reported, and then a change and a deletion on different levels. So one request is enough for
     * a whole tree.
     */
    @Test
    fun `3_3 level infinite has all members`() = webDavTest {
        createTree()
        val report = sync("/", level = "infinite")
        assertEquals(listOf("/a", "/c/", "/c/b", "/c/d/", "/c/d/e"), report.changed)
        send("PUT", "/c/d/e", "longer")
        send("DELETE", "/c/b")
        val next = sync("/", report.token, "infinite")
        assertEquals(listOf("/c/d/e"), next.changed)
        assertEquals(listOf("/c/b"), next.removed)
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.3):
     *
     * > DAV:sync-token values returned by the server are not specific to the value of the DAV:sync-level XML element
     * > used in the request. As such, clients MAY use a DAV:sync-token value from a request with one DAV:sync-level XML
     * > element value for a similar request with a different DAV:sync-level XML element value
     *
     * The test goes from 1 to `infinite` and back again with the same tokens.
     */
    @Test
    fun `3_3 tokens are not specific to the level`() = webDavTest {
        createTree()
        val token = sync("/").token
        send("PUT", "/a", "longer")
        send("PUT", "/c/d/e", "longer")
        assertEquals(listOf("/a", "/c/d/e"), sync("/", token, "infinite").changed)
        val next = sync("/", token, "infinite").token
        send("PUT", "/c/b", "longer")
        send("PUT", "/f", "x")
        assertEquals(listOf("/f"), sync("/", next).changed)
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.3):
     *
     * > When this occurs, the server MUST include a DAV:response element for the child collection with status 403
     * > (Forbidden). The 403 response MUST be sent once, when the collection is first reported to the client.
     *
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.3):
     *
     * > In such cases clients can perform the DAV:sync-collection report directly on the child collection instead. The
     * > DAV:error element MUST contain the DAV:sync-traversal-supported element.
     *
     * A ZFS dataset can be mounted within another one, and a snapshot has only one dataset. The test uses the dataset
     * `quota` in the test directory for this, and first makes sure that there really are two. The report on the outer
     * collection must have 403 for the inner one and nothing from within it, and must not repeat this the next time. A
     * report on the inner one must work.
     */
    @Test
    fun `3_3 a child collection that has to be synchronized on its own`() {
        // Another dataset is mounted here, and has its own snapshots.
        val stores = listOf(testRoot, testRoot.resolve("quota")).map { Files.getFileStore(it) }
        assertEquals(listOf("zfs", "zfs"), stores.map { it.type() })
        assertEquals(2, stores.map { it.name() }.toSet().size)
        webDavTest(root = { testRoot }) {
            // Other tests are using the rest of this collection at the same time.
            val report = sync("/", level = "infinite")
            assertEquals("HTTP/1.1 403 Forbidden", report.result.status("/quota/"))
            assertEquals(davName("sync-traversal-supported"), report.result.error("/quota/"))
            assertFalse(report.hrefs.any { it.startsWith("/quota/") && it != "/quota/" })
            assertFalse("/quota/" in sync("/", report.token, "infinite").hrefs) // must be sent once
            assertContains(sync("/").changed, "/quota/")
            sync("/quota/", sync("/quota/").token)
        }
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.3):
     *
     * > The DAV:sync-collection report is not supported at all on the child collection. The DAV:error element MUST
     * > contain the DAV:supported-report element.
     *
     * The user may not read one of the collections, so kdav cannot say what is in it. This must be reported once, both
     * in a first report and in one that follows a time when it could still be read. Once the user has permission again,
     * the collection must be reported with everything in it, because the client has never seen that.
     */
    @Test
    fun `3_3 a child collection that cannot be synchronized`() = webDavTest {
        createTree()
        val collection = directory.resolve("c")
        val token = sync("/", level = "infinite").token
        Files.setPosixFilePermissions(collection, PosixFilePermissions.fromString("-wx------"))

        val report = sync("/", level = "infinite")
        assertEquals(listOf("/a", "/c/"), report.hrefs)
        assertEquals("HTTP/1.1 403 Forbidden", report.result.status("/c/"))
        assertEquals(davName("supported-report"), report.result.error("/c/"))
        assertEquals(emptyList(), sync("/", report.token, "infinite").hrefs) // must be sent once
        assertEquals("HTTP/1.1 403 Forbidden", sync("/", token, "infinite").result.status("/c/"))

        Files.setPosixFilePermissions(collection, PosixFilePermissions.fromString("rwx------"))
        val again = sync("/", report.token, "infinite")
        assertEquals(listOf("/c/", "/c/b", "/c/d/", "/c/d/e"), again.changed)
        assertNull(again.result.status("/c/"))
    }
}
