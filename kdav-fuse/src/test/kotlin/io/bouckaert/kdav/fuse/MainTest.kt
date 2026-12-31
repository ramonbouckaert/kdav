package io.bouckaert.kdav.fuse

import io.bouckaert.kdav.javaCommand
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What people see who run kdav-fuse: that is a process of its own, whose output and exit code count. */
class MainTest {
    @TempDir
    lateinit var directory: Path

    private val server = TestServer(TestServer.authentication())
    private val folder get() = directory.resolve("mounted")

    @AfterTest
    fun cleanUp() = server.close()

    private fun command(vararg arguments: String) = javaCommand("io.bouckaert.kdav.fuse.MainKt", *arguments)

    private fun start(command: List<String>, input: String = ""): Process =
        ProcessBuilder(command).redirectErrorStream(true).start().apply { outputWriter().use { it.write(input) } }

    private fun assertEnds(status: Int, explanation: String, vararg arguments: String, input: String = "") {
        val process = start(command(*arguments), input)
        val output = process.inputReader().readText()
        assertEquals(status, process.waitFor(), output)
        assertContains(output, explanation)
        assertFalse("\tat " in output, output)
    }

    private fun Process.awaitEnd(): Int {
        assertTrue(waitFor(20, TimeUnit.SECONDS))
        assertFalse(folder.isMounted())
        return exitValue()
    }

    @Test
    fun `it is explained how to use it`() {
        assertEnds(0, "Usage: kdav-fuse", "--help")
        assertEnds(2, "There is no option --nonsense", "--nonsense")
    }

    @Test
    fun `it says why it cannot start`() {
        val url = server.url.toString()
        server.directory.resolve("file").writeText("")
        assertEnds(1, "needs another user name or password", url, "$folder")
        assertEnds(1, "needs another user name or password", "--user", "alice", url, "$folder", input = "wrong\n")
        val password = directory.resolve("password").apply { writeText("secret\nmore") }
        val login = arrayOf("--user", "alice", "--password-file", "$password")
        assertEnds(1, "There is no folder at $url/file", *login, "$url/file", "$folder")
        assertEnds(1, "Cannot mount at $folder", *login, url, "$folder")
        assertEnds(1, "Cannot mount at $directory", *login, "-o", "nonsense", url, "$directory")
        assertEnds(1, "Cannot read the password", "--user", "alice", "--password-file", "$folder", url, "$folder")
        val empty = directory.resolve("empty").apply { writeText("") }
        val emptyLogin = arrayOf("--user", "alice", "--password-file", "$empty")
        assertEnds(1, "needs another user name or password", *emptyLogin, url, "$folder")
        UnusedPort().use { assertEnds(1, "Cannot reach ${it.url}", "${it.url}", "$folder") }
    }

    @Test
    fun `another server than kdav cannot be used`() {
        FakeServer.always("nonsense\n\n").use { assertEnds(1, "Cannot reach ${it.url}: ", "${it.url}", "$folder") }
        FakeServer.always("HTTP/1.1 500 Internal Server Error\nContent-Length: 0\n\n").use {
            assertEnds(1, "The server refuses", "${it.url}", "$folder")
        }
        FakeServer.always(FakeServer.found("/", FakeServer.COLLECTION)).use {
            assertEnds(1, "is not kdav", "${it.url}", "$folder")
            assertEnds(1, "cannot change parts of files", "--vanilla", "${it.url}", "$folder")
        }
        FakeServer.always(FakeServer.found("/")).use {
            assertEnds(1, "There is no folder at", "${it.url}", "$folder")
        }
    }

    @Test
    fun `it shows the files until it is told to stop`() {
        folder.createDirectory()
        server.directory.resolve("a").writeText("hello")
        val process = start(command("-o", "ro", "--user", "alice", "${server.url}", "$folder"), input = "secret\n")
        process.awaitMount(folder)
        assertEquals("hello", folder.resolve("a").readText())
        assertTrue(runCatching { folder.resolve("b").writeText("b") }.isFailure)
        process.toHandle().destroy() // SIGTERM
        assertEquals(128 + 15, process.awaitEnd())
        assertEquals("", process.inputReader().readText())
    }

    /** Starts it in a terminal, and types [answer] when it asks for the password. */
    private fun startInTerminal(answer: String): Process {
        val command = command("--user", "alice", "${server.url}", "$folder").joinToString(" ") { "'$it'" }
        val process = ProcessBuilder("script", "--quiet", "--return", "--command", command, "/dev/null").start()
        val output = StringBuilder()
        while (!output.endsWith("Password for alice: ")) {
            val char = process.inputReader().read()
            check(char >= 0) { output }
            output.append(char.toChar())
        }
        process.outputWriter().run {
            write(answer)
            flush()
        }
        return process
    }

    @Test
    fun `there has to be a password`() {
        val process = startInTerminal("\u0004") // Ctrl+D
        assertContains(process.inputReader().readText(), "There is no password")
        assertEquals(1, process.waitFor())
        assertEnds(1, "There is no password", "--user", "alice", "${server.url}", "$folder")
    }

    @Test
    fun `Java does not have to have a console`() {
        val command = command("--user", "alice", "${server.url}", "$folder")
        val process = start(command.take(1) + "-Djdk.console=java.base" + command.drop(1), input = "wrong\n")
        assertContains(process.inputReader().readText(), "needs another user name or password")
    }

    @Test
    fun `it ends when the folder is unmounted`() {
        folder.createDirectory()
        val process = startInTerminal("secret\n")
        process.awaitMount(folder)
        folder.resolve("a").writeText("hello")
        assertEquals(listOf("a"), server.directory.listDirectoryEntries().map { it.name })
        folder.unmount()
        assertEquals(0, process.awaitEnd())
        assertFalse("secret" in process.inputReader().readText())
    }
}
