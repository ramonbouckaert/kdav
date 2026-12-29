package io.bouckaert.kdav.server

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.bouckaert.kdav.testRoot
import kotlinx.coroutines.runBlocking
import java.net.Socket
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Which names kdav answers to. A website that leads its own name to this computer must not get at the files. */
class LocalNamesTest {
    private val directory = Files.createTempDirectory(testRoot, "names-")

    @AfterTest
    fun tearDown() {
        directory.toFile().deleteRecursively()
    }

    /** Starts a server, and passes on a function that sends a request without a body and returns the response. */
    private fun test(
        authentication: Authentication? = null,
        isSecure: Boolean = false,
        test: (send: (line: String, host: String?) -> String) -> Unit,
    ) {
        val server = server(ZfsStore(directory), authentication, "127.0.0.1", port = 0, isSecure).start()
        try {
            val port = runBlocking { server.engine.resolvedConnectors().single().port }
            test { line, host ->
                Socket("127.0.0.1", port).use { socket ->
                    val headers = listOfNotNull("$line HTTP/1.1", host?.let { "Host: $it" }, "Connection: close")
                    socket.getOutputStream().write((headers.joinToString("\r\n") + "\r\n\r\n").toByteArray())
                    socket.getInputStream().readBytes().decodeToString()
                }
            }
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
        }
    }

    private fun status(response: String) = response.split(' ')[1].toInt()

    @Test
    fun `without users only names of this computer work`() = test { send ->
        directory.resolve("a").writeText("secret")
        val local = listOf(
            "localhost", "LOCALHOST:8080", "localhost.", "kdav.localhost", "127.0.0.1", "127.0.0.1:80", "[::1]:8080",
            "192.168.1.2",
        )
        for (host in local) assertEquals(200, status(send("GET /a", host)), host)
        assertEquals(400, status(send("GET /a", null)))
        val others = listOf(
            "example.com", "example.com:8080", "localhost.example.com", "notlocalhost", "127.0.0.1.example.com",
            "localhost@example.com", "localhost:80.example.com", "[::1].example.com", "",
        )
        for (host in others) {
            val response = send("GET /a", host)
            assertEquals(421, status(response), host)
            assertContains(response, "answers only at localhost")
            assertFalse("secret" in response, host)
        }
    }

    @Test
    fun `nothing changes with another name`() = test { send ->
        directory.resolve("a").writeText("x")
        for (line in listOf("DELETE /a", "MKCOL /b", "PUT /c", "DELETE http://example.com/a")) {
            assertEquals(421, status(send(line, "example.com")), line)
        }
        // The URL counts, and not the header.
        assertEquals(421, status(send("DELETE http://example.com/a", "localhost")))
        assertEquals(listOf(true, false, false), listOf("a", "b", "c").map { directory.resolve(it).exists() })
    }

    @Test
    fun `any name works behind a proxy or if people have to log in`() {
        test(isSecure = true) { send -> assertEquals(200, status(send("GET /", "example.com"))) }
        val account = Account(User("alice"), PasswordHash.of("alice", "secret"))
        test(Authentication(listOf(account))) { send -> assertEquals(401, status(send("GET /", "example.com"))) }
    }
}
