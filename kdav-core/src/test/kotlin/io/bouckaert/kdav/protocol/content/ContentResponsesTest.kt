package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.Privilege.ReadContent
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.userWithout
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.nio.ByteBuffer
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

/** When the answer to a change has the new content, which `Prefer: return=representation` asks for, and when not. */
class ContentResponsesTest {
    @Test
    fun `a user who cannot read is not sent content in other responses`() {
        webDavTest(user = { userWithout("a", setOf(ReadContent)) }) {
            for (etag in listOf("*", "\"other\"")) {
                directory.resolve("a").writeText("secret")
                val response = send("PUT", "/a", "x") {
                    headers["If-Match"] = etag
                    headers["Prefer"] = "return=representation"
                }
                assertEquals("", response.bodyAsText())
            }
        }
    }

    @Test
    fun `a collection has no representation to return`() = webDavTest {
        send("MKCOL", "/c")
        val response = transfer("COPY", "/c", "/d", "Prefer" to "return=representation")
        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals("", response.bodyAsText())
        assertNull(response.headers["Preference-Applied"])
    }

    @Test
    fun `a long upload that is refused gets only the status`() = webDavTest {
        send("PUT", "/a", "current")
        for ((size, expected) in listOf(1024 * 1024 to "current", 1024 * 1024 + 1 to "")) {
            val response = send("PUT", "/a", ByteArray(size)) {
                headers["If-Match"] = "\"other\""
                headers["Prefer"] = "return=representation"
            }
            assertEquals(HttpStatusCode.PreconditionFailed, response.status)
            assertEquals(expected, response.bodyAsText())
            assertEquals(expected.isNotEmpty(), "Preference-Applied" in response.headers)
        }
    }

    @Test
    fun `another client's content is not returned as the result of a request`() {
        /** Another client overwrites everything as soon as it is written. */
        class ContestedStore(private val store: ResourceStore) : ResourceStore by store {
            private suspend fun overwrite(path: ResourcePath) =
                store.put(path, Upload { it.write(ByteBuffer.wrap("theirs".toByteArray())) }) {}

            override suspend fun put(
                path: ResourcePath,
                upload: Upload,
                lockTokens: Set<String>,
                position: Position?,
                check: (Resource?) -> Unit,
            ) = store.put(path, upload, lockTokens, position, check).also { overwrite(path) }

            override suspend fun move(
                from: ResourcePath,
                to: ResourcePath,
                lockTokens: Set<String>,
                position: Position?,
                check: (source: Resource, destination: Resource?) -> Unit,
            ) = store.move(from, to, lockTokens, position, check).also { overwrite(to) }
        }
        webDavTest(wrap = { ContestedStore(it) }) {
            val prefer = "Prefer" to "return=representation"
            val put = send("PUT", "/a", "mine") { headers["Prefer"] = "return=representation" }
            for (response in listOf(put, transfer("MOVE", "/a", "/b", prefer))) {
                assertEquals(HttpStatusCode.Created, response.status)
                assertEquals("", response.bodyAsText())
                assertNull(response.headers["Preference-Applied"])
            }
        }
    }

    @Test
    fun `a file cannot do anything as the user who looks at it`() = webDavTest {
        for (type in listOf("text/html; charset=utf-8", "image/svg+xml", "text/xml", "text/plain", "application/pdf")) {
            send("PUT", "/a", "<script/>") { headers["Content-Type"] = type }
            val part = arrayOf("Range" to "bytes=0-1")
            for ((method, headers) in listOf("GET" to arrayOf(), "HEAD" to arrayOf(), "GET" to part)) {
                val response = send(method, "/a") { headers.forEach { (name, value) -> this.headers[name] = value } }
                assertEquals("nosniff", response.headers["X-Content-Type-Options"], "$method $type")
                assertEquals("sandbox allow-scripts", response.headers["Content-Security-Policy"], "$method $type")
            }
        }
    }

    @Test
    fun `several Range headers are not one`() = webDavTest {
        send("PUT", "/a", "hello")
        assertEquals(206, status("GET", "/a", "Range" to "bytes=0-1"))
        val response = send("GET", "/a") { for (range in listOf("0-1", "3-4")) headers.append("Range", "bytes=$range") }
        assertEquals(200 to "hello", response.status.value to response.bodyAsText())
    }

    @Test
    fun `a file that becomes shorter while a part of it is sent`() {
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun open(path: ResourcePath): Content =
                    store.open(path).let { Content(it.resource, "he".byteInputStream()) }
            }
        }
        webDavTest(wrap = wrap) {
            send("PUT", "/a", "hello")
            // There is no way to send the rest, so it must not look as if this was all.
            assertFails { send("GET", "/a") { headers["Range"] = "bytes=0-3" }.bodyAsText() }
        }
    }
}
