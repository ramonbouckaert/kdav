package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class FileMoveStoreTest {
    @Test
    fun `only one of several concurrent moves takes a free name`() = storeTest {
        repeat(20) {
            val sources = (1..8).map { "s$it" }
            sources.forEach { directory.resolve(it).writeText(it) }
            val winners = sources.map { source ->
                async(Dispatchers.IO) {
                    runCatching { store.move(path(source), path("t")) { _, existing -> check(existing == null) } }
                }
            }.awaitAll().withIndex().filter { it.value.isSuccess }.map { sources[it.index] }
            assertEquals(directory.resolve("t").readText(), winners.single())
            val remaining = directory.listDirectoryEntries().map { it.name }
            assertEquals((sources - winners.toSet() + "t").toSet(), remaining.toSet())
            directory.listDirectoryEntries().forEach { Files.delete(it) }
        }
    }

    @Test
    fun `crossing moves do not deadlock`() = storeTest {
        val names = (1..6).map { "n$it" }
        names.forEach { directory.resolve(it).writeText(it) }
        withTimeout(30_000) {
            (1..400).map { i ->
                val from = path(names[i % names.size])
                val to = path(names[(i * 5 + 1) % names.size])
                async(Dispatchers.IO) { runCatching { store.move(from, to) { _, _ -> } } }
            }.awaitAll()
        }
    }

    @Test
    fun `moving a file onto its own hard link leaves only that one`() = storeTest {
        put("x")
        Files.createLink(directory.resolve("b"), directory.resolve("a"))
        assertFalse(store.move(file, path("b")) { _, _ -> }.created)
        assertEquals(listOf("b"), directory.listDirectoryEntries().map { it.name })
        assertEquals("x", directory.resolve("b").readText())
    }

    @Test
    fun `a collection with another dataset in it cannot be moved`() = storeTest {
        val collection = directory.resolve("c").createDirectory()
        val real = testFileSystem()
        val store = changedStore(directory, object : FileSystem by real {
            override fun mountsWithin(directory: Path) = listOf(directory.resolve("mounted"))
        })
        val failure = assertFailsWith<StoreException> { store.move(path("c"), path("d")) { _, _ -> } }
        assertEquals(Reason.Forbidden, failure.reason)
        assertEquals(true, collection.toFile().exists())
    }

    @Test
    fun `a collection that the user cannot change stays where it is`() = storeTest {
        val collection = directory.resolve("c").createDirectory()
        collection.toFile().setWritable(false)
        val failure = assertFailsWith<StoreException> { store.move(path("c"), path("d")) { _, _ -> } }
        assertEquals(Reason.NotPermitted, failure.reason)
        assertEquals(true, collection.toFile().exists())
    }

    @Test
    fun `nothing leaves a collection that the user cannot change`() = storeTest {
        val collection = directory.resolve("c").createDirectory()
        collection.resolve("a").writeText("x")
        collection.toFile().setWritable(false)
        val failure = assertFailsWith<StoreException> { store.move(path("c/a"), path("b")) { _, _ -> } }
        assertEquals(Reason.NotPermitted, failure.reason)
        assertEquals("x", collection.resolve("a").readText())
    }
}
