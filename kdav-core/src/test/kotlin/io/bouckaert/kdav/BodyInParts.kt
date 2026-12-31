package io.bouckaert.kdav

import io.bouckaert.kdav.compression.Coding
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Reads an answer while it arrives, which is compressed with this [coding] unless that is null. */
class BodyInParts private constructor(private val body: ByteReadChannel, coding: Coding?) : Closeable {
    private val decoder = coding?.decoder()
    private val received = ByteArray(8192)
    private val decoded = ByteBuffer.allocate(1 shl 20)

    /** What has come so far. */
    val text = StringBuffer()

    /** Waits for the next bytes. Returns whether there were any before the end. */
    suspend fun receive(): Boolean {
        val length = withTimeout(10.seconds) { body.readAvailable(received) }
        val bytes = ByteBuffer.wrap(received, 0, maxOf(length, 0))
        decoder?.decode(bytes, decoded.clear())
        text.append(Charsets.UTF_8.decode(if (decoder == null) bytes else decoded.flip()))
        return length >= 0
    }

    suspend fun receiveAll() {
        while (receive()) { /* the rest */ }
        if (decoder != null) assertTrue(decoder.isComplete)
    }

    override fun close() {
        decoder?.close()
    }

    companion object {
        suspend fun of(response: HttpResponse, coding: Coding?): BodyInParts {
            assertEquals(coding?.label, response.headers["Content-Encoding"])
            return BodyInParts(response.bodyAsChannel(), coding)
        }
    }
}
