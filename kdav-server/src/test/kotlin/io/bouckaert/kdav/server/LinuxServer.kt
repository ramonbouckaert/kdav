package io.bouckaert.kdav.server

import io.bouckaert.kdav.PasswordHash
import java.net.ConnectException
import java.net.ServerSocket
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
    private val port = ServerSocket(0).use { it.localPort }
    val url = "http://127.0.0.1:$port/"
    private val client = HttpClient.newHttpClient()
    private val process: Process

    init {
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxrwxrwx"))
        val config = work.resolve("config.json")
        config.writeText(
            """{ "root": "$directory", "port": $port, "behindHttpsProxy": true, "users": [${users.joinToString()}] }""",
        )
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-------"))
        process = asRoot(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "--enable-native-access=ALL-UNNAMED",
            "-cp", System.getProperty("java.class.path"),
            "io.bouckaert.kdav.server.MainKt", config.toString(),
        ).redirectErrorStream(true).redirectOutput(log.toFile()).start()
        try {
            awaitStart()
        } catch (e: IllegalStateException) {
            close()
            throw e
        }
    }

    /** Prepares a command that the server's root user runs. */
    private fun asRoot(vararg command: String) =
        ProcessBuilder("unshare", "--user", "--map-root-user", "--map-auto", "--setgroups", "allow", "--", *command)

    /** Changes the permissions of something that another Linux user created. */
    fun chmod(permissions: String, path: String) {
        val process = asRoot("chmod", permissions, directory.resolve(path).toString()).inheritIO().start()
        check(process.waitFor() == 0) { "chmod $permissions $path failed" }
    }

    private fun awaitStart() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (true) {
            try {
                client.send(HttpRequest.newBuilder(URI(url)).build(), BodyHandlers.discarding())
                return
            } catch (e: ConnectException) {
                check(process.isAlive && System.nanoTime() < deadline) {
                    "The server did not start. This test needs user namespaces, and a range of users for the " +
                        "current one in /etc/subuid and /etc/subgid:\n${log.readText()}"
                }
                Thread.sleep(50)
            }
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
        val credentials = Base64.getEncoder().encodeToString("$user:$password".toByteArray())
        val request = HttpRequest.newBuilder(URI(url).resolve(path))
            .method(method, BodyPublishers.ofString(body))
            .header("Authorization", "Basic $credentials")
        for ((name, value) in headers) request.header(name, value)
        return client.send(request.build(), BodyHandlers.ofString())
    }

    /** Anything that other Linux users put in directories of their own must be deleted first. */
    override fun close() {
        process.destroy()
        process.waitFor()
        work.toFile().deleteRecursively()
        check(directory.toFile().deleteRecursively()) { "Could not delete everything in $directory" }
    }

    companion object {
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
