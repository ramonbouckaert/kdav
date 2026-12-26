package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.testFileSystem
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class ThreadIdentityTest {
    @Test
    fun `what cannot be done as the owner is done as the server`() {
        val fileSystem = testFileSystem()
        val file = assertNotNull(fileSystem.entry(Path.of("/etc/passwd"))) // this belongs to root
        assertEquals("x", fileSystem.asOwnerOf(file) { "x" })
        val result = CompletableFuture<String>()
        Thread.startVirtualThread { result.complete(fileSystem.asOwnerOf(file) { "x" }) }
        assertEquals("x", result.get())
    }
}
