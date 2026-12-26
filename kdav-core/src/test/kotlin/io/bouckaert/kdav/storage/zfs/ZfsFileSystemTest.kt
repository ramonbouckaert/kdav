package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.linux.describe
import io.bouckaert.kdav.testFileSystem
import io.bouckaert.kdav.withTestDirectory
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.deleteExisting
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZfsFileSystemTest {
    private val fileSystem = testFileSystem()

    @Test
    fun `every failure has a reason`() {
        fun failure(error: Int) = FileSystemException("a", null, describe(error))
        val expected = listOf(
            NoSuchFileException("a") to Reason.NotFound,
            FileAlreadyExistsException("a") to Reason.AlreadyExists,
            AccessDeniedException("a") to Reason.NotPermitted,
            failure(1) to Reason.NotPermitted,
            failure(122) to Reason.QuotaExceeded,
            failure(28) to Reason.DiskFull,
            IOException(describe(28)) to Reason.DiskFull, // as channels report it
            failure(7) to Reason.InsufficientStorage,
            failure(36) to Reason.NameTooLong,
            failure(5) to Reason.Forbidden,
            FileSystemException("a") to Reason.Forbidden,
            IOException() to Reason.Forbidden,
        )
        for ((failure, reason) in expected) assertEquals(reason, fileSystem.reasonFor(failure), "$failure")
    }

    @Test
    fun `only root can act as another user`() {
        val process = SystemUser.process
        // This needs no other permissions than the process has already.
        for (user in listOf(null, process)) assertEquals("x", fileSystem.actingAs(user).asUser { "x" })
        val other = SystemUser(process.id + 1, "other", process.group, emptyList())
        val failure = assertFailsWith<IllegalArgumentException> { fileSystem.actingAs(other) }
        assertContains(failure.message.orEmpty(), "root")
    }

    @Test
    fun `other file systems do not look for other spellings`() {
        val directory = assertNotNull(fileSystem.entry(Path.of("/proc/self").toRealPath()))
        assertEquals("É", fileSystem.storedNames(directory)("É"))
    }

    @Test
    fun `nobody has permissions for what is gone`() = withTestDirectory { directory ->
        val entry = assertNotNull(fileSystem.entry(directory.resolve("a").apply { writeText("x") }))
        assertNotNull(fileSystem.permissions.of(entry))
        directory.resolve("a").deleteExisting()
        assertNull(fileSystem.permissions.of(entry))
    }

    @Test
    fun `a directory is not a program because it can be searched`() = withTestDirectory { directory ->
        val program = directory.resolve("a").apply { writeText("x") }.also { it.toFile().setExecutable(true) }
        assertTrue(assertNotNull(fileSystem.entry(program)).isExecutable)
        assertFalse(assertNotNull(fileSystem.entry(directory)).isExecutable)
    }

    @Test
    fun `a file that has less in it than it said is copied up to its end`() = withTestDirectory { directory ->
        // This is what it looks like if another program truncates a file: Linux says that these have a whole page.
        val source = Path.of("/sys/devices/system/cpu/online")
        val copy = directory.resolve("a")
        val size = fileSystem.openToRead(source).use { from ->
            assertTrue(from.size() > source.readText().length)
            fileSystem.create(copy).use { fileSystem.clone(from, it) }
        }
        assertEquals(source.readText(), copy.readText())
        assertEquals(copy.toFile().length(), size)
    }
}
