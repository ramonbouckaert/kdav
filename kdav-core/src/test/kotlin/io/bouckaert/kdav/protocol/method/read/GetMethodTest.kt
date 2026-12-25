package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals

class GetMethodTest {
    @Test
    fun `HEAD says whether a collection exists`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/", "/c", "/c/")) {
            val response = send("HEAD", path)
            assertEquals(200, response.status.value, path)
            assertEquals("", response.bodyAsText(), path)
        }
        assertEquals(404, status("HEAD", "/missing/"))
        assertEquals(412, status("HEAD", "/c/", "If-Match" to "\"other\""))
        assertEquals(304, status("HEAD", "/c/", "If-None-Match" to "*"))
        Files.setPosixFilePermissions(directory.resolve("c"), PosixFilePermissions.fromString("-wx------"))
        assertEquals(403, status("HEAD", "/c/"))
    }
}
