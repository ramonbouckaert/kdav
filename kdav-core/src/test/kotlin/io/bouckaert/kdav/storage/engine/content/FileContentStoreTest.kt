package io.bouckaert.kdav.storage.engine.content

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.Offset
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Quota
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.linux.describe
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import io.bouckaert.kdav.textProperty
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.davElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FileContentStoreTest {
    @Test
    fun `replacing content keeps hard links and foreign attributes`() = storeTest {
        put("one")
        val path = directory.resolve("a")
        Files.createLink(directory.resolve("b"), path)
        Files.setAttribute(path, "user:other", ByteBuffer.wrap("kept".toByteArray()))
        put("two")
        assertEquals("two", directory.resolve("b").readText())
        assertEquals("kept", String(Files.getAttribute(path, "user:other") as ByteArray))
    }

    @Test
    fun `a failed upload changes nothing and leaves nothing behind`() = storeTest {
        put("one")
        assertFailsWith<IllegalStateException> {
            store.put(file, Upload {
                it.write(ByteBuffer.wrap("tw".toByteArray()))
                error("connection lost")
            }) {}
        }
        assertEquals("one", directory.resolve("a").readText())
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `every overwrite gets a new entity tag`() = storeTest {
        val tags = (1..200).map { put("%03d".format(it)).resource.etag }
        assertEquals(tags.size, tags.toSet().size)
    }

    @Test
    fun `only one of several concurrent creations succeeds`() = storeTest {
        repeat(20) {
            val results = (1..8).map { n ->
                async(Dispatchers.IO) { runCatching { put("$n") { existing -> check(existing == null) } } }
            }.awaitAll()
            assertEquals(1, results.count { it.isSuccess })
            store.delete(file) {}
        }
    }

    @Test
    fun `concurrent overwrites do not mix`() = storeTest {
        val size = 300_000
        put("0")
        repeat(10) {
            ('a'..'h').map { c -> async(Dispatchers.IO) { put(c.toString().repeat(size)) } }.awaitAll()
            val text = directory.resolve("a").readText()
            assertEquals(size, text.length)
            assertEquals(1, text.toSet().size)
        }
    }

    private fun part(text: String, offset: Offset, during: () -> Unit = {}) = Upload(offset = offset) {
        it.write(ByteBuffer.wrap(text.toByteArray()))
        during()
    }

    @Test
    fun `replacing a part keeps the rest, hard links and what is recorded`() = storeTest {
        put("one two")
        val path = directory.resolve("a")
        Files.createLink(directory.resolve("b"), path)
        Files.setAttribute(path, "user:other", ByteBuffer.wrap("kept".toByteArray()))
        store.updateProperties(file) { textProperty("p", "kept too") }
        val result = store.put(file, part("TWO!", Offset.FromStart(4))) {}
        assertEquals(8, result.resource.length)
        assertEquals("one TWO!", directory.resolve("b").readText())
        assertEquals("kept", String(Files.getAttribute(path, "user:other") as ByteArray))
        assertEquals("kept too", result.resource.properties.values.single().textContent)
    }

    @Test
    fun `concurrent additions are all kept`() = storeTest {
        put("")
        val parts = (1..100).map { "$it".padStart(4) }
        parts.map { async(Dispatchers.IO) { store.put(file, part(it, Offset.FromEnd(0))) {} } }.awaitAll()
        assertEquals(parts, directory.resolve("a").readText().chunked(4).sorted())
    }

    @Test
    fun `an unfinished part changes nothing and leaves nothing behind`() = storeTest {
        put("one")
        assertFailsWith<IllegalStateException> {
            store.put(file, part("tw", Offset.FromStart(0)) { error("connection lost") }) {}
        }
        assertEquals("one", directory.resolve("a").readText())
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a part of a file that is deleted during the upload is not stored`() = storeTest {
        for ((offset, content) in mapOf(Offset.FromStart(3) to null, Offset.FromStart(0) to "new")) {
            put("old")
            val upload = part("new", offset) { directory.resolve("a").deleteExisting() }
            val result = runCatching { store.put(file, upload) {} }
            if (content == null) assertEquals(Reason.NotFound, (result.exceptionOrNull() as StoreException).reason)
            val left = directory.listDirectoryEntries().associate { it.name to it.readText() }
            assertEquals(listOfNotNull(content).associateBy { "a" }, left)
        }
    }

    @Test
    fun `a gap does not make a file longer than the whole dataset`() = storeTest {
        put("one")
        val quota = store.find(ResourcePath(emptyList()))!!.quota!!
        val capacity = quota.available + quota.used
        for (start in listOf(capacity * 2, Long.MAX_VALUE)) {
            val error = assertFailsWith<StoreException> { store.put(file, part("x", Offset.FromStart(start))) {} }
            assertEquals(Reason.DiskFull, error.reason)
        }
        assertEquals("one", directory.resolve("a").readText())
        assertEquals(50_000_001, store.put(file, part("x", Offset.FromStart(50_000_000))) {}.resource.length)
        // Another program can have made one that is longer, and there it goes on.
        FileChannel.open(directory.resolve("a"), StandardOpenOption.WRITE).use {
            it.write(ByteBuffer.allocate(1), capacity * 2)
        }
        assertEquals(capacity * 2 + 2, store.put(file, part("x", Offset.FromEnd(0))) {}.resource.length)
    }

    /** A [channel] that never takes all it is given at once, which is how ZFS can behave if space is short. */
    private class ShortChannel(private val channel: FileChannel) : FileChannel() {
        var written = 0L

        override fun write(source: ByteBuffer, position: Long): Int {
            val part = source.slice().limit((source.remaining() + 1) / 2)
            return channel.write(part, position).also {
                source.position(source.position() + it)
                written += it
            }
        }

        override fun size(): Long = channel.size()
        override fun implCloseChannel() = channel.close()

        // Nothing here needs these.
        override fun read(target: ByteBuffer) = throw UnsupportedOperationException()
        override fun read(targets: Array<ByteBuffer>, offset: Int, length: Int) = throw UnsupportedOperationException()
        override fun read(target: ByteBuffer, position: Long) = throw UnsupportedOperationException()
        override fun write(source: ByteBuffer) = throw UnsupportedOperationException()
        override fun write(sources: Array<ByteBuffer>, offset: Int, length: Int) = throw UnsupportedOperationException()
        override fun position() = throw UnsupportedOperationException()
        override fun position(position: Long) = throw UnsupportedOperationException()
        override fun truncate(size: Long) = throw UnsupportedOperationException()
        override fun force(metaData: Boolean) = throw UnsupportedOperationException()
        override fun transferTo(position: Long, count: Long, target: WritableByteChannel) =
            throw UnsupportedOperationException()
        override fun transferFrom(source: ReadableByteChannel, position: Long, count: Long) =
            throw UnsupportedOperationException()
        override fun map(mode: MapMode, position: Long, size: Long) = throw UnsupportedOperationException()
        override fun lock(position: Long, size: Long, shared: Boolean) = throw UnsupportedOperationException()
        override fun tryLock(position: Long, size: Long, shared: Boolean) = throw UnsupportedOperationException()
    }

    @Test
    fun `a part is stored as a whole even if that takes several writes`() = storeTest {
        put("one two")
        val real = testFileSystem()
        val created = mutableListOf<ShortChannel>()
        var isUploaded = false
        val fileSystem = object : FileSystem by real {
            // So little that it has to try with a spare file, which is the only one that is created after this.
            override fun quota(path: Path): Quota = Quota(available = 1, used = 100).also { isUploaded = true }

            override fun create(path: Path, isPrivate: Boolean): FileChannel {
                val channel = real.create(path, isPrivate)
                return if (isUploaded) ShortChannel(channel).also { created += it } else channel
            }

            override fun openToWrite(path: Path): FileChannel = ShortChannel(real.openToWrite(path))
        }
        changedStore(directory, fileSystem).put(file, part("TWO!", Offset.FromStart(4))) {}
        assertEquals("one TWO!", directory.resolve("a").readText())
        assertEquals(4L + 2 * 1024 * 1024, created.single().written)
    }

    @Test
    fun `an unreadable file is forbidden`() = storeTest {
        put("x")
        directory.resolve("a").toFile().setReadable(false)
        val error = assertFailsWith<StoreException> { store.open(file) }
        assertEquals(StoreException.Reason.NotPermitted, error.reason)
    }

    @Test
    fun `content is not replaced if its properties do not fit`() = storeTest {
        put("one")
        val tooBig = textProperty("p", "x".repeat(40_000))
        assertFailsWith<StoreException> {
            store.put(file, Upload(properties = tooBig) { it.write(ByteBuffer.wrap("two".toByteArray())) }) {}
        }
        assertEquals("one", directory.resolve("a").readText())
    }

    /** Uploads to [file], and runs [during] before the upload is complete. */
    private suspend fun StoreTestScope.reason(during: () -> Unit) = assertFailsWith<StoreException> {
        store.put(file, Upload {
            it.write(ByteBuffer.wrap("new".toByteArray()))
            during()
        }) {}
    }.reason

    @Test
    fun `a collection that appears during an upload is not replaced`() = storeTest {
        assertEquals(Reason.IsCollection, reason { directory.resolve("a").createDirectory() })
        val replaced = directory.resolve("a")
        replaced.deleteExisting()
        replaced.writeText("one")
        assertEquals(Reason.IsCollection, reason { replaced.deleteExisting(); replaced.createDirectory() })
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a file that is deleted during an upload is created again only if the user may do that`() = storeTest {
        val file = directory.resolve("a").apply { writeText("one") }
        directory.toFile().setWritable(false)
        val reason = reason {
            directory.toFile().setWritable(true)
            file.deleteExisting()
        }
        assertEquals(Reason.NotPermitted, reason)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `a file that is replaced or deleted just before it is overwritten`() = storeTest {
        val target = directory.toRealPath().resolve("a")
        val real = testFileSystem()
        val changes = listOf<() -> Unit>(
            { target.deleteExisting() },
            { Files.delete(target); target.writeText("another") },
        )
        for (change in changes) for (isBefore in listOf(true, false)) {
            target.writeText("one")
            var isChanged = false
            val fileSystem = object : FileSystem by real {
                // This is the last thing that is done before other changes are held off.
                override fun quota(path: Path): Quota {
                    if (isChanged) return real.quota(path)
                    isChanged = true
                    if (isBefore) change()
                    return real.quota(path).also { if (!isBefore) change() }
                }
            }
            changedStore(directory, fileSystem).put(file, Upload { it.write(ByteBuffer.wrap("new".toByteArray())) }) {}
            assertTrue(isChanged)
            assertEquals("new", target.readText())
            assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
        }
    }

    @Test
    fun `a new member gets the first name that is possible`() = storeTest {
        put("x")
        suspend fun add(collection: ResourcePath) =
            store.addMember(collection, sequenceOf(".kdav-upload-1", ".zfs", "a", "b"), Upload {}) {}
        assertEquals("b", add(ResourcePath(emptyList())).name)
        assertEquals(Reason.ParentNotFound, assertFailsWith<StoreException> { add(file) }.reason)
    }

    @Test
    fun `a new member gets another name if its first is taken at the last moment`() = storeTest {
        val collection = path("c")
        store.createCollection(collection, orderingType = "DAV:custom")
        val directory = directory.resolve("c")
        val upload = Upload { it.write(ByteBuffer.wrap("new".toByteArray())) }
        val member = store.addMember(collection, sequenceOf("a", "b"), upload, position = Position.First) {
            val other = directory.resolve("a")
            if (!Files.exists(other)) other.writeText("other")
        }
        assertEquals("b", member.name)
        assertEquals("other" to "new", directory.resolve("a").readText() to directory.resolve("b").readText())
        assertEquals(listOf("b", "a"), store.members(collection).map { it.name })
    }

    /** The hidden file of an upload is in the collection, and makes that newer. */
    @Test
    fun `the check of a new member gets the collection as it is without the upload`() = storeTest {
        val folder = directory.toRealPath().resolve("c").createDirectory()
        var isInTheWay = false
        var changed: Instant? = null
        val real = testFileSystem()
        val store = changedStore(directory, object : FileSystem by real {
            // After the upload, this is first asked for to hold off other changes.
            override fun entry(path: Path): Entry? = real.entry(path).also {
                if (isInTheWay && path == folder) {
                    isInTheWay = false
                    Thread.sleep(20) // the clock of the kernel is not exact
                    folder.resolve("other").writeText("x")
                    changed = folder.getLastModifiedTime().toInstant()
                }
            }
        })
        suspend fun seen(upload: Upload): Instant? {
            folder.setLastModifiedTime(FileTime.from(Instant.EPOCH))
            var seen: Instant? = null
            store.addMember(path("c"), sequenceOf("a", "b"), upload) { seen = it.modified }
            return seen
        }
        assertEquals(Instant.EPOCH, seen(Upload {}))
        // If somebody else adds something at the same time, that counts.
        assertEquals(assertNotNull(seen(Upload { isInTheWay = true })), changed)
    }

    private val recorded = listOf("mime_type", "xdg.language", "kdav.properties", "kdav.version", "kdav.redirect")

    @Test
    fun `an upload that fails leaves what is recorded about the file as it was`() = storeTest {
        suspend fun assertUnchanged(store: ResourceStore) {
            val before = recorded.map { attribute(it) } to this.store.find(file)!!.etag
            val upload = Upload(
                "image/png",
                mapOf(CONTENT_LANGUAGE to davElement(CONTENT_LANGUAGE, "mi")) + textProperty("p", "new"),
                modified = Instant.EPOCH,
            ) { it.write(ByteBuffer.wrap("new".toByteArray())) }
            assertFailsWith<Exception> { store.put(file, upload) {} }
            assertEquals(before, recorded.map { attribute(it) } to this.store.find(file)!!.etag)
        }

        val real = testFileSystem()
        val full = changedStore(directory, object : FileSystem by real {
            override fun clone(source: FileChannel, sink: FileChannel, start: Long): Long =
                throw FileSystemException("a", null, describe(DISK_FULL))
        })
        val old = Upload("text/plain", textProperty("p", "old")) { it.write(ByteBuffer.wrap("old".toByteArray())) }
        store.put(file, old) {}
        assertUnchanged(full)
        Files.setAttribute(directory.resolve("a"), "user:kdav.properties", ByteBuffer.wrap("junk".toByteArray()))
        assertUnchanged(store)
        assertEquals("old", directory.resolve("a").readText())
        // An upload makes a file of a redirect reference, but not if it fails.
        store.delete(file) {}
        store.createRedirect(file, Redirect("http://example.com/", isPermanent = false))
        assertUnchanged(full)
        assertEquals("http://example.com/", store.find(file)!!.redirect?.target)
    }

    private companion object {
        /** The number that Linux has for this error. */
        const val DISK_FULL = 28
    }
}
