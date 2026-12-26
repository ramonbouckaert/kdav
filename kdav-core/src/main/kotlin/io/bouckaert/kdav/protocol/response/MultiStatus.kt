package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.xml.XmlWriter
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeStringUtf8

/** A `DAV:multistatus` that is sent on this [channel] while it is written. */
internal class MultiStatus(private val channel: ByteWriteChannel) {
    private val unsent = StringBuilder()
    private val writer = XmlWriter(unsent)

    /** Sends the whole document, with what [content] writes in it. */
    suspend fun send(content: suspend MultiStatus.() -> Unit) {
        writer.document("multistatus") { content() }
        sendWritten()
    }

    /** Writes a [part], such as one response. If the client is slow, this waits for it without keeping a thread. */
    suspend fun write(part: suspend XmlWriter.() -> Unit) {
        writer.part()
        sendWritten()
    }

    private suspend fun sendWritten() {
        channel.writeStringUtf8(unsent.toString())
        unsent.clear()
    }
}
