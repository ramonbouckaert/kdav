package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RemovalTest {
    @Test
    fun `deleting a collection removes symlinks but not their targets`() = storeTest {
        directory.resolve("target").writeText("x")
        val collection = Files.createDirectory(directory.resolve("c"))
        Files.createSymbolicLink(collection.resolve("link"), directory.resolve("target"))
        assertEquals(emptyList(), store.delete(ResourcePath(listOf("c"))) {})
        assertEquals("x", directory.resolve("target").readText())
    }

    /** What another dataset looks like that is mounted at this place. */
    private fun mounted(entry: Entry) = entry.run {
        Entry(path, isDirectory, device + 1, inode, size, modified, changed, created, 1, mode, owner, group)
    }

    @Test
    fun `a dataset that is mounted in a collection is not emptied`() = storeTest {
        val mount = directory.toRealPath().resolve("c").createDirectory().resolve("mount").createDirectory()
        mount.resolve("a").writeText("x")
        val real = testFileSystem()
        val store = changedStore(directory, object : FileSystem by real {
            override fun entry(path: Path): Entry? = real.entry(path)?.let { if (path == mount) mounted(it) else it }
        })
        val failures = listOf(
            store.delete(path("c")) {}.single(),
            // Unlike that, this does not begin if it cannot delete everything.
            assertFailsWith<MemberException> { store.unbind(path("c")) }.member,
        )
        for (failure in failures) {
            assertEquals(path("c/mount") to Reason.Forbidden, failure.path to failure.cause.reason)
        }
        assertTrue(mount.resolve("a").exists())
    }
}
