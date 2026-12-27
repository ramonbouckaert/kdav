package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.fuse.withHttpsServer
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.request.httpVersion
import io.ktor.utils.io.ExperimentalKtorApi
import java.net.URI
import java.nio.ByteBuffer
import kotlin.io.path.readBytes
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** With HTTPS, the best version of HTTP is used that the server has. */
class Http3Test {
    /** Uses all the ways of sending something, and returns the versions of HTTP that they came with. */
    private fun versions(engine: NettyApplicationEngine.Configuration.() -> Unit): Set<String> {
        val versions = mutableSetOf<String>()
        withHttpsServer(onCall = { versions += it.request.httpVersion }, engine = engine) { server ->
            val login = Login("alice", "secret", isSecure = true)
            WebDavClient(URI("https://localhost:${server.port}"), login).use { client ->
                val content = Random(1).nextBytes(3 shl 20)
                client.find("/")
                versions.clear() // While it does not know the server, it can try several at once.
                client.create("/a")
                for (start in content.indices step (1 shl 20)) {
                    client.write("/a", Place.At(start.toLong()), ByteBuffer.wrap(content, start, 1 shl 20), null)
                }
                val memory = ByteBuffer.allocateDirect(content.size)
                assertEquals(content.size, client.read("/a", null, 0, memory).length)
                assertContentEquals(content, ByteArray(content.size).also { memory.get(it) })
                client.shorten("/a", 3L shl 19, client.find("/a").etag!!)
                assertContentEquals(content.copyOf(3 shl 19), server.directory.resolve("a").readBytes())
            }
        }
        return versions
    }

    @OptIn(ExperimentalKtorApi::class)
    @Test
    fun `HTTP 3 is used if the server has it`() = assertEquals(setOf("HTTP/3"), versions { enableHttp3() })

    @Test
    fun `HTTP 2 is used otherwise`() = assertEquals(setOf("HTTP/2"), versions { })

    @Test
    fun `HTTP 1 is good enough`() = assertEquals(setOf("HTTP/1.1"), versions { enableHttp2 = false })
}
