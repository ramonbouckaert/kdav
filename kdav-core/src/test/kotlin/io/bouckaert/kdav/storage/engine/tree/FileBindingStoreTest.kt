package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storeTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class FileBindingStoreTest {
    @Test
    fun `only one of several concurrent bindings takes a free name`() = storeTest {
        val sources = (1..8).map { "s$it" }
        sources.forEach { directory.resolve(it).writeText(it) }
        repeat(20) { round ->
            val winners = sources.map { source ->
                async(Dispatchers.IO) {
                    runCatching { store.bind(path(source), path("t$round")) { _, existing -> check(existing == null) } }
                }
            }.awaitAll().withIndex().filter { it.value.isSuccess }.map { sources[it.index] }
            assertEquals(directory.resolve("t$round").readText(), winners.single())
        }
        assertEquals(28, directory.listDirectoryEntries().size)
    }
}
