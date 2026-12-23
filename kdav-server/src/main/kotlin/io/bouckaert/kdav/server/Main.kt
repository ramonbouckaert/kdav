package io.bouckaert.kdav.server

import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.bouckaert.kdav.webDav
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import java.nio.file.Path
import kotlin.system.exitProcess

fun main() {
    val root = System.getenv("KDAV_ROOT") ?: run {
        System.err.println("Set KDAV_ROOT to the directory to serve. It must be on ZFS.")
        exitProcess(1)
    }
    // Loopback by default: there is no authentication yet.
    val host = System.getenv("KDAV_HOST") ?: "127.0.0.1"
    val port = System.getenv("KDAV_PORT")?.toInt() ?: 8080
    val store = ZfsStore(Path.of(root))
    server(store, host, port).start(wait = true)
}

internal fun server(store: ResourceStore, host: String, port: Int) = embeddedServer(Netty, port = port, host = host) {
    routing { webDav(store) }
}
