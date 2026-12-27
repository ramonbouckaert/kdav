package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.storage.Offset
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.testRoot
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Tests on a dataset with a small quota of its own, inside the one that other tests use. */
class ZfsQuotaTest {
    private val dataset: Path = testRoot.resolve("quota")
    private val directory: Path
    private val limit: Long

    init {
        val isUsable = Files.isWritable(dataset) && Files.getFileStore(dataset) != Files.getFileStore(testRoot)
        check(isUsable) { "Quota tests need a dataset at $dataset with a small refquota. See README.md" }
        limit = Files.getFileStore(dataset).totalSpace
        check(limit <= 256 * 1024 * 1024) { "The quota on $dataset is too big to test with. Set refquota to 64M" }
        directory = Files.createTempDirectory(dataset, "test-")
    }

    private val store = ZfsStore(directory)

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
        // ZFS frees space in the background, and the next test needs it.
        val deadline = System.nanoTime() + 20_000_000_000
        fun isFree() = Files.getFileStore(dataset).usableSpace > limit * 9 / 10
        while (!isFree() && System.nanoTime() < deadline) Thread.sleep(50)
    }

    /** Data that ZFS cannot compress. */
    private fun data(sixteenths: Int, seed: Int) = Random(seed).nextBytes((limit * sixteenths / 16).toInt())

    private suspend fun put(name: String, content: ByteArray, offset: Offset? = null) =
        store.put(ResourcePath(listOf(name)), Upload(offset = offset) { sink ->
            // In small pieces, as they arrive from the network.
            for (start in content.indices step 4096) {
                sink.write(ByteBuffer.wrap(content, start, minOf(4096, content.size - start)))
            }
        }) {}

    private suspend fun assertExceeded(name: String, content: ByteArray, offset: Offset? = null) {
        val error = assertFailsWith<StoreException> { put(name, content, offset) }
        assertEquals(Reason.QuotaExceeded, error.reason)
    }

    @Test
    fun `the quota is that of the dataset`() = runBlocking<Unit> {
        val quota = store.find(ResourcePath(emptyList()))!!.quota!!
        assertEquals(limit, quota.available + quota.used)
        assertTrue(quota.used < limit / 10)
    }

    @Test
    fun `a file that does not fit is refused and leaves nothing behind`() = runBlocking<Unit> {
        put("a", data(6, seed = 1))
        assertExceeded("b", data(12, seed = 2))
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `overwriting keeps the old content if the new does not fit`() = runBlocking<Unit> {
        val old = data(6, seed = 1)
        put("a", old)
        assertExceeded("a", data(6, seed = 2)) // fits as an upload, but not twice
        assertContentEquals(old, directory.resolve("a").readBytes())
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })

        val new = data(4, seed = 3) // fits, but only after making sure
        put("a", new)
        assertContentEquals(new, directory.resolve("a").readBytes())
    }

    @Test
    fun `replacing a part keeps the old content if the new does not fit`() = runBlocking<Unit> {
        val old = data(6, seed = 1)
        put("a", old)
        // Not at the start of a record, so ZFS cannot share the space of the upload.
        val offset = Offset.FromStart(1000)
        assertExceeded("a", data(6, seed = 2), offset) // fits as an upload, but not twice
        assertContentEquals(old, directory.resolve("a").readBytes())
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })

        val new = data(4, seed = 3) // fits, but only after making sure
        put("a", new, offset)
        new.copyInto(old, 1000)
        assertContentEquals(old, directory.resolve("a").readBytes())
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a file can be copied to another dataset but not moved or bound`() = runBlocking<Unit> {
        val outside = createTestDirectory()
        try {
            val parent = ZfsStore(testRoot)
            fun path(file: Path) =
                ResourcePath(testRoot.relativize(file).map { it.name }.filter { it.isNotEmpty() })
            Files.write(outside.resolve("a"), byteArrayOf(1, 2, 3))
            val target = path(directory.resolve("a"))
            val error = assertFailsWith<StoreException> { parent.move(path(outside.resolve("a")), target) { _, _ -> } }
            assertEquals(Reason.DifferentDataset, error.reason)
            val bound = assertFailsWith<StoreException> { parent.bind(path(outside.resolve("a")), target) { _, _ -> } }
            assertEquals(Reason.DifferentDataset, bound.reason)
            val ids = listOf(testRoot, dataset).map { parent.find(path(it))!!.id }
            assertEquals(2, ids.filterNotNull().toSet().size)
            assertEquals(emptyList(), parent.copy(path(outside.resolve("a")), target, true) { _, _ -> }.failures)
            assertContentEquals(byteArrayOf(1, 2, 3), directory.resolve("a").readBytes())
        } finally {
            outside.toFile().deleteRecursively()
        }
    }
}
