package io.bouckaert.kdav.protocol.compression

import io.bouckaert.kdav.compression.Coding
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteWriteChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An answer that is sent while [write] writes it. It is compressed with the [coding], unless that is null. [size] is
 * how many bytes there are before that, if it is known.
 */
internal class WrittenContent(
    override val contentType: ContentType?,
    override val status: HttpStatusCode,
    private val coding: Coding?,
    private val size: Long? = null,
    /** Whether the client knows about the [coding] from [Coding.rangeUnit]. Otherwise there is a header for that. */
    isPart: Boolean = false,
    private val write: suspend AnswerBody.() -> Unit,
) : OutgoingContent.WriteChannelContent() {
    override val contentLength: Long? = if (coding == null) size else null
    override val headers: Headers = if (isPart) Headers.Empty else encodedWith(coding)

    /** Both compressing and what is written can take a while, and wait for the file system. */
    override suspend fun writeTo(channel: ByteWriteChannel) = withContext(Dispatchers.IO) {
        coding?.encoder(size).use { encoder ->
            AnswerBody(channel, encoder).run {
                write()
                finish()
            }
        }
    }
}

/** The header that says this. */
internal fun encodedWith(coding: Coding?): Headers =
    if (coding == null) Headers.Empty else headersOf(HttpHeaders.ContentEncoding, coding.label)
