package io.bouckaert.kdav.server

import io.bouckaert.kdav.PasswordHash
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Where storage tests run. It must be on ZFS. */
internal val testRoot: Path = Path.of(System.getenv("KDAV_TEST_ROOT") ?: "/kdavtest")

/**
 * The real server, run by root as far as it can tell. It is in a user namespace, where an ordinary user can act
 * as root and as the other Linux users. They have different numbers outside it.
 */
internal class LinuxServer(vararg users: String) : AutoCloseable {
    /** What is served. Every Linux user can add to it. */
    val directory: Path = Files.createTempDirectory(testRoot, "linux-")
    private val work = Files.createTempDirectory("kdav-")
    private val log = work.resolve("log")
    private val client = HttpClient.newHttpClient()
    private val process: Process
    val url: String

    init {
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxrwxrwx"))
        val config = work.resolve("config.json")
        config.writeText(
            """{ "root": "$directory", "port": 0, "behindHttpsProxy": true, "users": [${users.joinToString()}] }""",
        )
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-------"))
        process = java("io.bouckaert.kdav.server.MainKt", config).redirectOutput(log.toFile()).start()
        url = try {
            awaitStart()
        } catch (e: IllegalStateException) {
            close()
            throw e
        }
    }

    /** Prepares a command that the server's root user runs. */
    private fun asRoot(vararg command: String) =
        ProcessBuilder("unshare", "--user", "--map-root-user", "--map-auto", "--setgroups", "allow", "--", *command)

    /** Prepares a program that root runs with only the powers that README.md recommends for the server. */
    private fun java(main: String, argument: Path) = asRoot(
        "setpriv", "--bounding-set=-all,+setuid,+setgid,+dac_read_search", "--inh-caps=-all", "--no-new-privs", "--",
        *javaCommand(main, argument.toString()).toTypedArray(),
    ).redirectErrorStream(true)

    /** Runs a command in the [directory] with all of root's powers. */
    fun runAsRoot(vararg command: String) {
        val process = asRoot(*command).directory(directory.toFile()).inheritIO().start()
        check(process.waitFor() == 0) { "${command.joinToString(" ")} failed" }
    }

    /** Changes the permissions of something that another Linux user created. */
    fun chmod(permissions: String, path: String) = runAsRoot("chmod", permissions, path)

    /** Runs [HousekeepingAhead]. */
    fun keepHouseAhead() {
        run(HousekeepingAhead::class.java.name)
    }

    /** Runs [UnknownUsers], and returns what it prints. */
    fun tryUnknownUsers(): String = run(UnknownUsers::class.java.name)

    private fun run(main: String): String {
        val process = java(main, directory).start()
        val output = process.inputReader().readText()
        check(process.waitFor() == 0) { output }
        return output
    }

    /**
     * Returns the server's URL. The server picks a free port and logs it, because one that was picked here could be
     * taken by another test before the server uses it.
     */
    private fun awaitStart(): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (true) {
            address.find(log.readText())?.let { return "${it.value}/" }
            check(process.isAlive && System.nanoTime() < deadline) {
                "The server did not start. This test needs user namespaces, and a range of users for the " +
                    "current one in /etc/subuid and /etc/subgid:\n${log.readText()}"
            }
            Thread.sleep(50)
        }
    }

    fun send(
        method: String,
        path: String,
        user: String,
        password: String,
        vararg headers: Pair<String, String>,
        body: String = "",
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI(url).resolve(path))
            .method(method, BodyPublishers.ofString(body))
            .header("Authorization", authorization(user, password))
        for ((name, value) in headers) request.header(name, value)
        return client.send(request.build(), BodyHandlers.ofString())
    }

    /** Watches a directory, and runs [test] with the lines of the answer when that has begun. */
    fun watch(path: String, user: String, password: String, test: (lines: Sequence<String>) -> Unit) {
        val request = HttpRequest.newBuilder(URI(url).resolve("$path?action=watch"))
            .header("Authorization", authorization(user, password))
        val response = client.send(request.build(), BodyHandlers.ofInputStream())
        response.body().use { body ->
            check(response.statusCode() == 200) { "GET $path?action=watch got ${response.statusCode()}" }
            test(body.bufferedReader().lineSequence())
        }
    }

    private fun authorization(user: String, password: String) =
        "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())

    /** Uploads two bytes, and runs [halfway] when the first is on its way. Returns the status. */
    fun upload(path: String, user: String, password: String, halfway: () -> Unit): Int {
        val address = URI(url)
        return Socket(address.host, address.port).use { socket ->
            val headers = "Host: ${address.authority}\r\nAuthorization: ${authorization(user, password)}\r\n"
            socket.outputStream.write("PUT $path HTTP/1.1\r\n${headers}Content-Length: 2\r\n\r\nx".toByteArray())
            halfway()
            socket.outputStream.write("x".toByteArray())
            socket.inputStream.bufferedReader().readLine().split(' ')[1].toInt()
        }
    }

    /** Anything that other Linux users put in directories of their own must be deleted first. */
    override fun close() {
        process.destroy()
        process.waitFor()
        work.toFile().deleteRecursively()
        check(directory.toFile().deleteRecursively()) { "Could not delete everything in $directory" }
    }

    companion object {
        private val address = Regex("""http://127\.0\.0\.1:\d+\b(?=\s)""")

        /** An entry for `users` in `config.json`. */
        fun user(name: String, password: String, linuxUser: String, more: String = ""): String {
            val hash = PasswordHash.of(name, password)
            return """{
                "name": "$name", "linuxUser": "$linuxUser", "authentication": ["digest", "basic"],
                "password": { "SHA-256": "${hash.sha256}", "MD5": "${hash.md5}" } $more
            }"""
        }
    }
}
