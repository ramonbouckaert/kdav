package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readLine
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.moveTo
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The events that tell the page for a collection to load its list again. */
class WatchTest {
    private class Events(private val body: ByteReadChannel) {
        /** Waits for the next event. Returns whether there was one before the end. */
        suspend fun next(): Boolean = withTimeout(10.seconds) {
            var line = body.readLine()
            while (line != null && (line.isEmpty() || line.startsWith(":"))) line = body.readLine()
            if (line != null) assertEquals("data: changed", line)
            line != null
        }

        /** Whether there is an event soon. If not, nothing can be read after this. */
        suspend fun isAnySoon(): Boolean = withTimeoutOrNull(2.seconds) { next() } == true
    }

    /** Runs [test] when the server has begun to watch. */
    private suspend fun WebDavTestScope.watch(path: String, test: suspend Events.() -> Unit) =
        client.prepareGet("$path?action=watch").execute { response ->
            assertEquals(200, response.status.value)
            assertEquals("text/event-stream", response.headers["Content-Type"]!!.substringBefore(';'))
            assertEquals("no-store", response.headers["Cache-Control"])
            val body = response.bodyAsChannel()
            assertEquals(":", body.readLine())
            Events(body).test()
        }

    @Test
    fun `there is an event for every kind of change to a member`() = webDavTest {
        val file = directory.resolve("a")
        val patch = "<propertyupdate xmlns='DAV:'><set><prop><x xmlns='urn:x'>1</x></prop></set></propertyupdate>"
        watch("/") {
            val changes = listOf<Pair<String, suspend () -> Unit>>(
                "PUT" to { assertEquals(201, status("PUT", "/a", body = "x")) },
                "PUT again" to { assertEquals(204, status("PUT", "/a", body = "xy")) },
                "PROPPATCH" to { proppatch("/a", patch) },
                "MKCOL" to { assertEquals(201, status("MKCOL", "/c")) },
                "another program writes" to { file.writeText("other") },
                "another program renames" to { file.moveTo(directory.resolve("b")) },
                "another program deletes" to { directory.resolve("b").deleteExisting() },
                "DELETE" to { assertEquals(204, status("DELETE", "/c")) },
            )
            for ((name, change) in changes) {
                change()
                assertTrue(next(), name)
                delay(1500.milliseconds) // one change can be several events, and those must not count for the next
            }
        }
    }

    @Test
    fun `there is no event for reading, or for what is hidden or further down`() = webDavTest {
        val inside = directory.resolve("c").createDirectory()
        directory.resolve("a").writeText("x")
        watch("/") {
            assertEquals(200, status("GET", "/"))
            assertEquals("x", text("/a"))
            propfind("/", "1")
            directory.resolve(".kdav-upload-1").writeText("x")
            inside.resolve("b").writeText("x")
            assertFalse(isAnySoon())
        }
    }

    @Test
    fun `many changes at once are only a few events`() = webDavTest {
        watch("/") {
            repeat(200) { directory.resolve("$it").writeText("x") }
            var count = 0
            assertTrue(next())
            do count++ while (isAnySoon())
            assertTrue(count <= 4, "$count events")
        }
    }

    @Test
    fun `the events end when the collection is deleted`() = webDavTest {
        directory.resolve("c").createDirectory()
        watch("/c/") {
            assertEquals(204, status("DELETE", "/c/"))
            assertFalse(next())
        }
        assertEquals(404, status("GET", "/c/?action=watch"))
    }

    @Test
    fun `the events end when another collection takes the place`() = webDavTest {
        val old = directory.resolve("c").createDirectory()
        watch("/c/") {
            val moved = old.moveTo(directory.resolve("d"))
            old.createDirectory()
            moved.resolve("a").writeText("x") // it is noticed when something happens, or after a while
            assertFalse(next())
        }
    }

    @Test
    fun `several can watch the same collection, and one can stop`() = webDavTest {
        watch("/") {
            coroutineScope { launch { watch("/") { directory.resolve("a").writeText("x"); assertTrue(next()) } } }
            assertTrue(next())
            delay(1500.milliseconds)
            directory.resolve("b").writeText("x")
            assertTrue(next())
        }
    }

    @Test
    fun `only collections can be watched`() = webDavTest {
        directory.resolve("a").writeText("x")
        assertEquals("x", text("/a?action=watch"))
        val head = send("HEAD", "/?action=watch")
        assertEquals(200, head.status.value)
        assertEquals("text/event-stream", head.headers["Content-Type"]!!.substringBefore(';'))
    }
}
