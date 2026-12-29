package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.Quota
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.linux.describe
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.UserDefinedFileAttributeView
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FileCopyStoreTest {
    @Test
    fun `a copy has foreign attributes and is not a hard link`() = storeTest {
        put("x")
        Files.setAttribute(directory.resolve("a"), "user:other", ByteBuffer.wrap("kept".toByteArray()))
        store.copy(file, path("b"), true) { _, _ -> }
        assertEquals("kept", String(Files.getAttribute(directory.resolve("b"), "user:other") as ByteArray))
        assertEquals(1, Files.getAttribute(directory.resolve("b"), "unix:nlink"))
    }

    @Test
    fun `symlinks are not copied or replaced`() = storeTest {
        Files.createDirectory(directory.resolve("c"))
        directory.resolve("c/a").writeText("x")
        Files.createSymbolicLink(directory.resolve("c/link"), directory.resolve("c/a"))
        store.copy(path("c"), path("d"), true) { _, _ -> }
        assertEquals(listOf("a"), directory.resolve("d").listDirectoryEntries().map { it.name })

        val transfers = listOf<suspend () -> Unit>(
            { store.copy(path("c/a"), path("c/link"), true) { _, _ -> } },
            { store.move(path("c/a"), path("c/link")) { _, _ -> } },
        )
        for (transfer in transfers) {
            assertEquals(StoreException.Reason.NameNotAllowed, assertFailsWith<StoreException> { transfer() }.reason)
        }
        assertEquals(setOf("a", "link"), directory.resolve("c").listDirectoryEntries().map { it.name }.toSet())
    }

    @Test
    fun `a copy that cannot replace the content puts the attributes back`() = storeTest {
        put("x")
        Files.setAttribute(directory.resolve("a"), "user:new", ByteBuffer.wrap("new".toByteArray()))
        // Linux does not let anyone write to a program while it runs.
        val program = Files.copy(Path.of("/bin/sleep").toRealPath(), directory.resolve("sleep"))
        program.toFile().setExecutable(true)
        Files.setAttribute(program, "user:old", ByteBuffer.wrap("old".toByteArray()))
        val size = Files.size(program)
        val process = ProcessBuilder(program.toString(), "60").start()
        try {
            val failure = store.copy(file, path("sleep"), true) { _, _ -> }.failures.single()
            assertEquals(path("sleep"), failure.path)
            assertTrue(process.isAlive)
        } finally {
            process.destroyForcibly().waitFor()
        }
        val attributes = Files.getFileAttributeView(program, UserDefinedFileAttributeView::class.java).list()
        assertEquals(listOf("old"), attributes)
        assertEquals(size, Files.size(program))
        assertEquals(setOf("a", "sleep"), directory.listDirectoryEntries().map { it.name }.toSet())
    }

    @Test
    fun `crossing copies and uploads do not deadlock or mix`() = storeTest {
        val names = (1..8).map { "n$it" }
        for (collection in listOf("c", "d")) {
            Files.createDirectory(directory.resolve(collection))
            for (name in names) directory.resolve("$collection/$name").writeText(collection.repeat(50_000))
        }
        withTimeout(60_000) {
            (1..120).map { i ->
                async(Dispatchers.IO) {
                    val (from, to) = if (i % 2 == 0) "c" to "d" else "d" to "c"
                    if (i % 3 == 0) {
                        val content = ByteBuffer.wrap("e".repeat(50_000).toByteArray())
                        store.put(path("$to/${names[i % 8]}"), Upload { it.write(content) }) {}
                    } else {
                        assertEquals(emptyList(), store.copy(path(from), path(to), true) { _, _ -> }.failures)
                    }
                }
            }.awaitAll()
        }
        for (collection in listOf("c", "d")) {
            val files = directory.resolve(collection).listDirectoryEntries()
            assertEquals(names, files.map { it.name }.sorted())
            for (file in files) {
                val text = file.readText()
                assertEquals(50_000 to 1, text.length to text.toSet().size)
            }
        }
    }

    @Test
    fun `a refused copy leaves nothing behind`() = storeTest {
        put("x")
        var checks = 0
        assertFailsWith<IllegalStateException> {
            store.copy(file, path("b"), true) { _, _ -> check(++checks < 2) } // passes, then fails after copying
        }
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a file that has just become a collection is not there`() = storeTest {
        put("x")
        val failure = assertFailsWith<StoreException> {
            store.copy(file, path("b"), true) { _, _ ->
                directory.resolve("a").deleteExisting()
                directory.resolve("a").createDirectory()
            }
        }
        assertEquals(Reason.NotFound, failure.reason)
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a collection can be changed where nothing can be added`() = storeTest {
        directory.resolve("s").createDirectory().resolve("new").writeText("new")
        val target = directory.resolve("p").createDirectory().resolve("c").createDirectory()
        target.resolve("old").writeText("old")
        Files.createSymbolicLink(target.resolve("link"), directory)
        target.parent.toFile().setWritable(false)
        val result = store.copy(path("s"), path("p/c"), true) { _, _ -> }
        assertEquals(false to emptyList(), result.created to result.failures)
        assertEquals(listOf("new"), target.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a file that is gone cannot be created where nothing can be added`() = storeTest {
        put("new")
        val collection = directory.resolve("p").createDirectory()
        val target = collection.resolve("b")
        for (isReplaced in listOf(false, true)) {
            target.writeText("old")
            collection.toFile().setWritable(false)
            val failure = assertFailsWith<StoreException> {
                store.copy(file, path("p/b"), true) { _, _ ->
                    collection.toFile().setWritable(true)
                    if (isReplaced) target.moveTo(collection.resolve("old")) else target.deleteExisting()
                    if (isReplaced) target.writeText("another")
                    collection.toFile().setWritable(false)
                }
            }
            assertEquals(Reason.NotPermitted, failure.reason)
            collection.toFile().setWritable(true)
        }
        assertEquals("another", target.readText())
    }

    /** A store where the content of files cannot be copied because of this [failure]. */
    private fun StoreTestScope.storeWith(failure: IOException) = testFileSystem().let { real ->
        changedStore(directory, object : FileSystem by real {
            override fun clone(source: FileChannel, sink: FileChannel, start: Long): Long = throw failure
        })
    }

    @Test
    fun `a failure is reported for the side that has it`() = storeTest {
        directory.resolve("c").createDirectory().resolve("a").writeText("x")
        val reasons = mapOf(28 to (Reason.DiskFull to "d/a"), 5 to (Reason.Forbidden to "c/a"))
        for ((error, expected) in reasons) {
            val store = storeWith(FileSystemException("a", null, describe(error)))
            val failure = store.copy(path("c"), path("d"), true) { _, _ -> }.failures.single()
            assertEquals(expected.first to path(expected.second), failure.cause.reason to failure.path)
        }
    }

    @Test
    fun `a failure that is not about the file is not hidden`() = storeTest {
        put("x")
        assertFailsWith<IOException> { storeWith(IOException("broken")).copy(file, path("b"), true) { _, _ -> } }
        val full = storeWith(IOException(describe(28)))
        val failure = assertFailsWith<StoreException> { full.copy(file, path("b"), true) { _, _ -> } }
        assertEquals(Reason.DiskFull, failure.reason)
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a full disk is noticed before anything is overwritten`() = storeTest {
        put("new")
        val collection = directory.resolve("p").createDirectory()
        val target = collection.resolve("b").apply { writeText("old") }
        val real = testFileSystem()
        val store = changedStore(directory, object : FileSystem by real {
            override fun quota(path: Path) = Quota(available = 0, used = 0)
        })
        store.copy(file, path("p/b"), true) { _, _ -> } // there is room after all, as a trial shows
        assertEquals("new", target.readText())
        target.writeText("old")
        collection.toFile().setWritable(false) // now there is nowhere to try
        val failure = assertFailsWith<StoreException> { store.copy(file, path("p/b"), true) { _, _ -> } }
        assertEquals(Reason.DiskFull, failure.reason)
        assertEquals("old", target.readText())
    }

    @Test
    fun `another file is not copied in place of the source`() = storeTest {
        put("source")
        val collection = directory.resolve("p").createDirectory()
        val target = collection.resolve("b").apply { writeText("old") }
        collection.toFile().setWritable(false)
        val failure = assertFailsWith<StoreException> {
            store.copy(file, path("p/b"), true) { _, _ ->
                directory.resolve("a").moveTo(directory.resolve("moved"))
                directory.resolve("a").writeText("another")
            }
        }
        assertEquals(Reason.NotFound, failure.reason)
        assertEquals("old", target.readText())
    }

    @Test
    fun `nothing is put in place of a collection that could not be deleted`() = storeTest {
        put("new")
        val kept = directory.toRealPath().resolve("c").createDirectory().resolve("kept").apply { writeText("old") }
        val real = testFileSystem()
        val store = changedStore(directory, object : FileSystem by real {
            // Nothing told kdav about this when it checked whether this is possible.
            override fun deleteIfExists(path: Path) =
                if (path == kept) throw AccessDeniedException("$path") else real.deleteIfExists(path)
        })
        val failure = store.copy(file, path("c"), true) { _, _ -> }.failures.single()
        assertEquals(path("c/kept") to Reason.NotPermitted, failure.path to failure.cause.reason)
        assertEquals("old", kept.readText())
    }
}
