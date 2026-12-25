package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.Privilege.Read
import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.nio.ByteBuffer
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** When the answer to a change has the new content, which `Prefer: return=representation` asks for, and when not. */
class ContentResponsesTest {
    @Test
    fun `a user who cannot read is not sent content in other responses`() {
        webDavTest(user = { User("a", denied = setOf(Read)) }) {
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
}
