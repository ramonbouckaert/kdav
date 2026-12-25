package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.snapshotPrefix
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.engine.SharedParts
import io.bouckaert.kdav.storage.engine.StorageEngine
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.zfs.Snapshots
import io.bouckaert.kdav.storage.zfs.StoredNames
import io.bouckaert.kdav.storage.zfs.ZfsFileSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.file.Path
import java.time.InstantSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

private const val CUSTOM = "DAV:custom"

/**
 * Something is added to the ordered collection `c` while another member is added too. Both change the order, so one has
 * to wait for the other, even if another collection has just taken the place of the one that was at `c`.
 */
class ReplacedCollectionTest {
    private val directory = createTestDirectory().toRealPath()
    private val lookups = AtomicInteger(Int.MIN_VALUE)
    private val isAdding = AtomicBoolean()
    private lateinit var other: Deferred<Unit>

    private val store: ResourceStore = StorageEngine(
        SharedParts(directory, Snapshots(snapshotPrefix(directory)), Dispatchers.IO, InstantSource.system()),
        InterruptedFileSystem(ZfsFileSystem(user = null, StoredNames())),
    )

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private fun path(path: String) = ResourcePath(path.split('/'))

    private inner class InterruptedFileSystem(private val real: FileSystem) : FileSystem by real {
        /** The first time, kdav finds out where the new member will be. The second time, it finds what to hold. */
        override fun entry(path: Path): Entry? = real.entry(path).also {
            if (path == directory.resolve("c") && lookups.incrementAndGet() == 2) {
                runBlocking { store.move(path("d"), path("c")) { _, _ -> } }
            }
        }

        override fun move(source: Path, target: Path) {
            addOther(target)
            real.move(source, target)
        }

        override fun link(link: Path, existing: Path) {
            addOther(link)
            real.link(link, existing)
        }
    }

    /** Starts to add another member when `c/new` is about to get its name, which is after its place was recorded. */
    private fun addOther(target: Path) {
        if (target != directory.resolve("c/new") || !isAdding.compareAndSet(false, true)) return
        other = CoroutineScope(Dispatchers.IO).async { store.createCollection(path("c/other")) }
        runBlocking { withTimeoutOrNull(1.seconds) { other.join() } }
    }

    private suspend fun put(name: String, position: Position? = null) =
        store.put(path(name), Upload { it.write(ByteBuffer.wrap("x".toByteArray())) }, position = position) {}

    private fun assertPlaceIsKept(add: suspend () -> Unit) = runBlocking {
        for (name in listOf("c", "d")) {
            store.createCollection(path(name), orderingType = CUSTOM)
            put("$name/in-$name")
        }
        lookups.set(0)
        add()
        other.await()
        assertEquals(listOf("new", "in-d", "other"), store.members(path("c")).map { it.name })
    }

    @Test
    fun `a new collection keeps its place`() = assertPlaceIsKept {
        store.createCollection(path("c/new"), position = Position.First)
    }

    @Test
    fun `a new redirect keeps its place`() = assertPlaceIsKept {
        store.createRedirect(path("c/new"), Redirect("/", isPermanent = false), position = Position.First)
    }
}
