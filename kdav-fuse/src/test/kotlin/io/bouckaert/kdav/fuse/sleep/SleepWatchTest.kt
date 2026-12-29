package io.bouckaert.kdav.fuse.sleep

import io.bouckaert.kdav.awaitUntil
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import kotlin.test.Test
import kotlin.test.assertEquals

/** When requests stop and go on. */
class SleepWatchTest {
    private val events = CopyOnWriteArrayList<String>()

    /** Refuses a delay while it [isAsleep], like logind. */
    private inner class Manager : SleepManager {
        @Volatile
        var isAsleep = false

        @Volatile
        var isBroken = false
        val changes = Semaphore(0)

        override fun isGoingToSleep() = isAsleep

        override fun delay(): AutoCloseable? {
            if (isAsleep) return null
            events += "delay"
            return AutoCloseable { events += "go on" }
        }

        override fun await() {
            changes.acquire()
            if (isBroken) throw IOException()
        }

        override fun close() {
            events += "close"
        }
    }

    private val manager = Manager()
    private val watch = SleepWatch({ manager }, { events += "pause" }, { events += "resume" })

    private fun assertUpdate(isAsleep: Boolean, vararg expected: String) {
        manager.isAsleep = isAsleep
        events.clear()
        watch.update(manager)
        assertEquals(expected.asList(), events)
    }

    @Test
    fun `the computer waits until nobody waits for the server`() {
        assertUpdate(isAsleep = false, "delay")
        assertUpdate(isAsleep = false)
        assertUpdate(isAsleep = true, "pause", "go on")
        assertUpdate(isAsleep = true)
        assertUpdate(isAsleep = false, "delay", "resume")
        assertUpdate(isAsleep = true, "pause", "go on")
    }

    /** If it cannot sleep, it wakes up and tries again at once. When we ask, it can already be too late for a delay. */
    @Test
    fun `nothing is sent if the computer has already tried to sleep again`() {
        assertUpdate(isAsleep = false, "delay")
        assertUpdate(isAsleep = true, "pause", "go on")
        val quick = object : SleepManager by manager {
            override fun delay() = manager.delay().also { manager.isAsleep = true }
        }
        manager.isAsleep = false
        events.clear()
        watch.update(quick)
        assertEquals(listOf("delay", "go on"), events)
        assertUpdate(isAsleep = false, "delay", "resume")
    }

    @Test
    fun `it goes on without this if nobody can say anymore when the computer sleeps`() {
        watch.start()
        awaitUntil { events == listOf("delay") }
        manager.isAsleep = true
        manager.changes.release()
        awaitUntil { events == listOf("delay", "pause", "go on") }
        manager.isBroken = true
        manager.changes.release()
        awaitUntil { events == listOf("delay", "pause", "go on", "close", "resume") }
    }

    @Test
    fun `the computer does not wait for a connection that is lost`() {
        watch.start()
        awaitUntil { events == listOf("delay") }
        manager.isBroken = true
        manager.changes.release()
        awaitUntil { events == listOf("delay", "go on", "close") }
    }
}
