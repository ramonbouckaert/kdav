package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.storage.SystemUser
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.io.path.deleteExisting
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** `LinuxUsersTest` in `kdav-server` tests the rest, because it takes root to act as another user. */
class ThreadUserTest {
    @Test
    fun `a virtual thread cannot act as another user`() {
        val failure = CompletableFuture<Throwable?>()
        Thread.startVirtualThread {
            val daemon = SystemUser(1, "daemon", 1, emptyList())
            failure.complete(runCatching { ThreadUser.run(daemon) { } }.exceptionOrNull())
        }
        assertContains(failure.get()?.message.orEmpty(), "platform threads")
    }

    @Test
    fun `a thread stays the same user if it cannot act as another`() {
        val nobody = SystemUser(-1, "nobody", -1, emptyList()) // even root cannot be this one
        assertEquals("other", ThreadUser.run(nobody, otherwise = { "other" }) { "nobody" })
        assertFailsWith<IllegalStateException> { ThreadUser.run(nobody) { } }
        val file = createTestDirectory()
        try {
            assertEquals(SystemUser.process.id, Files.getAttribute(file, "unix:uid"))
        } finally {
            file.deleteExisting()
        }
    }

    /** Even without other users, everything that reads names or runs `zfs` says that it does so as this process. */
    @Test
    fun `on an unknown processor, only acting as another user fails`() {
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process = ProcessBuilder(
            java, "--enable-native-access=ALL-UNNAMED", "-cp", System.getProperty("java.class.path"),
            "io.bouckaert.kdav.storage.linux.UnknownArchitectureKt",
        ).redirectErrorStream(true).start()
        val lines = process.inputReader().readLines()
        assertEquals(listOf("It works", "kdav cannot act as other Linux users on unknown"), lines)
        assertEquals(0, process.waitFor())
    }
}
