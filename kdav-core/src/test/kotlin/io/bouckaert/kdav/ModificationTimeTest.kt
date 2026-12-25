package io.bouckaert.kdav

import io.ktor.client.statement.HttpResponse
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
import kotlin.test.Test
import kotlin.test.assertTrue

class ModificationTimeTest {
    private fun date(response: HttpResponse, header: String) =
        Instant.from(RFC_1123_DATE_TIME.parse(response.headers[header]!!))

    /** RFC 9110 section 8.8.2.1. */
    @Test
    fun `no answer says that a file was changed in the future`() = webDavTest {
        send("PUT", "/a", "x")
        val future = Instant.now().plus(Duration.ofHours(1))
        Files.setLastModifiedTime(directory.resolve("a"), FileTime.from(future))
        for (method in listOf("GET", "HEAD")) {
            val response = send(method, "/a")
            assertTrue(date(response, "Last-Modified") <= date(response, "Date"), method)
        }
    }
}
