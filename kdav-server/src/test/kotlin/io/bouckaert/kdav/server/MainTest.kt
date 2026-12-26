package io.bouckaert.kdav.server

import io.bouckaert.kdav.PasswordHash
import org.junit.jupiter.api.io.TempDir
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What people see who run kdav: that is a process of its own, whose output and exit code count. */
class MainTest {
    @TempDir
    lateinit var directory: Path

    private val served = Files.createTempDirectory(testRoot, "main-")
    private val self = System.getProperty("user.name")
    private val hash = PasswordHash.of("alice", "secret")

    @AfterTest
    fun cleanUp() {
        served.toFile().deleteRecursively()
    }

    private fun kdav(vararg arguments: String) = javaCommand("io.bouckaert.kdav.server.MainKt", *arguments)

    /** Runs [command] with this [input], and returns its exit code and output. */
    private fun run(command: List<String>, input: String = ""): Pair<Int, String> {
        val process = ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start()
        process.outputWriter().use { it.write(input) }
        val output = process.inputReader().readText()
        return process.waitFor() to output
    }

    /** Checks that kdav does not start, and explains why without a stack trace. */
    private fun assertRefuses(explanation: String, command: List<String>, input: String = "") {
        val (code, output) = run(command, input)
        assertEquals(1, code, output)
        assertContains(output, explanation)
        assertFalse("\tat " in output, output)
    }

    private fun config(root: Path, vararg linuxUsers: String): Path {
        val users = linuxUsers.map { LinuxServer.user("$it-user", "secret", it) }
        val file = directory.resolve("config.json")
        file.writeText(
            """{ "root": "$root", "port": 0, "behindHttpsProxy": true, "users": [${users.joinToString()}] }""",
        )
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
        return file
    }

    @Test
    fun `other arguments are not understood`() {
        assertRefuses("Usage:", kdav("password", "alice", "secret"))
        assertRefuses("Usage:", kdav("passwrod", "alice"))
    }

    @Test
    fun `without arguments the configuration is in the current directory`() =
        assertRefuses("Cannot read config.json", kdav())

    @Test
    fun `a password is read from another program`() {
        val (code, output) = run(kdav("password", "alice"), "secret\n")
        assertEquals(0, code, output)
        assertContains(output, "\"SHA-256\": \"${hash.sha256}\"")
        assertContains(output, "\"MD5\": \"${hash.md5}\"")
        assertRefuses("The password is empty", kdav("password", "alice"), "\n")
    }

    /** Runs the command for a password in a terminal, and types [answers] when it asks. */
    private fun type(vararg answers: String): Pair<Int, String> {
        val command = kdav("password", "alice").joinToString(" ") { "'$it'" }
        val process = ProcessBuilder("script", "--quiet", "--return", "--command", command, "/dev/null").start()
        val output = StringBuilder()
        val reader = process.inputReader()
        val writer = process.outputWriter()
        for (answer in answers) {
            val start = output.length
            while (": " !in output.substring(start)) {
                val char = reader.read()
                check(char >= 0) { output }
                output.append(char.toChar())
            }
            writer.write("$answer\n")
            writer.flush()
        }
        output.append(reader.readText())
        return process.waitFor() to output.toString()
    }

    @Test
    fun `a password is asked for twice in a terminal, and not shown`() {
        val (code, output) = type("secret", "secret")
        assertEquals(0, code, output)
        assertContains(output, "Password for alice: ")
        assertContains(output, hash.sha256)
        assertFalse("secret" in output, output)
        val (failure, explanation) = type("secret", "other")
        assertEquals(1, failure)
        assertContains(explanation, "The passwords are different")
    }

    @Test
    fun `only ZFS can be served`() = assertRefuses("not ZFS", kdav("${config(Path.of("/proc"))}"))

    @Test
    fun `every Linux user must be able to open the root`() {
        val root = served.resolve("private").createDirectory().resolve("root").createDirectory()
        served.resolve("private").toFile().setExecutable(false, false)
        served.resolve("private").toFile().setExecutable(true, true)
        val asRoot = listOf("unshare", "--user", "--map-root-user", "--map-auto", "--setgroups", "allow", "--")
        assertRefuses("daemon-user cannot open", asRoot + kdav("${config(root, "root", "daemon")}"))
    }

    @Test
    fun `kdav must be able to act as every Linux user`() {
        assertRefuses("must be run by root", kdav("${config(served, "daemon")}"))
        // Here it is root, but there are no other users.
        val asRoot = listOf("unshare", "--user", "--map-root-user", "--")
        assertRefuses("cannot act as the Linux user of daemon-user", asRoot + kdav("${config(served, "daemon")}"))
    }

    /** Starts the server, which picks a free port and logs it, and runs [test] with its URL. */
    private fun serve(config: Path, test: (URI) -> Unit) {
        val log = directory.resolve("log")
        val process = ProcessBuilder(kdav("$config")).redirectErrorStream(true).redirectOutput(log.toFile()).start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            val address = Regex("""http://127\.0\.0\.1:\d+\b(?=\s)""")
            while (address.find(log.readText()) == null) {
                check(process.isAlive && System.nanoTime() < deadline) { log.readText() }
                Thread.sleep(50)
            }
            test(URI(address.find(log.readText())!!.value + "/a"))
        } finally {
            process.destroy()
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `without users everybody on this computer can use it`() {
        served.resolve("a").writeText("x")
        serve(config(served)) { url -> assertEquals("x", url.toURL().readText()) }
    }

    @Test
    fun `whoever runs kdav can be one of its users without root`() {
        served.resolve("a").writeText("x")
        serve(config(served, self)) { url ->
            val connection = url.toURL().openConnection() as HttpURLConnection
            assertEquals(401, connection.responseCode)
        }
    }
}
