package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.SlowListing
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.webDavTest
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.file.Path
import kotlin.io.path.createFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A collection can have any number of members, so a client gets the first ones while kdav still looks for more. */
class ListingInPartsTest {
    private val file = Regex("""<a href="file\d+">""")

    /** Reads [url] from a disk that has found only some of the files, and lets it go on when there are rows. */
    private suspend fun WebDavTestScope.testRows(url: String, disk: SlowListing, coding: Coding?) =
        client.prepareGet(url) { coding?.let { headers["Accept-Encoding"] = it.label } }.execute { response ->
            assertEquals(200, response.status.value)
            assertEquals(coding?.label, response.headers["Content-Encoding"])
            val body = response.bodyAsChannel()
            val received = StringBuilder()
            val buffer = ByteArray(8192)
            val decoder = coding?.decoder()
            val decoded = ByteBuffer.allocate(1 shl 20)
            suspend fun receive(): Boolean {
                val length = withTimeout(10.seconds) { body.readAvailable(buffer) }
                val sent = ByteBuffer.wrap(buffer, 0, maxOf(length, 0))
                decoder?.decode(sent, decoded.clear())
                received.append(Charsets.UTF_8.decode(if (decoder == null) sent else decoded.flip()))
                return length >= 0
            }
            while (file !in received) receive() // on a slow computer, these are not all that have been found
            assertEquals(1, disk.open.get())
            disk.goOn()
            while (receive()) { /* the rest */ }
            decoder?.use { assertTrue(it.isComplete) }
            assertEquals(ALL, file.findAll(received).map { it.value }.toSet().size)
            assertEquals(1, Regex("<tr data-version=").findAll(received).count())
            // The response ends before kdav closes the directory.
            withTimeout(10.seconds) { while (disk.open.get() > 0) delay(10.milliseconds) }
        }

    private fun testRows(url: String) {
        for (coding in listOf(null) + Coding.entries) testRows(url, coding)
    }

    private fun testRows(url: String, coding: Coding?) {
        val disk = SlowListing(FOUND)
        lateinit var root: Path
        webDavTest(root = { it.also { root = it } }, wrap = { changedStore(root, disk) }) {
            repeat(ALL) { directory.resolve("file$it").createFile() }
            testRows(url, disk, coding)
        }
    }

    @Test
    fun `the page has rows before all members are known`() = testRows("/")

    @Test
    fun `the rows alone come before all members are known`() = testRows("/?action=rows")

    private companion object {
        const val FOUND = 500
        const val ALL = 1200
    }
}
