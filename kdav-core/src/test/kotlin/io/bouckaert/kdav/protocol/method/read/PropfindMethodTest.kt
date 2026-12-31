package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.BodyInParts
import io.bouckaert.kdav.SlowListing
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Part
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.webDavTest
import io.ktor.client.request.prepareRequest
import io.ktor.http.HttpMethod
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** A collection can have any number of members, so a client gets the first ones while kdav still looks for more. */
class PropfindMethodTest {
    private val file = Regex("/file\\d+<")

    private suspend fun WebDavTestScope.list(depth: String, coding: Coding?, read: suspend (BodyInParts) -> Unit) =
        client.prepareRequest("/") {
            method = HttpMethod("PROPFIND")
            headers["Depth"] = depth
            coding?.let { headers["Accept-Encoding"] = it.label }
        }.execute { response ->
            assertEquals(207, response.status.value)
            BodyInParts.of(response, coding).use { read(it) }
        }

    @Test
    fun `there are names before all members are known`() {
        for (depth in listOf("1", "infinity")) for (coding in listOf(null) + Coding.entries) {
            val disk = SlowListing(count = 500)
            lateinit var root: Path
            webDavTest(root = { it.also { root = it } }, wrap = { changedStore(root, disk) }) {
                repeat(1200) { directory.resolve("file$it").createFile() }
                list(depth, coding) { body ->
                    while (file !in body.text) body.receive()
                    assertEquals(1, disk.open.get())
                    disk.goOn()
                    body.receiveAll()
                    assertEquals(1200, file.findAll(body.text).map { it.value }.toSet().size)
                    assertTrue(body.text.trim().endsWith("multistatus>"))
                }
            }
        }
    }

    /** Proxies can hold back what is sent on its own at the end, and the client would wait for that each time. */
    @Test
    fun `the last names come together with the end`() {
        var isAtEnd = false
        fun slow(store: ResourceStore) = object : ResourceStore by store {
            override suspend fun membersInParts(path: ResourcePath, use: suspend (Flow<Part<Member>>) -> Unit) =
                store.membersInParts(path) { parts ->
                    use(
                        parts.onCompletion {
                            delay(200.milliseconds)
                            isAtEnd = true
                        },
                    )
                }
        }
        webDavTest(wrap = ::slow) {
            repeat(200) { directory.resolve("file$it").createFile() }
            for (coding in listOf(null) + Coding.entries) {
                isAtEnd = false
                list("1", coding) { body ->
                    while (file.findAll(body.text).count() < 200) body.receive()
                    assertTrue(isAtEnd, "$coding")
                    body.receiveAll()
                }
            }
        }
    }

    /** With its order, kdav knows the first ones only when it knows all. */
    @Test
    fun `an ordered collection is still in order`() = webDavTest {
        val names = (1..600).map { "file$it" }
        directory.resolve("c").createDirectory()
        for (name in names) directory.resolve("c/$name").createFile()
        val order = names.joinToString("") {
            "<order-member><segment>$it</segment><position><first/></position></order-member>"
        }
        val type = "<ordering-type><href>DAV:custom</href></ordering-type>"
        val body = "<orderpatch xmlns='DAV:'>$type$order</orderpatch>"
        assertEquals(200, status("ORDERPATCH", "/c/", body = body))
        assertEquals(names.reversed().map { "/c/$it" }, propfind("/c/", "1").hrefs.drop(1))
    }
}
