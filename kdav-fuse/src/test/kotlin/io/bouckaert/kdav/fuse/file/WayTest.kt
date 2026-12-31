package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Quota
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WayTest {
    @Volatile
    private var now = 0L
    private val way = Way("/a/b/c", change = 0) { now }
    private val folder = Attributes(isFolder = true)

    private fun pass(milliseconds: Long) {
        now += Duration.ofMillis(milliseconds).toNanos()
    }

    @Test
    fun `only what is above the last folder is on the way`() {
        for (path in listOf("/", "/a", "/a/b")) assertTrue(way.has(path), path)
        for (path in listOf("/a/b/c", "/a/b/c/d", "/b", "/a/bb")) assertFalse(way.has(path), path)
    }

    @Test
    fun `each folder is there as soon as it has come`() {
        val waiting = CompletableFuture.supplyAsync {
            way.await("/a")
            way.find("/a")
        }
        way.add("/", folder, Quota(available = 5, used = 1))
        assertEquals(5, way.quota.await()?.available)
        assertNotNull(way.find("/"))
        assertFalse(waiting.isDone)
        way.add("/a", folder, null)
        assertNotNull(waiting.get(10, TimeUnit.SECONDS))
    }

    /** The server does not say anything about what the user may not see. */
    @Test
    fun `nobody waits for what does not come`() {
        val waiting = CompletableFuture.runAsync { way.await("/") }
        way.end()
        waiting.get(10, TimeUnit.SECONDS)
        assertNull(way.find("/"))
        assertFailsWith<ExecutionException> { way.quota.await() }
    }

    @Test
    fun `it is right for two seconds after it has come`() {
        way.add("/", folder, null)
        pass(5000)
        assertTrue(way.isNew && way.isCurrent)
        way.end()
        pass(1000)
        way.end()
        assertFalse(way.isNew)
        pass(999)
        assertNotNull(way.find("/"))
        pass(1)
        assertNull(way.find("/"))
    }
}
