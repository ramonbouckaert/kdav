package io.bouckaert.kdav.server

import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.PrematureChannelClosureException
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpRequestDecoder
import io.netty.handler.codec.http.LastHttpContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What Ktor gets of a body. With a real connection, it depends on the moment what Ktor makes of that. */
class Http1BodiesTest {
    private val channel = EmbeddedChannel(HttpRequestDecoder(), Http1Bodies())

    private fun receive(text: String) = channel.writeInbound(Unpooled.copiedBuffer(text, Charsets.US_ASCII))

    private fun start(chunks: String) {
        receive("PUT /a HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n$chunks")
        assertIs<HttpRequest>(channel.readInbound())
    }

    private fun assertContent(expected: String) {
        val content = channel.readInbound<HttpContent>()
        assertEquals(expected, content.content().toString(Charsets.US_ASCII))
        content.release()
    }

    private fun assertCutOff() {
        assertFailsWith<PrematureChannelClosureException> { channel.readInbound<HttpContent>().content() }
    }

    @Test
    fun `a complete body only has its end`() {
        start("5\r\nhello\r\n0\r\n\r\n")
        assertContent("hello")
        assertIs<LastHttpContent>(channel.readInbound())
        channel.finish()
        assertEquals(null, channel.readInbound())
    }

    @Test
    fun `a body is cut off before the end that follows an invalid chunk`() {
        start("5\r\nhello\r\nx\r\n")
        assertContent("hello")
        assertCutOff()
        assertTrue(assertIs<LastHttpContent>(channel.readInbound()).decoderResult().isFailure)
    }

    @Test
    fun `a body is cut off if the connection is lost`() {
        start("5\r\nhel")
        assertContent("hel")
        channel.finish()
        assertCutOff()
    }

    @Test
    fun `a request that makes no sense has no body`() {
        receive("PUT /a HTTP/1.1\r\nHost\u0000: localhost\r\n\r\n")
        assertTrue(assertIs<HttpRequest>(channel.readInbound()).decoderResult().isFailure)
        assertEquals(null, channel.readInbound())
    }
}
