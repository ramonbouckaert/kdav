package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.User
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.OpenDirectory
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import io.bouckaert.kdav.userAt
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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

    @Test
    fun `what is added to a collection at the last moment stays if the user may not use its path`() = storeTest {
        val collection = directory.toRealPath().resolve("c")
        val real = testFileSystem()
        var isAdded = false
        val changed = changedStore(directory, object : FileSystem by real {
            override fun actingAs(user: SystemUser?): FileSystem = this

            // This is the first thing that is done after checking what is in the collection.
            override fun open(directory: Path): OpenDirectory {
                if (!isAdded && directory == collection.parent) {
                    isAdded = true
                    collection.resolve("d/secret").writeText("secret")
                    collection.resolve("d/x").writeText("x")
                }
                return real.open(directory)
            }
        })
        for ((paths, left) in mapOf("/|/c/(.*/)?|/c/.*x" to listOf("secret"), ".*" to emptyList(), null to emptyList())) {
            collection.resolve("d").createDirectories()
            isAdded = false
            changed.actingAs(if (paths == null) User("a") else userAt("a", paths)).unbind(path("c"))
            assertTrue(isAdded)
            assertFalse(collection.exists())
            val files = directory.toFile().walk().filter { it.isFile }.toList()
            assertEquals(left, files.map { it.name }, "$paths")
            directory.listDirectoryEntries().forEach { it.toFile().deleteRecursively() }
        }
    }
}
