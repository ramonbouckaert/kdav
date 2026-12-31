package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.protocol.compression.WrittenContent
import io.bouckaert.kdav.protocol.compression.negotiateCoding
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.http.respondDocument
import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val xmlContentType = ContentType.Application.Xml.withCharset(Charsets.UTF_8)

/** Answers with a document whose root is the `DAV:` element [root]. */
internal suspend fun ApplicationCall.respondXml(status: HttpStatusCode, root: String, content: Write) =
    respondDocument(buildString { XmlWriter(this).document(root, content) }.toByteArray(), xmlContentType, status)

/** In characters. A `DAV:multistatus` that is longer is sent while it is written. */
private const val LONG = 32 * 1024

/**
 * Answers with a `DAV:multistatus`, for which [content] can wait for the file system. A long one is sent while that
 * writes it, and so is one that has a [flush][MultiStatus.flush] some time before its end. Any other is sent when it is
 * finished, because then the answer says how long it is. Otherwise, its end is sent separately, and proxies can hold
 * that back for as long as a round trip or two. Clients ask for one thing after the other, so they would wait for that
 * each time.
 */
internal suspend fun ApplicationCall.respondMultiStatus(content: suspend MultiStatus.() -> Unit) = coroutineScope {
    val parts = Channel<MultiStatus.Part>()
    launch(Dispatchers.IO) {
        // If this fails, so does whoever reads the parts.
        parts.close(runCatching { MultiStatus(parts::send).send(content) }.exceptionOrNull())
    }
    val start = StringBuilder()
    /** When the client should have all that is there. */
    var end: TimeMark? = null
    while (start.length <= LONG) {
        val next = parts.receiveUntil(end) ?: break
        if (next.isClosed) {
            next.exceptionOrNull()?.let { throw it }
            return@coroutineScope respondDocument(
                start.toString().toByteArray(), xmlContentType, HttpStatusCode.MultiStatus,
            )
        }
        val part = next.getOrThrow()
        start.append(part.text)
        if (end == null) end = part.limit?.let { TimeSource.Monotonic.markNow() + it }
    }
    respondLong(start.toString(), mustFlush = end != null, parts)
}

/** What comes next, or null if there is nothing before the [end]. That does not get lost. Without an end, it waits. */
@OptIn(ExperimentalCoroutinesApi::class) // for onTimeout
private suspend fun <T> ReceiveChannel<T>.receiveUntil(end: TimeMark?): ChannelResult<T>? = when {
    end == null -> receiveCatching()
    end.hasPassedNow() -> null
    else -> select {
        onReceiveCatching { it }
        onTimeout(-end.elapsedNow()) { null }
    }
}

private suspend fun ApplicationCall.respondLong(
    start: String,
    mustFlush: Boolean,
    rest: ReceiveChannel<MultiStatus.Part>,
) {
    val coding = negotiateCoding(xmlContentType)
    val body = WrittenContent(xmlContentType, HttpStatusCode.MultiStatus, coding) {
        write(start)
        if (mustFlush) flush()
        for (part in rest) {
            write(part.text)
            // Ktor would wait for a mebibyte. If this is compressed, that is done already, and the encoder should not
            // have to start again for each part.
            if (part.limit != null || coding == null) flush()
        }
    }
    respond(body)
}

internal suspend fun ApplicationCall.respondError(error: DavException) {
    if (error.condition == null) return respond(error.status)
    respondXml(error.status, "error") {
        error.methodCondition?.let { element(dav(it)) {} }
        element(dav(error.condition)) { error.details(this) }
    }
}
