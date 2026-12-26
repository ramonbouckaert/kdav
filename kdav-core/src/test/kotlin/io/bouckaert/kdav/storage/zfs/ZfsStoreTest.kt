package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.withTestDirectory
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZfsStoreTest {
    @Test
    fun `a root that is not on ZFS is refused`() {
        assertFailsWith<IllegalArgumentException> { ZfsStore(Path.of("/proc")) }
    }

    @Test
    fun `quota figures are those of the file system`() = storeTest {
        val quota = store.find(ResourcePath(emptyList()))!!.quota!!
        val fileStore = Files.getFileStore(directory)
        // Other tests are writing to the same dataset, so allow for some change.
        val tolerance = 64L * 1024 * 1024
        assertTrue(abs(quota.available - fileStore.usableSpace) < tolerance)
        assertTrue(abs(quota.used - (fileStore.totalSpace - fileStore.usableSpace)) < tolerance)
        put("x")
        assertNull(store.find(file)!!.quota)
    }

    @Test
    fun `a full disk and an exceeded quota are told apart`() = storeTest {
        put("one")
        val expected = mapOf(
            "No space left on device" to StoreException.Reason.DiskFull,
            "Disk quota exceeded" to StoreException.Reason.QuotaExceeded,
        )
        for ((message, reason) in expected) {
            // Java reports these as one or the other, depending on the operation.
            for (error in listOf(IOException(message), FileSystemException("a", null, message))) {
                val thrown = assertFailsWith<StoreException> {
                    store.put(file, Upload { throw error }) {}
                }
                assertEquals(reason, thrown.reason)
            }
        }
        assertEquals("one", directory.resolve("a").readText())
    }

    @Test
    fun `only a directory can be served`() = withTestDirectory { directory ->
        val file = directory.resolve("a").apply { writeText("x") }
        assertFailsWith<IllegalArgumentException> { ZfsStore(file) }
    }
}
