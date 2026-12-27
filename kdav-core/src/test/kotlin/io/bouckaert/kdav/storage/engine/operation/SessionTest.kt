package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.filesystem.DirectoryWatcher
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.OpenListing
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.nio.channels.FileChannel
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** What is left of a request that is cancelled just when something was opened for it. */
class SessionTest {
    /** A disk that cancels the [request] as soon as it has opened something. */
    private class CancellingDisk(private val real: FileSystem = testFileSystem()) : FileSystem by real {
        lateinit var request: Job

        /** Whether what it has opened still is. */
        lateinit var isOpen: () -> Boolean

        private fun opened(isOpen: () -> Boolean) {
            this.isOpen = isOpen
            request.cancel()
        }

        /** Returns a function that closes [resource]. */
        private fun opened(resource: AutoCloseable): () -> Unit {
            var isClosed = false
            opened { !isClosed }
            return {
                resource.close()
                isClosed = true
            }
        }

        override fun openToRead(path: Path): FileChannel = real.openToRead(path).also { opened(it::isOpen) }

        override fun read(directory: Path): OpenListing {
            val listing = real.read(directory)
            val close = opened(listing)
            return object : OpenListing by listing {
                override fun close() = close()
            }
        }

        override val watcher = object : DirectoryWatcher {
            override fun watch(directory: Path, onChange: (name: String?) -> Unit): AutoCloseable =
                AutoCloseable(opened(real.watcher.watch(directory, onChange)))
        }
    }

    private fun assertCloses(request: suspend ResourceStore.(ResourcePath) -> Unit) = storeTest {
        put("x")
        val disk = CancellingDisk()
        val store = changedStore(directory, disk)
        disk.request = launch(Dispatchers.Default, CoroutineStart.LAZY) { store.request(file) }
        disk.request.join()
        assertTrue(disk.request.isCancelled)
        assertFalse(disk.isOpen())
    }

    @Test
    fun `a file is closed`() = assertCloses { file ->
        open(file)
        fail("It was not cancelled")
    }

    @Test
    fun `a directory is closed`() = assertCloses { membersInParts(it.parent) { fail("It was not cancelled") } }

    @Test
    fun `a directory is not watched any more`() = assertCloses { watch(it.parent) { fail("It was not cancelled") } }
}
