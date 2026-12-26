package io.bouckaert.kdav.storage.engine.sync

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.snapshotPrefix
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.SYNC_TOKEN_PREFIX
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.SyncResult
import io.bouckaert.kdav.storage.filesystem.Dataset
import io.bouckaert.kdav.storage.metadata.snapshot.Snapshot
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import io.bouckaert.kdav.storage.zfs.Snapshots
import io.bouckaert.kdav.storeTest
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SnapshotSyncStoreTest {
    private val root = ResourcePath(emptyList())

    private suspend fun ResourceStore.sync(
        path: ResourcePath = root,
        token: String? = null,
        limit: Int = Int.MAX_VALUE,
    ): SyncResult? = changes(path, token, recurse = true, limit)

    private fun SyncResult?.names() = assertNotNull(this).changes.map { it.path.name }

    private fun timeOf(token: String) = assertNotNull(SyncToken.parse(token)).snapshot

    /** A store that finds out during a comparison that a snapshot is gone, if [isGone] says so. */
    private fun StoreTestScope.forgetfulStore(isGone: (Snapshot) -> Boolean): ResourceStore {
        val real = Snapshots(snapshotPrefix(directory))
        return changedStore(directory, snapshots = object : SnapshotStore by real {
            override fun exists(snapshot: Snapshot) = !isGone(snapshot) && real.exists(snapshot)
        })
    }

    @Test
    fun `only collections have changes`() = storeTest {
        put("x")
        for (path in listOf(file, path("missing"), path("a/b"))) {
            assertEquals(Reason.NotFound, assertFailsWith<StoreException> { store.sync(path) }.reason)
        }
    }

    @Test
    fun `there are no changes without snapshots`() = storeTest {
        val real = Snapshots(snapshotPrefix(directory))
        val store = changedStore(directory, snapshots = object : SnapshotStore by real {
            override fun datasetOf(directory: Path): Dataset? = null
        })
        assertNull(store.sync())
        assertNull(assertNotNull(store.find(root)).sync)
    }

    @Test
    fun `a snapshot that is destroyed during a comparison does not look like changes`() = storeTest {
        put("x")
        val token = assertNotNull(store.sync()).token
        directory.resolve("b").writeText("x")
        val time = timeOf(token)
        assertNull(forgetfulStore { it.name.time == time }.sync(token = token))
        assertNull(forgetfulStore { it.name.time != time }.sync(token = token))
        assertEquals(listOf("b"), store.sync(token = token).names())
    }

    @Test
    fun `a token is only for the collection that it was made for`() = storeTest {
        directory.resolve("c").createDirectory()
        val token = assertNotNull(store.sync()).token
        val inside = assertNotNull(store.sync(path("c"))).token
        directory.resolve("d").createDirectory()
        assertNull(store.sync(path("c"), token))
        assertNull(store.sync(root, inside))
        assertNull(store.sync(path("d"), token)) // that was not there at the time
        assertNull(store.sync(root, "$token?"))
        assertNull(store.sync(root, token.replace(Regex("/\\d{8}T"), "/20261332T"))) // there is no such date
    }

    @Test
    fun `a file that became a collection is all new`() = storeTest {
        put("x")
        assertNotNull(store.sync())
        directory.resolve("a").deleteExisting()
        directory.resolve("a").createDirectory().resolve("b").writeText("x")
        assertEquals(listOf("b"), store.sync(file).names())
    }

    @Test
    fun `only a token for everything can be that of the present state`() = storeTest {
        for (name in listOf("a", "b", "c")) directory.resolve(name).writeText("x")
        val first = assertNotNull(store.sync(limit = 1))
        assertFalse(first.isComplete)
        val second = assertNotNull(store.sync(token = first.token, limit = 1))
        assertEquals(listOf("a", "b"), first.names() + second.names())
        val last = assertNotNull(store.sync(token = second.token, limit = 1))
        assertTrue(last.isComplete)
        val sync = assertNotNull(assertNotNull(store.find(root)).sync)
        assertTrue(sync.isCurrent(last.token))
        val gone = "${SYNC_TOKEN_PREFIX}20200101T000000.000000Z/1"
        for (token in listOf(first.token, second.token, "", gone)) assertFalse(sync.isCurrent(token), token)
    }

    @Test
    fun `the rest of some changes needs the snapshot that they started from`() = storeTest {
        val before = assertNotNull(store.sync()).token
        for (name in listOf("a", "b")) directory.resolve(name).writeText("x")
        val part = assertNotNull(store.sync(token = before, limit = 1)).token
        assertEquals(listOf("b"), store.sync(token = part).names())
        val time = timeOf(before)
        assertNull(forgetfulStore { it.name.time == time }.sync(token = part))
    }

    @Test
    fun `a collection that is deleted just before the snapshot`() = storeTest {
        val collection = directory.resolve("c").createDirectory()
        val real = Snapshots(snapshotPrefix(directory))
        val store = changedStore(directory, snapshots = object : SnapshotStore by real {
            override fun create(dataset: Dataset): Snapshot {
                collection.deleteExisting()
                return real.create(dataset)
            }
        })
        assertEquals(Reason.NotFound, assertFailsWith<StoreException> { store.sync(path("c")) }.reason)
    }
}
