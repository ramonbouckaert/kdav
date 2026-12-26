package io.bouckaert.kdav.protocol

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.webDav
import io.bouckaert.kdav.webDavTest
import io.bouckaert.kdav.withTestDirectory
import io.ktor.client.request.get
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.response.header
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import java.io.IOException
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/** The date, which every answer has. */
class ServingTest {
    @Test
    fun `every answer has the date`() = webDavTest {
        val etag = send("PUT", "/a", "x").headers["ETag"]!!
        val answers = listOf(
            200 to send("GET", "/a"), 201 to send("MKCOL", "/b"), 204 to send("DELETE", "/b"),
            207 to send("PROPFIND", "/"), 304 to send("GET", "/a") { headers["If-None-Match"] = etag },
            404 to send("GET", "/none"), 405 to send("PUT", "/"), 501 to send("CHECKOUT", "/"),
        )
        for ((status, response) in answers) {
            assertEquals(status, response.status.value)
            val date = ZonedDateTime.parse(response.headers["Date"]!!, DateTimeFormatter.RFC_1123_DATE_TIME)
            assertTrue(Duration.between(date, ZonedDateTime.now()).abs() < Duration.ofMinutes(1), "$status: $date")
        }
    }

    @Test
    fun `the date is that of the answer, not of the request`() {
        val delay = 1.seconds
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun find(path: ResourcePath) = store.find(path).also { delay(delay) }
            }
        }
        webDavTest(wrap = wrap) {
            val start = ZonedDateTime.now()
            val answer = send("PROPFIND", "/")
            val date = ZonedDateTime.parse(answer.headers["Date"]!!, DateTimeFormatter.RFC_1123_DATE_TIME)
            assertTrue(!date.isBefore(start.truncatedTo(ChronoUnit.SECONDS).plus(delay.toJavaDuration())), "$date")
        }
    }

    @Test
    fun `the application may set the date itself`() = withTestDirectory { directory ->
        testApplication {
            install(createApplicationPlugin("Dates") { onCall { it.response.header("Date", "set already") } })
            routing { webDav(testStore(directory)) }
            assertEquals(listOf("set already"), client.get("/").headers.getAll("Date"))
        }
    }

    @Test
    fun `requests are answered even if old files cannot be removed`() {
        var attempts = 0
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun removeExpired() {
                    attempts++
                    throw IOException("broken")
                }
            }
        }
        webDavTest(wrap = wrap) {
            assertEquals(201, send("PUT", "/a", "x").status.value)
            assertEquals(1, attempts) // the next is in an hour
        }
    }
}
