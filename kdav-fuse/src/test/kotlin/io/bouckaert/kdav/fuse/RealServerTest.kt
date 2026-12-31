package io.bouckaert.kdav.fuse

import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.javaCommand
import io.bouckaert.kdav.testRoot
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * kdav-server and kdav-fuse as people run them. Each is a process of its own, with a configuration and a password, and
 * programs use the files. All that the two send goes over a [Wire], so the tests see how it is compressed.
 */
class RealServerTest {
    @TempDir
    lateinit var directory: Path

    private val served = Files.createTempDirectory(testRoot, "real-")
    private val folder get() = directory.resolve("mounted")

    /** The same as in [served], but only on this computer. */
    private val local get() = directory.resolve("local")
    private val processes = mutableListOf<Process>()
    private val range = Regex("""(\S+) (\d+)-(\d+)/""")

    @AfterTest
    fun cleanUp() {
        // The last one that was started uses the one before.
        for (process in processes.reversed()) {
            process.toHandle().destroy()
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))
        }
        served.toFile().deleteRecursively()
    }

    /** Starts a program, which finds something else in place of libzstd if it should not have [zstd]. */
    private fun start(command: List<String>, zstd: Boolean, log: Path): Process {
        val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile())
        if (!zstd) {
            val instead = Files.createDirectories(directory.resolve("instead"))
            instead.resolve("libzstd.so.1").writeText("")
            builder.environment()["LD_LIBRARY_PATH"] = "$instead"
            // The program of ZFS needs the real one, whoever starts it.
            val zfs = instead.resolve("zfs")
            zfs.writeText("#!/bin/sh\nPATH=${'$'}{PATH#*:}\nunset LD_LIBRARY_PATH\nexec zfs \"${'$'}@\"\n")
            zfs.toFile().setExecutable(true)
            builder.environment()["PATH"] = "$instead:${System.getenv("PATH")}"
        }
        return builder.start().also { processes += it }
    }

    /** Starts the server, which picks a free port and logs it. */
    private fun startServer(zstd: Boolean): Int {
        val hash = PasswordHash.of("alice", "secret")
        val config = directory.resolve("config.json")
        config.writeText(
            """{ "root": "$served", "port": 0, "behindHttpsProxy": true, "users": [{
                "name": "alice", "linuxUser": "${System.getProperty("user.name")}",
                "password": { "SHA-256": "${hash.sha256}", "MD5": "${hash.md5}" },
                "authentication": ["digest", "basic"]
            }] }""",
        )
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-------"))
        val log = directory.resolve("server.log")
        val process = start(javaCommand("io.bouckaert.kdav.server.MainKt", "$config"), zstd, log)
        val address = Regex("""http://127\.0\.0\.1:(\d+)\s""")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (true) {
            address.find(log.readText())?.let { return it.groupValues[1].toInt() }
            check(process.isAlive && System.nanoTime() < deadline) { log.readText() }
            Thread.sleep(50)
        }
    }

    private fun mount(wire: Wire, zstd: Boolean, vararg options: String) {
        val password = directory.resolve("password").apply { writeText("secret\n") }
        folder.createDirectory()
        val arguments = arrayOf(*options, "--user", "alice", "--password-file", "$password", "${wire.url}", "$folder")
        val log = directory.resolve("fuse.log")
        val process = start(javaCommand("io.bouckaert.kdav.fuse.MainKt", *arguments), zstd, log)
        while (!folder.isMounted()) {
            check(process.isAlive) { log.readText() }
            Thread.sleep(20)
        }
    }

    /** Makes the same files on the server and here. */
    private fun makeFiles() {
        local.createDirectory()
        val text = (1..200_000).joinToString("\n") { "line $it" }
        val pictures = Random(1).nextBytes(3 shl 20)
        for (root in listOf(served, local)) {
            root.resolve("text").writeText(text)
            root.resolve("picture").writeBytes(pictures)
            root.resolve("empty").writeText("")
            root.resolve("many").createDirectory()
            repeat(100) { root.resolve("many/file $it").writeText("$it") }
        }
    }

    /**
     * Uses the files in all ways that programs do, and makes sure that a disk would have done the same. Everything is
     * read back from the server, and what the server itself has is compared too, except for what [diff] ignores. No
     * [dates] are set, and nothing is made executable, if the client cannot do that.
     */
    private fun useFiles(diff: String = "diff -r", dates: Boolean = true) {
        val script = """
            cat text empty picture | sha256sum; tail -c 5000 text | sha256sum; ls many | sha256sum
            cp text copy; cp picture copied; mkdir new; cp -r many/'file 1' many/'file 2' new
            truncate -s 1500001 copy; printf 'at the end' >> copy
            printf 'in the middle' | dd of=copy bs=1 seek=700000 conv=notrunc status=none
            head -c 100000 text | dd of=copied bs=100000 seek=1 conv=notrunc status=none
            truncate -s 2M copied; truncate -s 3M copied; cp empty nothing
            mv new/'file 2' new/moved; rm new/'file 1'; cp copy text; ln -s copy link; cat link | sha256sum; rm link
            ${if (dates) DATES else "cp text nothing; mv nothing text"}
            touch nothing; sha256sum copy copied text new/moved nothing; stat -c '%s %n' copy copied text
        """
        assertEquals(local.shell(script), folder.shell(script))
        for (root in listOf(folder, served)) assertEquals("", directory.shell("$diff '$local' '$root'"), "$root")
    }

    /** Does all that with these two, and returns what they have sent. */
    private fun exchanges(server: Boolean, client: Boolean, hides: Boolean = false): List<Wire.Exchange> {
        makeFiles()
        return Wire(startServer(zstd = server), hides).use { wire ->
            mount(wire, zstd = client)
            useFiles()
            wire.exchanges().filter { it.answer.start != "HTTP/1.1 401 Unauthorized" }
        }
    }

    private fun assertCompressed(coding: Coding, server: Boolean, client: Boolean) {
        val exchanges = exchanges(server, client)
        val byMethod = exchanges.groupBy { it.request.start.substringBefore(' ') }

        val reads = byMethod.getValue("GET")
        assertTrue(reads.all { it.request["Range"]!!.startsWith("kdav-${coding.label}=") })
        val parts = reads.filter { it.answer.start == "HTTP/1.1 206 Partial Content" }
        val text = parts.filter { " /text " in it.request.start }
        assertTrue(text.sumOf { it.answer.body.size } in 1..<2_000_000, "It was read three times")
        for (part in parts) {
            // A part that is very small is sent as it is.
            val (unit, first, last) = range.find(part.answer["Content-Range"]!!)!!.destructured
            val size = last.toLong() - first.toLong() + 1
            assertEquals(if (size < 1024) "bytes" else coding.rangeUnit, unit)
        }

        val writes = byMethod.getValue("PATCH")
        val (small, large) = writes.partition { it.request["Content-Encoding"] == null }
        assertTrue(large.isNotEmpty() && large.all { it.request["Content-Encoding"] == coding.label })
        assertTrue(small.any { it.request.body.size > 500_000 }, "What is random does not become smaller")
        // Making a file shorter sends the start of it back.
        val shortened = byMethod.getValue("PUT").filter { it.request.body.isNotEmpty() }
        assertEquals(listOf(coding.label, coding.label), shortened.map { it.request["Content-Encoding"] })

        val list = byMethod.getValue("PROPFIND")
            .find { it.request.start.startsWith("PROPFIND /many/ ") && it.request["Depth"] == "1" }
        assertEquals(coding.label, assertNotNull(list).answer["Content-Encoding"])
        assertTrue(list.answer.body.size < 4_000, "${list.answer.body.size}")
    }

    @Test
    fun `zstd is used if both have it`() = assertCompressed(Coding.Zstd, server = true, client = true)

    @Test
    fun `gzip is used if only the server has zstd`() = assertCompressed(Coding.Gzip, server = true, client = false)

    @Test
    fun `gzip is used if only the client has zstd`() = assertCompressed(Coding.Gzip, server = false, client = true)

    /** Starts to send a file with zstd, and returns the status when the server waits for the rest, or refuses it. */
    private fun Socket.startUpload(path: String): String {
        val login = Base64.getEncoder().encodeToString("alice:secret".toByteArray())
        val lines = listOf(
            "PUT $path HTTP/1.1", "Host: localhost", "Authorization: Basic $login", "Content-Encoding: zstd",
            "Content-Length: 100", "Expect: 100-continue",
        )
        getOutputStream().write(lines.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())
        return getInputStream().bufferedReader().readLine().split(' ')[1]
    }

    /**
     * The server reads only so many requests with zstd at the same time, because they can need much memory. While
     * others use all of them, programs must not notice anything.
     */
    @Test
    fun `what is written is not compressed while too many others use zstd`() {
        makeFiles()
        val port = startServer(zstd = true)
        val others = mutableListOf<Socket>()
        try {
            do {
                assertTrue(others.size < 100, "There must be a limit")
                others += Socket(InetAddress.getLoopbackAddress(), port).apply { soTimeout = 10_000 }
                val status = others.last().startUpload("/many/other")
            } while (status == "100")
            Wire(port).use { wire ->
                mount(wire, zstd = true)
                useFiles(diff = "diff -r -x '.kdav-upload-*'") // the others are still sending theirs
                val writes = wire.exchanges().filter { it.request.body.isNotEmpty() && it.request["Range"] == null }
                    .filter { it.request.start.startsWith("PATCH ") || it.request.start.startsWith("PUT ") }
                val (refused, done) = writes.partition { it.request["Content-Encoding"] != null }
                assertTrue(refused.isNotEmpty() && refused.all { it.answer.start.startsWith("HTTP/1.1 415 ") })
                assertTrue(done.sumOf { it.request.body.size } > 5_000_000)
            }
        } finally {
            others.forEach { it.close() }
        }
    }

    /** Old versions of both have to work with new ones of the other. */
    @Test
    fun `nothing is compressed if the other one does not say that it can do that`() {
        val exchanges = exchanges(server = true, client = true, hides = true)
        for (exchange in exchanges) {
            for (message in listOf(exchange.request, exchange.answer)) {
                assertNull(message["Content-Encoding"], message.start)
                message["Range"]?.let { assertContains(it, "bytes=") }
                message["Content-Range"]?.let { assertContains(it, "bytes ") }
            }
        }
        assertTrue(exchanges.any { it.request.start.startsWith("PATCH ") })
    }

    /** All that is sent has to be in an RFC, or in [the PATCH of SabreDAV](https://sabre.io/dav/http-patch/). */
    @Test
    fun `a vanilla client works with kdav, and sends nothing that only kdav understands`() {
        makeFiles()
        val exchanges = Wire(startServer(zstd = true)).use { wire ->
            mount(wire, zstd = true, "--vanilla")
            useFiles(dates = false)
            wire.exchanges()
        }
        val requests = exchanges.map { it.request }
        assertEquals(emptySet(), requests.flatMap { it.names }.toSet() - HEADERS)
        assertEquals(emptySet(), requests.map { it.start.substringBefore(' ') }.toSet() - METHODS)
        for (request in requests) {
            request["Range"]?.let { assertContains(it, "bytes=") }
            if (request["Content-Type"] != "application/xml") continue
            val body = request.body.decodeToString()
            for ((namespace) in Regex("""xmlns[^=]*="([^"]*)"""").findAll(body).map { it.destructured }) {
                assertEquals("DAV:", namespace, body)
            }
        }
        assertTrue(requests.any { it["Content-Encoding"] == "zstd" }, "That is in RFC 9110")
        assertTrue(exchanges.any { it.answer["Content-Encoding"] == "zstd" })
    }

    private companion object {
        /** For a client that can set dates and make files executable. */
        const val DATES = """
            chmod +x copy; test -x copy && echo executable
            touch -d @1600000000.123456789 text; cp -p text dated; cp -p text nothing; mv nothing text
            stat -c '%y %n' text dated
        """

        /** RFC 9110, 9112, 7540 (which Java offers with every request), 7240, 4918 and 4437, and one of SabreDAV. */
        val HEADERS = setOf(
            "host", "connection", "content-length", "transfer-encoding", "upgrade", "http2-settings", "user-agent",
            "authorization", "accept-encoding", "content-type", "content-encoding", "range", "if-match",
            "if-none-match", "if-unmodified-since", "expect", "cache-control", "prefer", "depth", "destination",
            "overwrite", "if", "apply-to-redirect-ref", "x-update-range",
        )
        val METHODS = setOf(
            "OPTIONS", "GET", "PUT", "DELETE", "PATCH", "PROPFIND", "MKCOL", "MOVE", "MKREDIRECTREF",
        )
    }
}
