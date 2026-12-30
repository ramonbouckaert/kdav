package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.SlowListing
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.lockRequest
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.moveTo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

class FileResourceReaderTest {
    @Test
    fun `members in parts are the same as all at once`() = storeTest {
        repeat(1100) { directory.resolve("$it").createFile() }
        directory.resolve("c").createDirectory()
        directory.resolve(".kdav-upload-1").createFile()
        directory.resolve("link").createSymbolicLinkPointingTo(directory.resolve("1"))
        store.lock(ResourcePath(emptyList()), lockRequest()) {}
        store.membersInParts(ResourcePath(emptyList())) { flow ->
            val parts = flow.toList()
            assertTrue(parts.size >= 3 && parts.all { it.size in 1..500 }, "${parts.map { it.size }}")
            val members = store.members(ResourcePath(emptyList()))
            assertEquals(members.map { it.name }, parts.flatten().map { it.name }.sorted())
            assertEquals(1101, members.size)
            assertTrue(parts.flatten().all { it.resource.locks.size == 1 }) // the one of the collection
        }
    }

    @Test
    fun `a directory does not stay open if nobody needs the rest of it`() = storeTest {
        repeat(600) { directory.resolve("$it").createFile() }
        val disk = SlowListing(count = 500)
        val store = changedStore(directory, disk)
        // On a slow computer, there are fewer in the first part.
        store.membersInParts(ResourcePath(emptyList())) { assertTrue(it.first().size in 1..500) }
        assertEquals(0, disk.open.get())
        assertFailsWith<IllegalStateException> {
            store.membersInParts(ResourcePath(emptyList())) { parts -> parts.collect { error("the client is gone") } }
        }
        assertEquals(0, disk.open.get())
    }

    /** A disk on which [action] happens as soon as somebody looks at [file]. */
    private class ChangingDisk(private val file: Path, private val action: () -> Unit) :
        FileSystem by testFileSystem() {
        private val real = testFileSystem()
        private var isChanged = false

        override fun entry(path: Path): Entry? {
            if (path == file && !isChanged) {
                isChanged = true
                action()
            }
            return real.entry(path)
        }
    }

    /** After that, its members cannot be found, so without an error, some would be missing and nobody would know. */
    @Test
    fun `a collection cannot be moved, deleted or replaced while it is read`() = storeTest {
        val folder = directory.toRealPath().resolve("c")
        val moved = directory.resolve("moved")
        val changes = listOf(
            { folder.moveTo(moved) }, { folder.moveTo(moved).also { folder.createDirectory() } },
            { folder.toFile().deleteRecursively() },
        )
        val readers = listOf<suspend (ResourceStore) -> Unit>(
            { it.members(path("c")) }, { it.membersInParts(path("c")) { parts -> parts.collect() } },
        )
        for ((number, change) in changes.withIndex()) for (read in readers) {
            repeat(5) { folder.createDirectories().resolve("$it").createFile() }
            val store = changedStore(directory, ChangingDisk(folder.resolve("2")) { change() })
            val failure = assertFailsWith<StoreException>("$number") { read(store) }
            assertEquals(Reason.NotFound, failure.reason)
            for (left in listOf(folder, moved)) left.toFile().deleteRecursively()
        }
    }

    @Test
    fun `only a collection that is there has members`() = storeTest {
        put("x")
        val failure = assertFailsWith<StoreException> { store.membersInParts(path("missing")) { fail("it began") } }
        assertEquals(Reason.NotFound, failure.reason)
        assertFailsWith<StoreException> { store.membersInParts(file) { fail("it began") } }
    }
}
