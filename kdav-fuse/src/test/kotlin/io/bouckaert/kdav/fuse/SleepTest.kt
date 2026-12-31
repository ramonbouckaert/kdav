package io.bouckaert.kdav.fuse

import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.fuse.sleep.FakeLogind
import io.bouckaert.kdav.javaCommand
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * kdav-fuse is told that the computer goes to sleep. Linux cannot freeze a program that waits for a file, so none may
 * do that from then on, or the computer stays on.
 */
class SleepTest {
    @TempDir
    lateinit var directory: Path

    private val server = TestServer()
    private val folder get() = directory.resolve("mounted")

    /** Where Java looks for the server, in place of the network. */
    private val hosts get() = directory.resolve("hosts")
    private val logind by lazy { FakeLogind(directory) }
    private val isAnswered = CountDownLatch(1)
    private var process: Process? = null

    @AfterTest
    fun cleanUp() {
        isAnswered.countDown()
        process?.toHandle()?.destroy()
        assertTrue(process?.waitFor(20, TimeUnit.SECONDS) != false)
        logind.close()
        server.close()
    }

    private fun setNetwork(isThere: Boolean) = hosts.writeText(if (isThere) "127.0.0.1 server.test\n" else "\n")

    private fun mount() {
        folder.createDirectory()
        setNetwork(true)
        val url = "http://server.test:${server.port}"
        val command = javaCommand("io.bouckaert.kdav.fuse.MainKt", url, "$folder")
        // After a night, Java does not know the address from before anymore.
        val network = listOf("-Djdk.net.hosts.file=$hosts", "-Dsun.net.inetaddr.ttl=0")
        val builder = ProcessBuilder(command.take(1) + network + command.drop(1))
        builder.environment()["DBUS_SYSTEM_BUS_ADDRESS"] = logind.address
        process = builder.redirectErrorStream(true).start().apply { awaitMount(folder) }
        awaitUntil { logind.delays.isNotEmpty() }
    }

    private fun read(name: String) = FutureTask { folder.resolve(name).readText() }
        .also { thread(isDaemon = true) { it.run() } }

    @Test
    fun `no program waits for the server while the computer sleeps`() {
        server.directory.resolve("a").writeText("hello")
        server.directory.resolve("slow").createDirectory()
        server.intercept = {
            if ("/slow" in it) isAnswered.await()
            null
        }
        mount()
        assertEquals(listOf("sleep", "kdav-fuse", "delay"), logind.delays.single().filterIndexed { i, _ -> i != 2 })
        val waiting = read("slow/file")
        awaitUntil { server.requests.any { "/slow" in it } }
        assertFalse(waiting.isDone)

        logind.goToSleep()
        val e = assertFailsWith<ExecutionException> { waiting.get(5, TimeUnit.SECONDS) }
        assertIs<IOException>(e.cause)
        awaitUntil { logind.delays.isEmpty() }
        val requests = server.requestsOf {
            repeat(3) { assertFailsWith<IOException> { folder.resolve("other $it").readText() } }
        }
        assertEquals(emptyList(), requests)
        isAnswered.countDown() // This has kept a thread of the server, which may have only two.

        logind.wakeUp()
        awaitUntil { runCatching { folder.resolve("a").readText() }.getOrNull() == "hello" }
        assertEquals(1, logind.delays.size)

        // The next time is no different, except that nobody says when it is over.
        logind.goToSleep()
        awaitUntil { logind.delays.isEmpty() }
        logind.close()
        awaitUntil { runCatching { folder.resolve("a").readText() }.isSuccess }
        process!!.toHandle().destroy()
        assertContains(process!!.inputReader().readText(), "This computer is going to sleep")
    }

    @Test
    fun `programs do not notice that the network comes back late`() {
        server.directory.resolve("a").writeText("hello")
        mount()
        logind.goToSleep()
        awaitUntil { logind.delays.isEmpty() }
        setNetwork(false)
        logind.wakeUp()
        var waiting = read("a")
        // Until kdav-fuse has heard of that, it still refuses everything at once.
        awaitUntil {
            Thread.sleep(300)
            !waiting.isDone.also { if (it) waiting = read("a") }
        }
        Thread.sleep(1500)
        assertFalse(waiting.isDone)
        setNetwork(true)
        // Java must not remember that there was no such name.
        assertEquals("hello", waiting.get(3, TimeUnit.SECONDS))
    }
}
