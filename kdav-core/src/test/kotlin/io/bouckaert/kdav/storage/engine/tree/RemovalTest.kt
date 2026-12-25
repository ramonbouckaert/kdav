package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storeTest
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class RemovalTest {
    @Test
    fun `deleting a collection removes symlinks but not their targets`() = storeTest {
        directory.resolve("target").writeText("x")
        val collection = Files.createDirectory(directory.resolve("c"))
        Files.createSymbolicLink(collection.resolve("link"), directory.resolve("target"))
        assertEquals(emptyList(), store.delete(ResourcePath(listOf("c"))) {})
        assertEquals("x", directory.resolve("target").readText())
    }
}
