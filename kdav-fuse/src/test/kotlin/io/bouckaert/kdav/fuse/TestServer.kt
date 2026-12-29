package io.bouckaert.kdav.fuse

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.awaitUntil
import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.bouckaert.kdav.testRoot
import io.bouckaert.kdav.webDav
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.request.httpMethod
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.InstantSource
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertTrue

/** A real server for an empty [directory]. The tests change that behind its back, like other computers would. */
internal class TestServer(
    authentication: Authentication? = null,
    onCall: (ApplicationCall) -> Unit = {},
    engine: NettyApplicationEngine.Configuration.() -> Unit = { connector { host = "127.0.0.1"; port = 0 } },
) : AutoCloseable {
    val directory: Path = Files.createTempDirectory(testRoot, "fuse-")

    /** What was asked for, like `GET /file`. */
    val requests = CopyOnWriteArrayList<String>()

    /** Called with each of [requests] before it is answered. If this returns a status, that is all the answer. */
    @Volatile
    var intercept: (request: String) -> Int? = { null }

    private val server = embeddedServer(Netty, configure = engine) {
        intercept(ApplicationCallPipeline.Setup) {
            val request = "${call.request.httpMethod.value} ${call.request.uri}"
            requests += request
            onCall(call)
            val status = intercept(request)
            if (status != null) {
                call.respond(HttpStatusCode.fromValue(status))
                finish()
            }
        }
        val store = ZfsStore(directory)
        routing { if (authentication == null) webDav(store) else webDav(store, authentication) }
    }.start()

    val port = runBlocking { server.engine.resolvedConnectors().first().port }
    val url: URI = URI("http://127.0.0.1:$port")

    /** A client that knows what the server can do, but only these [codings] itself. */
    fun client(codings: List<Coding> = Coding.available) =
        WebDavClient(url, codings = codings).apply { assertTrue(learnFeatures()) }

    /** The requests that [action] causes. */
    fun requestsOf(action: () -> Unit): List<String> {
        requests.clear()
        action()
        return requests.toList()
    }

    /** Like [requestsOf], but also waits until there are [count]. What nobody waits for can arrive after the action. */
    fun requestsOf(count: Int, action: () -> Unit): List<String> {
        requestsOf(action)
        awaitUntil(instead = { requests }) { requests.size >= count }
        return requests.toList()
    }

    /** Runs [action] once, when the next request arrives that starts with [request]. */
    fun beforeNext(request: String, action: () -> Unit) {
        var isDone = false
        intercept = {
            if (!isDone && it.startsWith(request)) {
                isDone = true
                action()
            }
            null
        }
    }

    override fun close() {
        server.stop(0, 0)
        directory.toFile().deleteRecursively()
    }

    companion object {
        fun authentication(clock: InstantSource = InstantSource.system()) =
            Authentication(listOf(Account(User("alice"), PasswordHash.of("alice", "secret"))), clock = clock)
    }
}
