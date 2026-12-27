package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.Offset
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storeTest
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.time.Instant
import kotlin.io.path.appendText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
}
