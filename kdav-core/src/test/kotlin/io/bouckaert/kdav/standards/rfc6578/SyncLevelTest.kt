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

class SyncLevelTest {
    private suspend fun WebDavTestScope.createTree() {
        for (path in listOf("/c", "/c/d")) send("MKCOL", path)
        for (path in listOf("/a", "/c/b", "/c/d/e")) send("PUT", path, "x")
    }

    @Test
    fun `3_3 level 1 has only the internal members`() = webDavTest {
        createTree()
        val report = sync("/")
        assertEquals(listOf("/a", "/c/"), report.changed)
        send("PUT", "/c/b", "longer")
        assertEquals(emptyList(), sync("/", report.token).hrefs)
        assertEquals(listOf("/c/b", "/c/d/"), sync("/c/").changed)
    }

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
