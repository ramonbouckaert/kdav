package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.destroySnapshots
import io.bouckaert.kdav.snapshotPrefix
import io.bouckaert.kdav.snapshotsFor
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.Dataset
import io.bouckaert.kdav.storage.metadata.snapshot.Snapshot
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotNames
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import io.bouckaert.kdav.storage.metadata.snapshot.VersionId
import io.bouckaert.kdav.testRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.time.InstantSource
import kotlin.io.path.createDirectory
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.moveTo
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ZfsVersionTest {
    private val directory = createTestDirectory()
    private val path = ResourcePath(listOf("a"))
    private val file = directory.resolve("a").apply { writeText("one") }

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
        destroySnapshots(directory)
    }

    private fun store(prefix: String) =
        ZfsStore(directory, Dispatchers.IO, InstantSource.system(), Snapshots(prefix, includesOthers = false))

    @Test
    fun `if there is no snapshot of a file that is changed back, it stays as it was`() = runBlocking {
        // The name of that snapshot is longer than any other, and too long for ZFS.
        val room = 255 - Files.getFileStore(testRoot).name().length - "@".length
        val store = store(snapshotPrefix(directory).padEnd(room - 60, 'x'))
        Files.setAttribute(file, "user:mime_type", "text/x-one".toByteArray())
        val first = assertNotNull(store.addVersion(path) { true })
        file.writeText("second")
        Files.setAttribute(file, "user:mime_type", "text/x-two".toByteArray())
        val second = assertNotNull(store.addVersion(path) { true })
        val modified = file.getLastModifiedTime()

        val failure = assertFailsWith<StoreException> { store.restoreVersion(path, first.id) {} }
        assertEquals(Reason.VersionNotKept, failure.reason)
        assertEquals("second", file.readText())
        assertEquals("text/x-two", (Files.getAttribute(file, "user:mime_type") as ByteArray).decodeToString())
        assertEquals(modified, file.getLastModifiedTime())
        val versions = assertNotNull(store.find(path)?.versions)
        assertEquals(second.id to true, versions.current.id to versions.isCheckedIn)
        assertEquals(2, snapshotsFor(directory).size)
    }

    @Test
    fun `a file is not found if its collection is moved before the snapshot is made`() = runBlocking {
        val collection = directory.resolve("c").createDirectory()
        val inside = collection.resolve("a").apply { writeText("one") }
        val snapshots = Snapshots(snapshotPrefix(directory), includesOthers = false)
        fun store(beforeSnapshot: () -> Unit) = ZfsStore(
            directory, Dispatchers.IO, InstantSource.system(),
            object : SnapshotStore by snapshots {
                override fun createForVersion(dataset: Dataset, inode: Long, restored: VersionId?): Snapshot {
                    beforeSnapshot()
                    return snapshots.createForVersion(dataset, inode, restored)
                }
            },
        )

        val elsewhere = directory.resolve("d")
        val path = ResourcePath(listOf("c", "a"))
        suspend fun reasonIfMoved() =
            assertFailsWith<StoreException> { store { collection.moveTo(elsewhere) }.addVersion(path) { true } }.reason
        assertEquals(Reason.NotFound, reasonIfMoved())
        elsewhere.moveTo(collection)
        // Now there is a version that could be mistaken for the new one.
        assertNotNull(store {}.addVersion(path) { true })
        inside.writeText("second")
        assertEquals(Reason.NotFound, reasonIfMoved())
    }

    @Test
    fun `the store itself refuses what makes no sense`() = runBlocking {
        val store = store(snapshotPrefix(directory))
        suspend fun reason(block: suspend () -> Unit) = assertFailsWith<StoreException> { block() }.reason
        val root = ResourcePath(emptyList())
        assertEquals(Reason.Forbidden, reason { store.addVersion(root) { true } })
        assertEquals(Reason.NotFound, reason { store.addVersion(ResourcePath(listOf("b"))) { true } })
        assertNull(store.addVersion(path) { false })
        val version = assertNotNull(store.addVersion(path) { true })
        assertEquals(Reason.Forbidden, reason { store.restoreVersion(path, "x") {} })
        assertEquals(Reason.Forbidden, reason { store.restoreVersion(root, version.id) {} })
        file.writeText("not in a version")
        assertEquals(Reason.Forbidden, reason { store.restoreVersion(path, version.id) {} })
        assertEquals("not in a version", file.readText())
        assertEquals(emptyList(), store.versions(root, version.id))
        assertEquals(emptyList(), store.versions(path, "../${version.id}"))
        assertEquals(Reason.NotFound, reason { store.open(path, "x") })
    }

    @Test
    fun `IDs of versions survive being sent and returned`() {
        val id = VersionId(0x12a4e, "0123456789abcdef0123456789abcdef")
        assertEquals("12a4e-0123456789abcdef0123456789abcdef", id.toString())
        assertEquals(id, VersionId.parse(id.toString()))
        for (text in listOf("", "12a4e", "12a4e-", "-${id.hash}", "$id/", "${id}0", id.toString().uppercase())) {
            assertNull(VersionId.parse(text), text)
        }
    }

    @Test
    fun `the names of snapshots say what they are for`() {
        fun snapshot(label: String) = SnapshotNames().parse(label)
        val hash = "0123456789abcdef0123456789abcdef"
        val time = "20261225T103107.123456Z"
        val version = snapshot("kdav-version-$time-12a4e")
        assertEquals(listOf(0x12a4eL, null, time), version.run { listOf(inode, restored, this.time) })
        val restored = snapshot("kdav-version-$time-12a4e-$hash")
        assertEquals(listOf(0x12a4eL, VersionId(0x12a4e, hash)), restored.run { listOf(inode, this.restored) })
        assertNotNull(restored.made)
        for (label in listOf("nightly", "kdav-version-1", "kdav-version-$time-x", "my-kdav-version-$time-12a4e")) {
            assertEquals(listOf(null, null, null), snapshot(label).run { listOf(inode, this.restored, made) }, label)
        }
    }
}
