package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import java.time.Duration
import kotlin.test.AfterTest

/**
 * What the tests of all classes need that ask the [server] before the kernel does. The answers count only for a while,
 * and here time stands still until a test says how much of it should [pass].
 */
abstract class AheadTest {
    internal val server = TestServer()
    internal val client = server.client()
    protected var now = 0L
        private set
    internal val kernel = KernelView { now }

    @AfterTest
    fun cleanUp() {
        server.intercept = { null }
        client.close()
        server.close()
    }

    protected fun pass(duration: Duration) {
        now += duration.toNanos()
    }
}
