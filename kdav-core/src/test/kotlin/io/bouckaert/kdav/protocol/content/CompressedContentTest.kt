package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.decoded
import io.bouckaert.kdav.encoded
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** Compression together with other things that can be done with files. */
class CompressedContentTest {
    private val text = (0..100_000).joinToString("\n") { "line $it" }

    /** The range says where what was compressed goes in the file, not what is sent. */
    @Test
    fun `a part of a file can be sent compressed`() = webDavTest {
        for (coding in listOf("gzip", "zstd")) {
            send("PUT", "/a", "0123456789")
            suspend fun patch(range: String, content: String) =
                send("PATCH", "/a", content.encodeToByteArray().encoded(coding)) {
                    headers["Content-Type"] = "application/x-sabredav-partialupdate"
                    headers["Content-Encoding"] = coding
                    headers["X-Update-Range"] = range
                }.status.value
            assertEquals(204, patch("bytes=2-4", "abc"))
            assertEquals(416, patch("bytes=2-4", "ab"))
            assertEquals(204, patch("append", "xyz"))
            assertEquals(400, patch("kdav-zstd=2-4", "abc"))
            assertEquals("01abc56789xyz", text("/a"))
        }
    }

    @Test
    fun `the new content in the answer to a change is compressed too`() = webDavTest {
        val response = send("PUT", "/a", text) {
            headers["Content-Type"] = "text/plain"
            headers["Accept-Encoding"] = "zstd"
            headers["Prefer"] = "return=representation"
        }
        assertEquals("zstd", response.headers["Content-Encoding"])
        assertEquals(text, response.bodyAsBytes().decoded("zstd").decodeToString())
        val get = send("GET", "/a") { headers["Accept-Encoding"] = "zstd" }
        assertEquals(get.headers["ETag"], response.headers["ETag"])
    }

    @Test
    fun `large files with any content are the same afterwards`() = webDavTest {
        val content = Random(1).nextBytes(3 shl 20) + text.toByteArray() + ByteArray(1 shl 20)
        for (coding in listOf("gzip", "zstd")) {
            val put = send("PUT", "/a.txt", content.encoded(coding)) {
                headers["Content-Type"] = "text/plain"
                headers["Content-Encoding"] = coding
            }
            assertEquals(coding == "gzip", put.status.value == 201)
            assertContentEquals(content, send("GET", "/a.txt").bodyAsBytes())
            val whole = send("GET", "/a.txt") { headers["Accept-Encoding"] = coding }
            assertContentEquals(content, whole.bodyAsBytes().decoded(coding))
            val part = send("GET", "/a.txt") { headers["Range"] = "kdav-$coding=1000000-4000000" }
            assertContentEquals(content.copyOfRange(1_000_000, 4_000_001), part.bodyAsBytes().decoded(coding))
        }
    }

    /** With compression, the client does not know how much there should be. So the answer must not look complete. */
    @Test
    fun `a file that becomes shorter while it is sent`() {
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun open(path: ResourcePath): Content =
                    store.open(path).let { Content(it.resource, text.dropLast(1).byteInputStream()) }
            }
        }
        webDavTest(wrap = wrap) {
            send("PUT", "/a.txt", text)
            for (coding in listOf("gzip", "zstd")) {
                for ((name, value) in listOf("Accept-Encoding" to coding, "Range" to "kdav-$coding=0-")) {
                    assertFails(name) { send("GET", "/a.txt") { headers[name] = value }.bodyAsBytes().decoded(coding) }
                }
            }
        }
    }
}
