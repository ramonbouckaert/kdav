package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.User
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.storage.Offset
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testFileSystem
import io.bouckaert.kdav.withTestDirectory
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.appendText
import kotlin.io.path.deleteExisting
import kotlin.io.path.moveTo
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds

/** What happens to a file while a client is still reading it. */
class OpenFilesTest {
    /** Opens a file with the content `old`, and passes it on when its first byte has been read. */
    private fun readingTest(test: suspend StoreTestScope.(rest: InputStream) -> Unit) = storeTest {
        put("old")
        store.open(file).stream.use {
            assertEquals('o'.code, it.read())
            test(it)
        }
    }

    private fun assertRestIsOld(stream: InputStream) = assertEquals("ld", stream.readBytes().decodeToString())

    @Test
    fun `the rest of a file that is overwritten cannot be read`() = readingTest { rest ->
        put("new")
        assertFailsWith<IOException> { rest.read() }
        assertFailsWith<IOException> { rest.readBytes() }
        store.open(file).stream.use { assertEquals("new", it.readBytes().decodeToString()) }
    }

    @Test
    fun `nor can it if a copy or another user overwrites it`() {
        readingTest { rest ->
            store.put(path("b"), Upload {}) {}
            store.copy(path("b"), file, recurse = false) { _, _ -> }
            assertFailsWith<IOException> { rest.readBytes() }
        }
        readingTest { rest ->
            store.actingAs(User("other")).put(file, Upload {}) {}
            assertFailsWith<IOException> { rest.readBytes() }
        }
    }

    @Test
    fun `nor can it if the file is overwritten at another path`() {
        readingTest { rest ->
            store.bind(file, path("b")) { _, _ -> }
            store.put(path("b"), Upload {}) {}
            assertFailsWith<IOException> { rest.readBytes() }
        }
        readingTest { rest ->
            store.move(file, path("b")) { _, _ -> }
            store.put(path("b"), Upload {}) {}
            assertFailsWith<IOException> { rest.readBytes() }
        }
    }

    @Test
    fun `other changes do not get in the way`() {
        readingTest { rest ->
            store.updateProperties(file, modified = Instant.EPOCH) { emptyMap() }
            assertRestIsOld(rest)
        }
        readingTest { rest ->
            store.move(file, path("b")) { _, _ -> }
            put("new")
            assertRestIsOld(rest)
        }
        readingTest { rest ->
            store.delete(file) {}
            assertRestIsOld(rest)
        }
    }

    /** Uploads [text] to a part of the file. */
    private suspend fun StoreTestScope.update(text: String, offset: Offset) =
        store.put(file, Upload(offset = offset) { it.write(ByteBuffer.wrap(text.toByteArray())) }) {}

    @Test
    fun `the rest of a file cannot be read if a part of it is overwritten`() = readingTest { rest ->
        update("D", Offset.FromStart(2))
        assertFailsWith<IOException> { rest.readBytes() }
    }

    @Test
    fun `it can if something is added`() = readingTest { rest ->
        update("er", Offset.FromEnd(0))
        update("", Offset.FromStart(0))
        assertEquals("lder", rest.readBytes().decodeToString()) // a client gets only as much as it was told at first
    }

    @Test
    fun `a file that another program adds to can be read on`() = readingTest { rest ->
        directory.resolve("a").appendText("er")
        assertEquals("lder", rest.readBytes().decodeToString())
    }

    /** Does something with the file as another program, late enough that Linux gives it another date. */
    private suspend fun StoreTestScope.otherProgram(change: (Path) -> Unit) {
        delay(20.milliseconds)
        change(directory.resolve("a"))
    }

    @Test
    fun `the rest of a file that another program overwrites cannot be read`() {
        for (text in listOf("new", "longer", "n", "")) readingTest { rest ->
            otherProgram { it.writeText(text) }
            assertFailsWith<IOException>(text) { rest.readBytes() }
        }
    }

    /** What has been read until then is the start of the file, although nobody has asked for it yet. */
    @Test
    fun `nor can anything of it if that happens before the first read`() = storeTest {
        put("old")
        store.open(file).stream.use { stream ->
            otherProgram { it.writeText("new") }
            assertFailsWith<IOException> { stream.readBytes() }
        }
    }

    /** What counts is what was read last, not only the start of the file. */
    @Test
    fun `nor can it if another program changes the file where it is read`() = storeTest {
        put("a".repeat(50_000))
        store.open(file).stream.use { stream ->
            stream.readNBytes(20_000)
            otherProgram { it.writeText("a".repeat(10_000) + "b".repeat(40_000)) }
            assertFailsWith<IOException> { stream.readBytes() }
        }
    }

    @Test
    fun `other changes by another program do not get in the way`() {
        readingTest { rest ->
            otherProgram { it.setLastModifiedTime(FileTime.from(Instant.EPOCH)) }
            assertRestIsOld(rest)
        }
        readingTest { rest ->
            otherProgram { directory.resolve("b").apply { writeText("new") }.moveTo(it, overwrite = true) }
            assertRestIsOld(rest)
        }
        readingTest { rest ->
            otherProgram { it.deleteExisting() }
            assertRestIsOld(rest)
        }
    }

    /** Just before kdav opens the file `a`, another program does something with it. */
    private fun openingTest(change: (Path) -> Unit) = withTestDirectory { directory ->
        val a = directory.toRealPath().resolve("a").apply { writeText("old") }
        val real = testFileSystem()
        val isChanged = AtomicBoolean()
        val store = changedStore(directory, object : FileSystem by real {
            override fun openToRead(path: Path): FileChannel {
                if (isChanged.compareAndSet(false, true)) change(a)
                return real.openToRead(path)
            }
        })
        runBlocking {
            val content = store.open(ResourcePath(listOf("a")))
            assertEquals("newer", content.stream.use { it.readBytes().decodeToString() })
            assertEquals(5, content.resource.length)
            assertEquals(store.find(ResourcePath(listOf("a")))?.etag, content.resource.etag)
        }
    }

    @Test
    fun `the entity tag is that of what can be read`() {
        openingTest { it.writeText("newer") }
        openingTest { it.resolveSibling("b").apply { writeText("newer") }.moveTo(it, overwrite = true) }
    }
}
