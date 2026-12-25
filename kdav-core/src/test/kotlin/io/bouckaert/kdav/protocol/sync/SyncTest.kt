package io.bouckaert.kdav.protocol.sync

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.property
import io.bouckaert.kdav.snapshotsFor
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.SYNC_TOKEN_PREFIX
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.syncToken
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectory
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** kdav's own choices in reporting changes. RFC conformance is tested in `standards`. */
class SyncTest {
    private suspend fun WebDavTestScope.set(path: String, property: String) = proppatch(
        path,
        "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>",
    )

    @Test
    fun `a change of properties counts`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/a", "/b", "/c/d")) send("PUT", path, "x")
        val token = sync("/").token
        set("/a", "<x:color xmlns:x='urn:x'>red</x:color>")
        set("/c", "<displayname>C</displayname>")
        assertEquals(listOf("/a", "/c/"), sync("/", token).changed)
        assertEquals(listOf("/a", "/c/"), sync("/", token, "infinite").changed)
    }

    @Test
    fun `locks do not count`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val token = sync("/").token
        val lock = lockToken("/c/a")
        assertEquals(token, syncToken("/"))
        // A client can lock what it wants to change, and then make sure that it knows the latest state.
        assertEquals(204, status("PUT", "/c/a", "If" to "</c/a> (<$lock>) </> (<$token>)", body = "y"))
        val changed = sync("/", token, "infinite")
        assertEquals(listOf("/c/a"), changed.changed)
        unlock("/c/a", lock)
        assertEquals(changed.token, syncToken("/"))
    }

    @Test
    fun `an outdated sync token does not hide that a lock token was submitted`() = webDavTest {
        send("PUT", "/a", "x")
        val token = sync("/").token
        val lock = lockToken("/a")
        send("PUT", "/b", "x")
        assertEquals(204, status("PUT", "/a", "If" to "</a> (<$lock>) </> (<$token>)", body = "y"))
        assertEquals(412, status("PUT", "/a", "If" to "</> (<$token>)", body = "z"))
        val response = lock("/b", "If" to "</> (<$token>)")
        assertEquals(412, response.status.value)
        assertEquals("", response.bodyAsText()) // nothing about a lock token
        assertEquals("y", text("/a"))
        // Without a body this would refresh a lock, but the header has no token for one.
        assertEquals(400, lock("/a", "If" to "</> (<${syncToken("/")}>)", body = null).status.value)
    }

    @Test
    fun `there is a new snapshot only if something has changed`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        send("PROPFIND", "/", "<propfind xmlns='DAV:'><propname/></propfind>")
        property("/", "supported-report-set")
        assertEquals(emptyList(), snapshotsFor(directory))
        val token = sync("/").token
        repeat(3) {
            assertEquals(token, sync("/", token).token)
            assertEquals(token, syncToken("/"))
            text("/c/a")
        }
        // Nor for a change elsewhere.
        assertEquals(1, snapshotsFor(directory).size)
        val inside = sync("/c/").token
        send("PUT", "/b", "x")
        assertEquals(inside, sync("/c/", inside).token)
        assertEquals(1, snapshotsFor(directory).size)
        assertNotEquals(token, sync("/", token).token)
        assertEquals(2, snapshotsFor(directory).size)
    }

    @Test
    fun `changes made by other programs count, but not to what is no resource`() = webDavTest {
        val token = sync("/").token
        directory.resolve("file").writeText("x")
        directory.resolve("directory").createDirectory().resolve("inside").writeText("x")
        directory.resolve("link").createSymbolicLinkPointingTo(directory.resolve("file"))
        directory.resolve(".kdav-upload-1").writeText("x")
        val report = sync("/", token, "infinite")
        assertEquals(listOf("/directory/", "/directory/inside", "/file"), report.hrefs)
        assertEquals(report.hrefs, sync("/", level = "infinite").hrefs)
    }

    @Test
    fun `a file that the user may not read`() = webDavTest {
        send("PUT", "/a", "x")
        val token = sync("/").token
        Files.setPosixFilePermissions(directory.resolve("a"), PosixFilePermissions.fromString("-w-------"))
        val report = sync("/", token)
        assertNull(report.result.status("/a")) // section 3.2 forbids one
        assertEquals(setOf(davName("getetag")), report.result.properties("/a", 403).keys)
        assertEquals(davName("need-privileges"), report.result.condition("/a", 403))
        assertEquals(emptyList(), sync("/", report.token).hrefs)
        Files.setPosixFilePermissions(directory.resolve("a"), PosixFilePermissions.fromString("rw-------"))
        assertEquals(setOf(davName("getetag")), sync("/", report.token).result.properties("/a").keys)
    }

    @Test
    fun `a redirect reference is reported itself`() = webDavTest {
        val token = sync("/").token
        redirect("/r", "http://example.com/")
        val report = sync("/", token, properties = "<reftarget/>")
        assertNull(report.result.status("/r")) // section 3.2 forbids one
        assertEquals("http://example.com/", report.result.value("/r", "reftarget"))
        val changed =
            changeRedirect("UPDATEREDIRECTREF", "/r", "http://example.com/other", null, "Apply-To-Redirect-Ref" to "T")
        assertTrue(changed.status.isSuccess())
        assertEquals(listOf("/r"), sync("/", report.token).changed)
    }

    @Test
    fun `something deleted while the report is made`() {
        var delete: (suspend () -> Unit)? = null
        // Deletes after the snapshot was taken, and before the properties are looked up.
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun changes(
                    path: ResourcePath,
                    token: String?,
                    recurse: Boolean,
                    limit: Int,
                ) = store.changes(path, token, recurse, limit).also { delete?.invoke() }
            }
        }
        webDavTest(wrap = wrap) {
            suspend fun create() {
                send("MKCOL", "/c")
                for (path in listOf("/a", "/c/b", "/z")) send("PUT", path, "x")
            }
            val empty = sync("/").token
            create()
            delete = {
                send("DELETE", "/a")
                send("DELETE", "/c")
            }
            val first = sync("/", level = "infinite")
            assertEquals(listOf("/z"), first.changed)
            assertEquals(emptyList(), first.removed) // section 3.4 forbids it
            create()
            val later = sync("/", empty, "infinite")
            assertEquals(listOf("/z"), later.changed)
            assertEquals(listOf("/a", "/c/"), later.removed)
            delete = null
            assertEquals(listOf("/a", "/c/"), sync("/", later.token, "infinite").removed)
        }
    }

    @Test
    fun `an unknown lock token is not looked up as a sync token`() = webDavTest {
        assertTrue(sync("/").token.startsWith(SYNC_TOKEN_PREFIX))
        assertEquals(412, status("PROPFIND", "/", "If" to "(<urn:uuid:0>)"))
        assertEquals(412, status("PROPFIND", "/", "If" to "(<${SYNC_TOKEN_PREFIX}x>)"))
    }
}
