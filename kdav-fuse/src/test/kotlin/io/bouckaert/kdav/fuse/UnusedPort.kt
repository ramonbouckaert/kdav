package io.bouckaert.kdav.fuse

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/**
 * A port where nobody answers. No other program gets it while this is open, but a server of the test can have it. The
 * port of a server that has just been closed is not like that: it can still accept a connection, and answer.
 */
internal class UnusedPort : AutoCloseable {
    private val socket = Socket().apply {
        reuseAddress = true // or the server could not have it
        bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
    }
    val number = socket.localPort
    val url = URI("http://127.0.0.1:$number")

    override fun close() = socket.close()
}
