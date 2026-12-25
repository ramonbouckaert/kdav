package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.storage.Content
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.jvm.javaio.toOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/** Sends only this [range] of the [content], which must not be empty (RFC 9110 section 15.3.7). */
internal class PartialContent(
    private val content: Content,
    private val range: LongRange,
    override val contentType: ContentType?,
) : OutgoingContent.WriteChannelContent() {
    override val status: HttpStatusCode get() = HttpStatusCode.PartialContent
    override val contentLength: Long get() = range.last - range.first + 1

    override suspend fun writeTo(channel: ByteWriteChannel) = withContext(Dispatchers.IO) {
        content.stream.skipNBytes(range.first)
        channel.toOutputStream().use { content.stream.copyTo(it, contentLength) }
    }

    private companion object {
        /** Copies this many bytes, or all there are if a program other than kdav has made the file shorter. */
        fun InputStream.copyTo(output: OutputStream, length: Long) {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var left = length
            while (left > 0) {
                val count = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) return
                output.write(buffer, 0, count)
                left -= count
            }
        }
    }
}
