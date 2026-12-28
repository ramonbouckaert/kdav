package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.protocol.compression.AnswerBody
import io.bouckaert.kdav.xml.XmlWriter

/** A `DAV:multistatus` that is the [body] of an answer, and is sent while it is written. */
internal class MultiStatus(private val body: AnswerBody) {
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
        body.write(unsent.toString())
        unsent.clear()
    }
}
