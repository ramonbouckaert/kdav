package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.xml.XmlWriter
import javax.xml.namespace.QName
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** A `DAV:multistatus` that goes to [output] in parts while it is written. */
internal class MultiStatus(private val output: suspend (Part) -> Unit) {
    class Part(
        val text: String,
        /** How long it may take until the client gets this and all before it. Null if that does not matter. */
        val limit: Duration?,
    )

    private val unsent = StringBuilder()
    private val writer = XmlWriter(unsent)

    /** Writes the whole document, with what [content] writes in it. */
    suspend fun send(content: suspend MultiStatus.() -> Unit) {
        writer.document("multistatus") { content() }
        sendWritten()
    }

    /** Writes a [part], such as one response. If the client is slow, this waits for it without keeping a thread. */
    suspend fun write(part: suspend XmlWriter.() -> Unit) {
        writer.part()
        if (unsent.length >= ENOUGH) sendWritten()
    }

    /** Writes an element with this [name], and in it what [content] writes. */
    suspend fun element(name: QName, content: suspend MultiStatus.() -> Unit) = writer.element(name) { content() }

    /**
     * Has the client get what has been written, because it can take a while until there is more. If that takes less
     * than this [limit], the client gets both together.
     */
    suspend fun flush(limit: Duration = SHORT) = sendWritten(limit)

    private suspend fun sendWritten(limit: Duration? = null) {
        output(Part(unsent.toString(), limit))
        unsent.clear()
    }

    private companion object {
        /** In characters. Most responses are much shorter, and each on its own would take longer. */
        const val ENOUGH = 8 * 1024

        /** Nobody notices this. */
        val SHORT = 10.milliseconds
    }
}
