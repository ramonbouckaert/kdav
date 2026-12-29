package io.bouckaert.kdav.server

import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.javaCommand
import io.bouckaert.kdav.testRoot
import org.junit.jupiter.api.io.TempDir
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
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

    private fun config(root: Path, vararg linuxUsers: String, port: Int = 0): Path {
        val users = linuxUsers.map { LinuxServer.user("$it-user", "secret", it) }
        val file = directory.resolve("config.json")
        file.writeText(
            """{ "root": "$root", "port": $port, "behindHttpsProxy": true, "users": [${users.joinToString()}] }""",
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
        for (input in listOf("\n", "")) assertRefuses("The password is empty", kdav("password", "alice"), input)
        // Java can also have no console at all, instead of one that is not a terminal.
        val command = kdav("password", "alice")
        assertEquals(code to output, run(command.take(1) + "-Djdk.console=java.base" + command.drop(1), "secret\n"))
    }

    /** Runs the command for a password in a terminal, and types [answers] when it asks, each with a line break. */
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
        // Ctrl+D ends the input.
        for (answers in listOf(listOf("\u0004"), listOf("secret", "\u0004"))) {
            val (status, message) = type(*answers.toTypedArray())
            assertEquals(1, status)
            assertContains(message, "The password is empty")
            assertFalse("\tat " in message, message)
        }
    }

    @Test
    fun `only ZFS can be served`() = assertRefuses("not ZFS", kdav("${config(Path.of("/proc"))}"))

    /** That is how many containers start programs. Java would then know only the names of files that are ASCII. */
    @Test
    fun `the locale has to be one for UTF-8`() {
        val command = kdav("${config(served)}")
        assertRefuses("LC_ALL=C.UTF-8", listOf("env", "LC_ALL=C") + command)
        assertRefuses("LC_ALL=C.UTF-8", listOf("env", "-u", "LC_ALL", "-u", "LC_CTYPE", "-u", "LANG") + command)
    }

    @Test
    fun `a port that another program uses cannot be used`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use {
            assertRefuses("Cannot listen on port ${it.localPort}", kdav("${config(served, port = it.localPort)}"))
        }
    }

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

    /**
     * Starts the server, which picks a free port and logs it, and runs [test] with its URL. The command can have
     * something [before] it that starts it.
     */
    private fun serve(
        config: Path,
        prepare: ProcessBuilder.() -> Unit = {},
        before: List<String> = emptyList(),
        test: (URI) -> Unit,
    ) {
        val log = directory.resolve("log")
        val process = ProcessBuilder(before + kdav("$config")).redirectErrorStream(true).redirectOutput(log.toFile())
            .apply(prepare).start()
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

    /** Java's functions for lines fail if a name is not UTF-8, and Linux has all mounts in one file. */
    @Test
    fun `it does not matter what is mounted elsewhere`() {
        served.resolve("a").writeText("x")
        val point = "$directory/caf$(printf '\\351')"
        val mount = "mkdir \"$point\" && mount -t tmpfs none \"$point\" && exec \"$@\""
        val inNamespace = listOf("unshare", "--user", "--map-root-user", "--mount", "sh", "-c", mount, "sh")
        serve(config(served), before = inNamespace) { url -> assertEquals("x", url.toURL().readText()) }
    }

    @Test
    fun `whoever runs kdav can be one of its users without root`() {
        served.resolve("a").writeText("x")
        serve(config(served, self)) { url ->
            val connection = url.toURL().openConnection() as HttpURLConnection
            assertEquals(401, connection.responseCode)
        }
    }

    @Test
    fun `the log says who has failed to log in through a proxy`() {
        serve(config(served, self)) { url ->
            fun fail(vararg forwarded: String) {
                val request = HttpRequest.newBuilder(url).header("Authorization", "Basic eDp5")
                forwarded.forEach { request.header("X-Forwarded-For", it) }
                HttpClient.newHttpClient().use { client ->
                    assertEquals(401, client.send(request.build(), BodyHandlers.discarding()).statusCode())
                }
            }
            fail("198.51.100.1, 203.0.113.9") // the client can send the first itself
            fail("198.51.100.1", "2001:db8::9")
            fail("nobody")
            fail()
            val addresses = directory.resolve("log").readText().lines()
                .filter { "Failed login" in it }.map { it.substringAfter("from ") }
            assertEquals(listOf("203.0.113.9", "2001:db8::9", "127.0.0.1", "127.0.0.1"), addresses)
        }
    }

    /** Sends a request with a [body], and returns the status and the answer. */
    private fun send(method: String, url: URI, body: String): Pair<Int, String> {
        val request = HttpRequest.newBuilder(url).method(method, BodyPublishers.ofString(body)).build()
        return HttpClient.newHttpClient().use { client ->
            client.send(request, BodyHandlers.ofString()).run { statusCode() to body() }
        }
    }

    /** Puts a program in place of `zfs` that does this. */
    private fun ProcessBuilder.replaceZfs(script: String) {
        val programs = directory.resolve("bin").createDirectory()
        programs.resolve("zfs").apply { writeText("#!/bin/sh\n$script\n") }.toFile().setExecutable(true)
        environment()["PATH"] = "$programs:${System.getenv("PATH")}"
    }

    private fun canSync(url: URI): Boolean {
        val body = "<propfind xmlns='DAV:'><prop><supported-report-set/></prop></propfind>"
        val (status, answer) = send("PROPFIND", url.resolve("/"), body)
        assertEquals(207, status)
        return "sync-collection" in answer
    }

    @Test
    fun `there is no sync if snapshots cannot be seen`() {
        serve(config(served), prepare = { replaceZfs("exit 0") }) { url ->
            repeat(2) { assertFalse(canSync(url)) }
            val warnings = directory.resolve("log").readText().lines().filter { "No sync on" in it }
            assertContains(warnings.single(), "does not show snapshots")
        }
    }

    @Test
    fun `a snapshot that is still busy after the trial does not prevent sync`() {
        val script = "[ \"$1\" != destroy ] || { echo \"cannot destroy snapshot \$2: dataset is busy\"; exit 1; }"
        serve(config(served), prepare = { replaceZfs(script) }) { url -> assertTrue(canSync(url)) }
    }

    @Test
    fun `most of it works without native access`() {
        val withoutAccess: ProcessBuilder.() -> Unit = {
            command().replaceAll { if ("native-access" in it) "--illegal-native-access=deny" else it }
        }
        serve(config(served), withoutAccess) { url ->
            assertEquals(201, send("PUT", url, "x").first, directory.resolve("log").readText())
            val executable = "<a:executable xmlns:a='http://apache.org/dav/props/'>T</a:executable>"
            val change = "<propertyupdate xmlns='DAV:'><set><prop>$executable</prop></set></propertyupdate>"
            val (status, answer) = send("PROPPATCH", url, change)
            assertEquals(207, status)
            assertContains(answer, "200 OK")
            assertTrue(Files.isExecutable(served.resolve("a")))
            assertEquals("x", url.toURL().readText())
        }
    }
}
