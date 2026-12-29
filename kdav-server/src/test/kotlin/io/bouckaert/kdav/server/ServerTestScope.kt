package io.bouckaert.kdav.server

import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.bouckaert.kdav.testRoot
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path

/** A server for one test, with an empty [directory]. It listens on this [port]. */
internal class ServerTestScope(val directory: Path, val port: Int) {
    fun <T> connect(test: Http1Client.() -> T): T = Http1Client(port).use(test)

    fun <T> connectHttp2(test: Http2Client.() -> T): T = Http2Client(port).use(test)
}

/** Runs a [test] with a server like the one that `main` starts. */
internal fun serverTest(authentication: Authentication? = null, test: ServerTestScope.() -> Unit) {
    val directory = Files.createTempDirectory(testRoot, "server-")
    val server = server(ZfsStore(directory), authentication, "127.0.0.1", port = 0).start()
    try {
        ServerTestScope(directory, runBlocking { server.engine.resolvedConnectors().single().port }).test()
    } finally {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
        directory.toFile().deleteRecursively()
    }
}
