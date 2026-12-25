package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storeTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.UserDefinedFileAttributeView
import kotlin.io.path.listDirectoryEntries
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
}
