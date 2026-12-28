package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.compression.CorruptContentException
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.exhausted
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import java.nio.ByteBuffer
import java.nio.channels.WritableByteChannel

/**
 * Fails if the request has a body that kdav would not understand. If the method [takesBody], that is one which is
 * compressed in a way that kdav cannot undo: stored as it is, nobody could tell any more that it is not the file
 * itself. For the other methods, it is any body at all, because the client means something by it (RFC 4918 section
 * 8.4).
 */
internal suspend fun ApplicationCall.checkBody(takesBody: Boolean) {
    // The server has undone only this one (RFC 9112 section 6.1).
    if (codings(HttpHeaders.TransferEncoding).any { it != "chunked" }) throw DavException(HttpStatusCode.NotImplemented)
    val isUnderstood = contentCodings.size <= 1 && contentCodings.all { Coding.find(it) != null }
    if (takesBody && isUnderstood || !hasBody()) return
    if (takesBody) refuseCoding() else throw DavException(HttpStatusCode.UnsupportedMediaType)
}

/** Says that the body of a request can be compressed with these [codings] (RFC 9110 section 12.5.3). */
internal fun ApplicationCall.acceptEncoding(codings: List<Coding> = Coding.available) =
    response.header(HttpHeaders.AcceptEncoding, codings.joinToString { it.label })

/** Refuses a body for how it is compressed, but not with one of these [codings]. */
private fun ApplicationCall.refuseCoding(codings: List<Coding> = Coding.available): Nothing {
    acceptEncoding(codings)
    throw DavException(HttpStatusCode.UnsupportedMediaType)
}

/**
 * Whoever compresses something with zstd decides how much memory it takes to undo that, up to 8 MiB (RFC 9659 section
 * 3). A few hundred bytes can fill all of it, and then the client can take as long as it likes. So without a limit, one
 * user could take all the memory that there is.
 */
private val zstdBodies = Semaphore(32)

/** How the body is compressed. Clients should not say that it is not, but some do. */
private val ApplicationCall.contentCodings: List<String>
    get() = codings(HttpHeaders.ContentEncoding).filter { it != "identity" }

private fun ApplicationCall.codings(header: String): List<String> =
    request.headers.getAll(header).orEmpty().flatMap { it.split(',') }.map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }

/** Whether there is anything in the body. If the client does not say, this waits for the start of it. */
private suspend fun ApplicationCall.hasBody(): Boolean =
    request.contentLength()?.let { it > 0 } ?: !request.receiveChannel().exhausted()

/**
 * Writes the body of the request to [sink], and returns its length. If it is compressed, both are about what it was
 * before that. Fails if it is not complete. [checkBody] has to be called before.
 */
internal suspend fun ApplicationCall.receiveBody(sink: WritableByteChannel): Long {
    val coding = contentCodings.singleOrNull()?.let { Coding.find(it) }
    if (coding == null) return receiveChannel().copyTo(sink).also { checkLength(it) }
    if (coding != Coding.Zstd) return receiveEncoded(coding, sink)
    // This does not wait for the others, which can be from somebody who never ends them.
    if (!zstdBodies.tryAcquire()) refuseCoding(Coding.available - coding)
    try {
        return receiveEncoded(coding, sink)
    } finally {
        zstdBodies.release()
    }
}

/** Fails if the client has said that there are more or fewer bytes than were [received]. */
private fun ApplicationCall.checkLength(received: Long) {
    val expected = request.contentLength()
    if (expected != null && received != expected) badRequest()
}

private suspend fun ApplicationCall.receiveEncoded(coding: Coding, sink: WritableByteChannel): Long {
    val body = receiveChannel()
    val encoded = ByteBuffer.allocate(BUFFER_SIZE)
    val content = ByteBuffer.allocate(BUFFER_SIZE)
    var received = 0L
    var written = 0L
    coding.decoder().use { decoder ->
        while (body.readAvailable(encoded.clear()) >= 0) {
            received += encoded.flip().remaining()
            do {
                // A small body can become a very large one, so the client may have left in the meantime.
                currentCoroutineContext().ensureActive()
                try {
                    decoder.decode(encoded, content.clear())
                } catch (_: CorruptContentException) {
                    badRequest()
                }
                val mayHaveMore = !content.hasRemaining()
                written += content.flip().remaining()
                while (content.hasRemaining()) sink.write(content)
            } while (mayHaveMore)
        }
        if (received > 0 && !decoder.isComplete) badRequest()
    }
    checkLength(received)
    return written
}

private const val BUFFER_SIZE = 64 * 1024
