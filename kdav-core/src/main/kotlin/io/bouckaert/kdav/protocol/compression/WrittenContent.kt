package io.bouckaert.kdav.protocol.compression

import io.bouckaert.kdav.compression.Coding
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.toByteArray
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

    /** Whether it can be compressed as a whole before it is sent. That takes no more memory than doing it in parts. */
    private val isShort = coding != null && size != null && size <= SHORT

    /**
     * What to send. If this is short, that is done with writing already, so that the answer says how long it is.
     * Otherwise, its end is sent separately, and proxies can hold that back for as long as a round trip or two.
     */
    suspend fun prepared(): OutgoingContent {
        if (!isShort) return this
        val channel = ByteChannel() // it takes a mebibyte before it waits for somebody to read
        writeTo(channel)
        channel.flushAndClose()
        val bytes = channel.toByteArray()
        return object : ByteArrayContent() {
            override val contentType = this@WrittenContent.contentType
            override val status = this@WrittenContent.status
            override val headers = this@WrittenContent.headers
            override val contentLength = bytes.size.toLong()
            override fun bytes() = bytes
        }
    }

    /** Both compressing and what is written can take a while, and wait for the file system. */
    override suspend fun writeTo(channel: ByteWriteChannel) = withContext(Dispatchers.IO) {
        coding?.encoder(size).use { encoder ->
            AnswerBody(channel, encoder).run {
                write()
                finish()
            }
        }
    }

    private companion object {
        /** In bytes. */
        const val SHORT = 64 * 1024
    }
}

/** The header that says this. */
internal fun encodedWith(coding: Coding?): Headers =
    if (coding == null) Headers.Empty else headersOf(HttpHeaders.ContentEncoding, coding.label)
