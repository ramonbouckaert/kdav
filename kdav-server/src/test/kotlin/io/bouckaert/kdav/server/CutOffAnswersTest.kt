package io.bouckaert.kdav.server

import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.bouckaert.kdav.testRoot
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.http2.Http2CodecUtil
import io.netty.handler.codec.http2.Http2FrameTypes
import kotlinx.coroutines.runBlocking
import java.io.FilterInputStream
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.moveTo
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Answers that cannot be finished after their start has been sent. */
class CutOffAnswersTest {
    private val directory = Files.createTempDirectory(testRoot, "cut-off-")
    private val server = server(Failing(ZfsStore(directory), directory), authentication = null, "127.0.0.1", port = 0)

    init {
        for (name in listOf("a", "b")) {
            val folder = directory.resolve(name).createDirectory()
            repeat(500) { folder.resolve("file$it").createFile() }
        }
        for (name in listOf("big", "shorter")) directory.resolve(name).writeBytes(ByteArray(SIZE))
        val configure = server.engineConfig.channelPipelineConfig
        server.engineConfig.channelPipelineConfig = {
            configure()
            addFirst(SlowNetwork())
        }
        server.start()
    }

    private val port = runBlocking { server.engine.resolvedConnectors().single().port }

    @AfterTest
    fun tearDown() {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
        directory.toFile().deleteRecursively()
    }

    /** What has come is right, but if the end came too, it would look as if there were no more files. */
    @Test
    fun `the connection is closed`() {
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/")).header("Depth", "infinity")
            .timeout(Duration.ofSeconds(10)).method("PROPFIND", BodyPublishers.noBody()).build()
        HttpClient.newHttpClient().use { client ->
            val failure = assertFailsWith<IOException> { client.send(request, BodyHandlers.ofString()) }
            assertEquals(IOException::class, failure::class, "The client had to give up")
        }
    }

    /** Other requests on the connection go on. */
    @Test
    fun `with HTTP 2, only the stream is reset`() = Http2Client(port).use {
        it.headers(1, "PROPFIND", "/", "depth" to "infinity", isLast = true)
        val frames = generateSequence { it.read(1) }
        val last = frames.first { frame -> frame.isLast || frame.type == Http2FrameTypes.RST_STREAM }
        assertEquals(Http2FrameTypes.RST_STREAM, last.type)
        it.allowMore(Http2CodecUtil.DEFAULT_WINDOW_SIZE) // the start of the list can have taken all that there was
        it.headers(3, "PROPFIND", "/", "depth" to "0", isLast = true)
        assertEquals(207, it.response(3).status)
    }

    /** Otherwise, the client would wait for the rest, because it knows how much there should be. */
    @Test
    fun `the connection is closed for a file too`() = Http1Client(port).use {
        it.request("GET /big")
        val answer = it.response()
        assertEquals("$SIZE", answer["Content-Length"])
        assertTrue(answer.body.length < SIZE, "Everything was sent")
    }

    /** If it has another name by then, kdav does not notice, and there is no error: the file just ends too early. */
    @Test
    fun `the connection is closed if another program makes the file shorter`() {
        for (range in listOf(null, "bytes=1-")) {
            directory.resolve("shorter").writeBytes(ByteArray(SIZE))
            Http1Client(port).use {
                it.request("GET /shorter", *listOfNotNull(range?.let { "Range: $range" }).toTypedArray())
                val answer = it.response()
                assertEquals(if (range == null) 200 else 206, answer.status)
                assertTrue(answer.body.length < answer["Content-Length"]!!.toInt(), "Everything was sent")
            }
        }
    }

    /**
     * Fails when it should list the second folder in the first one, and in the middle of a file. The one that is called
     * `shorter` gets another name in the [directory] and becomes that, after it has been opened.
     */
    private class Failing(private val store: ResourceStore, private val directory: Path) : ResourceStore by store {
        private var opened = 0

        override suspend fun members(path: ResourcePath): List<Member> {
            if (path.segments.isNotEmpty() && ++opened == 2) error("The disk is gone")
            return store.members(path)
        }

        override suspend fun open(path: ResourcePath): Content {
            val content = store.open(path)
            if (path.segments == listOf("shorter")) {
                val moved = directory.resolve("shorter").moveTo(directory.resolve("moved"), overwrite = true)
                FileChannel.open(moved, StandardOpenOption.WRITE).use { it.truncate(SIZE / 2L) }
                return content
            }
            val stream = object : FilterInputStream(content.stream) {
                private var count = 0

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (count > SIZE / 2) error("The disk is gone")
                    return super.read(bytes, offset, length).also { count += it }
                }
            }
            return Content(content.resource, stream)
        }
    }

    /**
     * Says late that something is sent. Ktor waits for that before it sends more, and takes it for the end if an answer
     * fails meanwhile.
     */
    private class SlowNetwork : ChannelOutboundHandlerAdapter() {
        override fun write(context: ChannelHandlerContext, message: Any, promise: ChannelPromise) {
            context.write(message).addListener {
                context.executor().schedule({ promise.trySuccess() }, DELAY, TimeUnit.MILLISECONDS)
            }
        }
    }

    private companion object {
        /** In milliseconds. The store fails long before that. */
        const val DELAY = 1_000L

        /** How large the file is. Ktor sends nothing before it has a mebibyte, and that is less than half of this. */
        const val SIZE = 3 * 1024 * 1024
    }
}
