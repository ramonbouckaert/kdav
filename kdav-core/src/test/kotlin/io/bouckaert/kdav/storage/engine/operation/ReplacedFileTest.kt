package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.dav
import io.bouckaert.kdav.snapshotPrefix
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.engine.SharedParts
import io.bouckaert.kdav.storage.engine.StorageEngine
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.zfs.Snapshots
import io.bouckaert.kdav.storage.zfs.StoredNames
import io.bouckaert.kdav.storage.zfs.ZfsFileSystem
import io.bouckaert.kdav.xml.davElement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.time.InstantSource
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Another file takes the place of the one at `a`, just after kdav has found that and before it holds off other changes.
 * It must then hold them off from the new file, and not only from the one that was there.
 */
class ReplacedFileTest {
    private val directory = createTestDirectory().toRealPath()
    private val file = directory.resolve("a").apply { writeText("old") }
    private val path = ResourcePath(listOf("a"))
    private val other = ResourcePath(listOf("b")).also { directory.resolve("b").writeText("other") }

    private val isReplaced = AtomicBoolean()
    private val isInUse = AtomicBoolean()
    private lateinit var upload: Deferred<PutResult>
    private var isHeldOff = false

    private val store: ResourceStore = StorageEngine(
        SharedParts(directory, Snapshots(snapshotPrefix(directory)), Dispatchers.IO, InstantSource.system()),
        InterruptedFileSystem(ZfsFileSystem(user = null, StoredNames())),
    )

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private inner class InterruptedFileSystem(private val real: FileSystem) : FileSystem by real {
        override fun entry(path: Path): Entry? = real.entry(path).also {
            if (path == file && isReplaced.compareAndSet(false, true)) {
                runBlocking { store.move(other, this@ReplacedFileTest.path) { _, _ -> } }
            }
        }

        override fun delete(path: Path) {
            overwrite(path)
            real.delete(path)
        }

        override fun deleteIfExists(path: Path) {
            overwrite(path)
            real.deleteIfExists(path)
        }

        override fun openToRead(path: Path): FileChannel {
            overwrite(path)
            return real.openToRead(path)
        }
    }

    /** Starts to overwrite the file at [used] when it is about to be used, and finds out if that has to wait. */
    private fun overwrite(used: Path) {
        if (used != file || !isInUse.compareAndSet(false, true)) return
        upload = CoroutineScope(Dispatchers.IO).async {
            store.put(path, Upload { it.write(ByteBuffer.wrap("new".toByteArray())) }) {}
        }
        isHeldOff = runBlocking { withTimeoutOrNull(1.seconds) { upload.join() } } == null
    }

    /** Checks that an upload during [use] has to wait, and that what it has stored is still there in the end. */
    private fun assertUploadWaits(use: suspend () -> Unit) = runBlocking {
        use()
        upload.await()
        assertEquals("new", file.readText())
        assertTrue(isHeldOff, "The file was overwritten while it was in use")
    }

    @Test
    fun `an upload is not lost when the file is deleted`() = assertUploadWaits {
        assertEquals(emptyList(), store.delete(path) {})
    }

    @Test
    fun `an upload is not lost when the file is unbound`() = assertUploadWaits { store.unbind(path) }

    @Test
    fun `an upload waits until the file has been opened`() = assertUploadWaits { store.open(path).stream.close() }

    @Test
    fun `properties are changed on the file that is there now`() = runBlocking {
        val name = dav("x")
        store.updateProperties(path) { mapOf(name to davElement(name, "1")) }
        val resource = checkNotNull(store.find(path))
        assertEquals("other", file.readText())
        assertEquals("1", resource.properties[name]?.textContent)
    }
}
