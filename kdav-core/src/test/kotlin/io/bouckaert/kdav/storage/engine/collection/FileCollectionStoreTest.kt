package io.bouckaert.kdav.storage.engine.collection

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.textProperty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.nio.file.Files
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FileCollectionStoreTest {
    @Test
    fun `a collection whose properties do not fit is not created`() = storeTest {
        val error = assertFailsWith<StoreException> {
            store.createCollection(file, textProperty("p", "x".repeat(40_000)))
        }
        assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `only one of several concurrent collections with properties is created`() = storeTest {
        repeat(20) { round ->
            val results = List(8) { i ->
                async(Dispatchers.IO) {
                    runCatching { store.createCollection(path("c$round"), textProperty("p", "$i")) }
                }
            }.awaitAll()
            val winner = results.indexOf(results.single { it.isSuccess })
            assertEquals("$winner", store.find(path("c$round"))!!.properties.values.single().textContent)
            val reasons = results.mapNotNull { it.exceptionOrNull() }.map { (it as StoreException).reason }.toSet()
            assertEquals(setOf(StoreException.Reason.AlreadyExists), reasons)
        }
        assertEquals(20, directory.listDirectoryEntries().size)
    }

    @Test
    fun `a collection does not replace what another program made`() = storeTest {
        Files.createSymbolicLink(directory.resolve("link"), directory)
        Files.createDirectory(directory.resolve("a"))
        for ((name, reason) in listOf("link" to Reason.NameNotAllowed, "a" to Reason.AlreadyExists)) {
            for (properties in listOf(textProperty("p", "1"), emptyMap())) {
                val failure = assertFailsWith<StoreException> { store.createCollection(path(name), properties) }
                assertEquals(reason, failure.reason, name)
            }
        }
        assertEquals(emptyMap(), store.find(file)!!.properties)
    }

    @Test
    fun `a file has no order`() = storeTest {
        put("x")
        val failure = assertFailsWith<StoreException> { store.reorder(file, emptyList()) { "DAV:custom" } }
        assertEquals(Reason.ParentNotFound, failure.reason)
    }
}
