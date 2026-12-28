package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class QuotaAheadTest {
    private val server = TestServer()
    private val client = server.client()
    private var now = 0L
    private val kernel = KernelView { now }
    private val quota = QuotaAhead(client, kernel) { now }

    @AfterTest
    fun cleanUp() {
        client.close()
        server.close()
    }

    private fun pass(duration: Duration) {
        now += duration.toNanos()
    }

    /** How often the server is asked because of [action]. If nobody waits for that, it can arrive later. */
    private fun assertAsked(count: Int, action: () -> Unit) {
        server.requestsOf(action)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (server.requests.size < count && System.nanoTime() < end) Thread.sleep(5)
        assertEquals(List(count) { "PROPFIND /" }, server.requests)
    }

    private fun find() = assertNotNull(quota.find())

    /** A program wants to know how much room there is, right after the kernel has asked for the first folder. */
    private fun need() {
        quota.askAhead()
        find()
    }

    @Test
    fun `it is asked for once in a second`() {
        assertAsked(1) { repeat(3) { find() } }
        Thread.sleep(200) // until the answer is there
        pass(Duration.ofSeconds(1))
        assertAsked(1) { repeat(3) { find() } }
    }

    @Test
    fun `it is asked for with the first folder if a program needs it`() {
        assertAsked(0) { quota.askAhead() }
        assertAsked(1) { find() }
        Thread.sleep(200)
        pass(Duration.ofSeconds(5))
        assertAsked(1) { quota.askAhead() }
        assertAsked(0) { repeat(2) { find() } }
        assertAsked(0) { quota.askAhead() }
    }

    @Test
    fun `it is not asked for again if nobody needed it the last time`() {
        need()
        Thread.sleep(200)
        pass(Duration.ofSeconds(5))
        assertAsked(1) { quota.askAhead() }
        Thread.sleep(200)
        pass(Duration.ofSeconds(5))
        assertAsked(0) { repeat(2) { quota.askAhead() } }
        // A program like df needs it, but not together with the first folder.
        pass(Duration.ofSeconds(5))
        find()
        Thread.sleep(200)
        pass(Duration.ofSeconds(5))
        assertAsked(0) { quota.askAhead() }
    }

    @Test
    fun `what we have changed takes room`() {
        need()
        kernel.changed("/a")
        assertAsked(1) { find() }
        kernel.changed("/a")
        assertAsked(1) { quota.askAhead() }
        assertAsked(0) { find() }
    }

    @Test
    fun `if there is no answer, it is asked again`() {
        need()
        Thread.sleep(200)
        pass(Duration.ofSeconds(5))
        server.beforeNext("PROPFIND /") { error("The server has a problem") }
        assertAsked(2) { need() }
    }
}
