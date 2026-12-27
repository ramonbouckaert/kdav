package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KernelViewTest {
    private var now = 0L
    private val view = KernelView { now }
    private val old = Attributes(size = 5, modified = 1, etag = "\"a\"")
    private val new = Attributes(size = 6, modified = 1, etag = "\"b\"")
    private var searches = 0

    private fun find(attributes: Attributes) = {
        searches++
        attributes
    }

    private fun pass(duration: Duration) {
        now += duration.toNanos()
    }

    private fun assertStale(action: () -> Unit) =
        assertEquals(Failure.Stale, assertFailsWith<FileException> { action() }.failure)

    @Test
    fun `one system call needs the server only once`() {
        assertEquals(old, view.tell("/a", find(old)))
        assertEquals(old, view.checkOpened("/a", find(new)))
        assertEquals(1, searches)
        pass(Duration.ofSeconds(1))
        assertEquals(new, view.tell("/a", find(new)))
    }

    @Test
    fun `the kernel looks again if it has the wrong size or time`() {
        assertStale { view.checkOpened("/a", find(old)) }
        assertStale { view.checkOpened("/a", find(old)) }
        view.tell("/a", find(old))
        assertEquals(old, view.checkOpened("/a", find(old)))
        pass(Duration.ofSeconds(1))
        assertEquals(old, view.checkOpened("/a", find(old)))
        pass(Duration.ofSeconds(1))
        assertStale { view.checkOpened("/a", find(new)) }
        view.tell("/a", find(new))
        pass(Duration.ofSeconds(1))
        assertStale { view.checkOpened("/a", find(new.copy(modified = 2))) }
    }

    @Test
    fun `what the kernel knows is remembered for reading`() {
        assertFalse(view.hasSize("/a", 0))
        view.find("/a", find(old))
        assertFalse(view.hasSize("/a", 5))
        view.tell("/a", find(old))
        assertTrue(view.hasSize("/a", 5))
        assertFalse(view.hasSize("/a", 6))
    }

    @Test
    fun `an answer from before a change is not used`() {
        val found = view.find("/a") {
            if (searches++ == 0) view.changed("/a")
            if (searches == 1) old else new
        }
        assertEquals(new, found)
        // If it is changed all the time, there is an answer nevertheless, but nothing remembers it.
        view.find("/b") { old.also { view.changed("/b") } }
        assertEquals(new, view.find("/b", find(new)))
        // Other files do not matter.
        view.find("/c") { old.also { view.changed("/b") } }
        assertEquals(old, view.find("/c", find(new)))
    }

    @Test
    fun `what was changed or deleted has to be asked for`() {
        for (path in listOf("/a", "/a/b", "/ab")) {
            view.tell(path, find(old))
            view.setCached(path, "\"a\"")
        }
        view.gone("/a")
        assertEquals(new, view.find("/a/b", find(new)))
        assertNull(view.cached("/a/b"))
        assertEquals(old, view.find("/ab", find(new)))
        assertEquals("\"a\"", view.cached("/ab"))
        view.changed("/ab")
        assertEquals(new, view.find("/ab", find(new)))
        view.changed("/ab", old)
        assertEquals(old, view.find("/ab", find(new)))
        assertNull(view.cached("/unknown"))
    }

    @Test
    fun `only so many files are remembered`() {
        view.tell("/first", find(old))
        repeat(5000) { view.tell("/$it", find(old)) }
        assertEquals(new, view.find("/first", find(new)))
        assertEquals(old, view.find("/4999", find(new)))
    }

    @Test
    fun `a folder has only what is below it`() {
        assertTrue("/a".isIn("/a"))
        assertTrue("/a/b/c".isIn("/a"))
        assertFalse("/ab".isIn("/a"))
        assertFalse("/".isIn("/a"))
    }
}
