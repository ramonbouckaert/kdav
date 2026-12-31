package io.bouckaert.kdav

import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.OpenListing
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertTrue

/** A disk that finds [count] entries of a directory, and the rest only after [goOn]. Without a count, it finds all. */
internal class SlowListing(private val count: Int = Int.MAX_VALUE, private val real: FileSystem = testFileSystem()) :
    FileSystem by real {
    private val isGoingOn = CountDownLatch(1)

    /** How many directories are open. */
    val open = AtomicInteger()

    /** How often anybody has asked for the next entry of one. */
    val asked = AtomicInteger()

    fun goOn() = isGoingOn.countDown()

    override fun read(directory: Path): OpenListing {
        val listing = real.read(directory)
        open.incrementAndGet()
        return object : OpenListing {
            private var found = 0

            override fun next(): Path? {
                asked.incrementAndGet()
                if (found++ == count) assertTrue(isGoingOn.await(20, TimeUnit.SECONDS), "nothing came before the end")
                return listing.next()
            }

            override fun close() {
                listing.close()
                open.decrementAndGet()
            }
        }
    }
}
