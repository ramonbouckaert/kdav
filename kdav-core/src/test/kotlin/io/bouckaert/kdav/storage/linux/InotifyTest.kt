package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.withTestDirectory
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class InotifyTest {
    @Test
    fun `whoever stops watching a directory does not stop the others`() = withTestDirectory { directory ->
        val collection = directory.resolve("c").createDirectory()
        val (first, second) = List(2) { LinkedBlockingQueue<String>() }
        val stopped = Inotify.watch(collection) { first += it ?: "gone" }
        Inotify.watch(collection) { second += it ?: "gone" }.use {
            stopped.close()
            stopped.close() // it does no harm to do that again
            collection.resolve("a").writeText("x")
            assertEquals("a", second.poll(10, TimeUnit.SECONDS))
            collection.resolve("a").deleteExisting()
            collection.deleteExisting()
            while (second.poll(10, TimeUnit.SECONDS) != "gone") continue
        }
        assertEquals(emptyList(), first.toList())
    }
}
