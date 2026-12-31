package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.isIn
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KernelViewTest {
    private var now = 0L
    private val view = KernelView { now }
    private val old = Attributes(size = 5, modified = Instant.EPOCH, etag = "\"a\"")
    private val new = Attributes(size = 6, modified = Instant.EPOCH, etag = "\"b\"")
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
        assertEquals(old, view.checkOpened("/a") { find(new)() }.attributes)
        assertEquals(1, searches)
        pass(Duration.ofSeconds(1))
        assertEquals(new, view.tell("/a", find(new)))
    }

    /** Calls [first], and then [second] in another thread while the first one waits for the server. */
    private fun atTheSameTime(first: (whenAsked: () -> Unit) -> Unit, second: () -> Unit) {
        lateinit var other: Thread
        first {
            other = thread { second() }
            while (other.state != Thread.State.WAITING) Thread.sleep(1)
        }
        other.join()
    }

    /** GNOME Files opens a folder and asks for its attributes in many threads, all at the same time. */
    @Test
    fun `several threads need the server only once`() {
        var second: Attributes? = null
        atTheSameTime({ whenAsked ->
            view.tell("/a") {
                whenAsked()
                old
            }
        }) { second = view.tell("/a", find(new)) }
        assertEquals(old, second)
        assertEquals(0, searches)
    }

    /** The next one could have to wait for just as long, and the one after that too. */
    @Test
    fun `a thread waits for another one only once`() {
        var second: Attributes? = null
        assertFailsWith<IOException> {
            atTheSameTime({ whenAsked ->
                try {
                    view.tell("/a") { throw IOException("The connection was lost").also { whenAsked() } }
                } finally {
                    while (second == null) Thread.sleep(1)
                }
            }) { second = view.tell("/a", find(new)) }
        }
        assertEquals(new, second)
        assertEquals(1, searches)
    }

    /** Before a program makes a file, it mostly looks whether there is one, and then the kernel does too. */
    @Test
    fun `one program asks only once for what is missing`() {
        val missing = {
            searches++
            throw StatusException(404, "PROPFIND /a")
        }
        view.setCached("/a", "\"a\"")
        repeat(2) { assertEquals(404, assertFailsWith<StatusException> { view.tell("/a", missing) }.status) }
        assertEquals(1, searches)
        assertNull(view.known("/a"))
        view.changed("/a", old)
        assertEquals(old, view.tell("/a", missing), "we have made it")
        pass(Duration.ofMillis(500))
        assertFailsWith<StatusException> { view.tell("/a", missing) }
        pass(Duration.ofMillis(20))
        assertEquals(new, view.tell("/a", find(new)), "somebody else has made it")
        // It is not known whether there is anything if the server cannot say.
        repeat(2) { assertFailsWith<StatusException> { view.tell("/b") { throw StatusException(500, "PROPFIND /b") } } }
        assertEquals(old, view.tell("/b", find(old)))
    }

    @Test
    fun `what the kernel relies on is known for a second`() {
        assertNull(view.known("/a"))
        assertNull(view.isFolder("/a"))
        view.tell("/a", find(old))
        pass(Duration.ofMillis(999))
        assertEquals(old, view.known("/a"))
        assertEquals(false, view.isFolder("/a"))
        view.changed("/a")
        assertNull(view.known("/a"), "its size is another now")
        assertEquals(false, view.isFolder("/a"), "but it is still a file")
        view.changed("/d", Attributes(isFolder = true))
        assertEquals(true, view.isFolder("/d"))
        pass(Duration.ofSeconds(1))
        assertNull(view.known("/d"))
        assertNull(view.isFolder("/d"))
        assertNull(view.isFolder("/a"))
    }

    @Test
    fun `the kernel looks again if it has the wrong size or time`() {
        assertStale { view.checkOpened("/a") { find(old)() } }
        pass(Duration.ofSeconds(3))
        view.find("/a", find(old))
        assertStale { view.checkOpened("/a") { find(old)() } }
        assertEquals(1, searches)
        view.tell("/a", find(old))
        repeat(2) {
            val opened = view.checkOpened("/a") { find(old)() }
            assertEquals(old to true, opened.attributes to opened.isTold)
            pass(Duration.ofSeconds(3))
        }
        assertStale { view.checkOpened("/a") { find(new)() } }
        view.tell("/a", find(new))
        pass(Duration.ofSeconds(3))
        assertStale { view.checkOpened("/a") { find(new.copy(modified = Instant.EPOCH.plusNanos(1)))() } }
    }

    /** Then other programs go on to change it. */
    @Test
    fun `the kernel looks for a file again only once`() {
        view.tell("/a", find(old))
        view.changed("/a", new)
        assertStale { view.checkOpened("/a") { find(new)() } }
        view.tell("/a", find(new))
        view.changed("/a", old)
        pass(Duration.ofMillis(500))
        var opened = view.checkOpened("/a") { told -> find(new).also { assertNull(told) }() }
        assertEquals(new to false, opened.attributes to opened.isTold)
        view.tell("/a", find(new))
        pass(Duration.ofMillis(500))
        opened = view.checkOpened("/a") { told -> find(old).also { assertEquals(new, told) }() }
        assertEquals(old to false, opened.attributes to opened.isTold)
        assertFalse(view.hasSize("/a", 0), "the kernel has another size")
        // It is replaced by another file while the kernel looks for it.
        view.gone("/a")
        opened = view.checkOpened("/a") { find(new)() }
        assertEquals(new to false, opened.attributes to opened.isTold)
        pass(Duration.ofSeconds(3))
        view.changed("/a")
        assertStale { view.checkOpened("/a") { find(new)() } }
    }

    /** Several programs do that at the same time, with the old name that libfuse has given to a file. */
    @Test
    fun `a file that the kernel has not looked for again is not opened`() {
        repeat(3) { assertStale { view.checkOpened("/.fuse_hidden1") { find(old)() } } }
        assertEquals(0, searches)
    }

    /** To replace an open file, libfuse moves it away first. */
    @Test
    fun `the kernel looks again if a file has gone`() {
        view.tell("/a", find(old))
        pass(Duration.ofMillis(100))
        for (needsSize in listOf(true, false)) {
            assertStale { view.checkOpened("/a", needsSize) { throw StatusException(404, "PROPFIND /a") } }
        }
        pass(Duration.ofMillis(100))
        val error = StatusException(500, "PROPFIND /a")
        assertFailsWith<StatusException> { view.checkOpened("/a", needsSize = false) { throw error } }
    }

    @Test
    fun `whoever only adds to a file does not need its size`() {
        val opened = view.checkOpened("/a", needsSize = false) { find(old)() }
        assertEquals(old to false, opened.attributes to opened.isTold)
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

    /** The list of a folder has no ETags, and does not say where links lead. */
    @Test
    fun `what the kernel has from a list is enough to open a file, but not to answer it`() {
        val listed = old.copy(etag = null)
        view.toldInList("/a", listed, view.change)
        assertEquals(listed, view.known("/a"))
        assertEquals(false, view.isFolder("/a"))
        assertTrue(view.hasSize("/a", 5))
        assertEquals(old, view.checkOpened("/a") { old.also { _ -> assertEquals(listed, it) } }.attributes)
        view.toldInList("/a", listed, view.change)
        assertEquals(new, view.find("/a", find(new)))
        // The list can be older than what we have done since.
        val before = view.change
        view.changed("/a", new)
        view.toldInList("/a", listed, before)
        assertEquals(new, view.known("/a"))
    }

    /** With an older list, the file would go back to how it was, and the kernel would cut it off there. */
    @Test
    fun `a list has nothing new about files that we know something newer about`() {
        fun isKnown(path: String, action: () -> Unit): Boolean {
            pass(Duration.ofMillis(1))
            val change = view.change
            val time = now
            pass(Duration.ofMillis(1))
            action()
            return view.hasNews(path, change, time)
        }
        assertFalse(isKnown("/a") { })
        assertTrue(isKnown("/a") { view.tell("/a", find(old)) })
        assertFalse(isKnown("/a") { view.tell("/b", find(old)) }, "that was before the list")
        assertTrue(isKnown("/a") { view.changed("/a") })
        assertTrue(isKnown("/d/a") { view.gone("/d") })
        assertFalse(isKnown("/a") { view.toldInList("/a", old, view.change) }, "another list can be as old")
    }

    @Test
    fun `the kernel gets what we have made of a file for half a second`() {
        view.changed("/a", new)
        pass(Duration.ofMillis(499))
        assertEquals(new, view.tell("/a", find(old)))
        assertEquals(old, view.find("/a", find(old)), "only the kernel does")
        view.changed("/a", new)
        pass(Duration.ofMillis(500))
        assertEquals(old, view.tell("/a", find(old)))
    }

    @Test
    fun `what we have changed is known`() {
        val before = view.change
        view.changed("/d/a")
        view.gone("/c")
        for (path in listOf("/d/a", "/c")) {
            assertTrue(view.hasChanged(path, before), path)
            assertFalse(view.hasChanged(path, view.change), path)
        }
        assertFalse(view.hasChanged("/d", before))
    }

    /** If a folder is moved away and another one takes its place, everything in it can be different. */
    @Test
    fun `what is in a folder that we have moved has changed too`() {
        view.changed("/d/a")
        val before = view.change
        view.gone("/d")
        for (path in listOf("/d/a", "/d/e/f")) assertTrue(view.hasChanged(path, before), path)
        assertFalse(view.hasChanged("/dd/a", before))
        // This one may be forgotten soon, and then nothing is certain.
        repeat(4096) { view.toldInList("/x/$it", old, view.change) }
        assertTrue(view.hasChanged("/d/a", before))
        assertTrue(view.hasChanged("/dd/a", before))
        assertFalse(view.hasChanged("/dd/a", view.change))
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
        for (path in listOf("/", "/a", "/a/b")) assertTrue(path.isIn("/"), path)
    }
}
