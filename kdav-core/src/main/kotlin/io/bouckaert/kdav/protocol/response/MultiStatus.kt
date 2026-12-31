package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.xml.XmlWriter

/** A `DAV:multistatus` that goes to [output] in parts while it is written. Null stands for a [flush]. */
internal class MultiStatus(private val output: suspend (String?) -> Unit) {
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

    /** Has the client get what has been written, because it can take a while until there is more. */
    suspend fun flush() {
        sendWritten()
        output(null)
    }

    private suspend fun sendWritten() {
        output(unsent.toString())
        unsent.clear()
    }

    private companion object {
        /** In characters. Most responses are much shorter, and each on its own would take longer. */
        const val ENOUGH = 8 * 1024
    }
}
