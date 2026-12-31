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

    /** The server says that a file has these [attributes], or that there is none. */
    private fun find(attributes: Attributes?) = {
        searches++
        Found(attributes, now)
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
                Found(old, now)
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
        val missing = find(null)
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

    /** To set its date, a program can first open it, and then the server is asked. */
    @Test
    fun `a file that we have changed is new for a second, whatever the server says about it`() {
        assertFalse(view.isJustChanged("/a"))
        view.tell("/a", find(old))
        assertFalse(view.isJustChanged("/a"))
        view.changed("/a", new)
        pass(Duration.ofMillis(100))
        view.tell("/a", find(new))
        pass(Duration.ofMillis(100))
        view.checkOpened("/a") { find(new)() }
        assertTrue(view.isJustChanged("/a"))
        pass(Duration.ofMillis(800))
        assertFalse(view.isJustChanged("/a"))
        view.changed("/a", old)
        view.gone("/a")
        assertFalse(view.isJustChanged("/a"))
    }

    @Test
    fun `the kernel looks again if it has the wrong size or time`() {
        assertStale { view.requireTold("/a") }
        pass(Duration.ofSeconds(3))
        view.find("/a", find(old))
        assertStale { view.requireTold("/a") }
        view.tell("/a", find(old))
        repeat(2) {
            view.requireTold("/a")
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
        assertStale { view.requireTold("/a") }
        view.tell("/a", find(new))
        view.changed("/a", old)
        pass(Duration.ofMillis(500))
        view.requireTold("/a")
        var opened = view.checkOpened("/a") { told -> find(new).also { assertNull(told) }() }
        assertEquals(new to false, opened.attributes to opened.isTold)
        view.tell("/a", find(new))
        pass(Duration.ofMillis(500))
        opened = view.checkOpened("/a") { told -> find(old).also { assertEquals(new, told) }() }
        assertEquals(old to false, opened.attributes to opened.isTold)
        assertFalse(view.hasSize("/a", 0), "the kernel has another size")
        // It is replaced by another file while the kernel looks for it.
        view.gone("/a")
        view.requireTold("/a")
        opened = view.checkOpened("/a") { find(new)() }
        assertEquals(new to false, opened.attributes to opened.isTold)
        pass(Duration.ofSeconds(3))
        view.changed("/a")
        assertStale { view.requireTold("/a") }
    }

    /** Several programs do that at the same time, with the old name that libfuse has given to a file. */
    @Test
    fun `a file that the kernel has not looked for again is not opened`() {
        repeat(3) { assertStale { view.requireTold("/.fuse_hidden1") } }
    }

    /** Without its name, the kernel cannot look for it again. It only opens it again at once, for the same thread. */
    @Test
    fun `a file that is opened without its name is refused only once`() {
        for (first in listOf(1, 2)) assertStale { view.requireTold("/a", first) }
        for (second in listOf(1, 2)) {
            view.requireTold("/a", second)
            val opened = view.checkOpened("/a", caller = second) { told -> find(old).also { assertNull(told) }() }
            assertEquals(old to false, opened.attributes to opened.isTold)
        }
        assertStale { view.requireTold("/a", 3) }
        pass(Duration.ofSeconds(3))
        repeat(2) { assertStale { view.requireTold("/a", KernelView.UNKNOWN) } }
        assertStale { view.requireTold("/a", 1) }
        // The kernel knows an older version.
        view.tell("/b", find(old))
        pass(Duration.ofMillis(100))
        assertStale { view.checkOpened("/b", caller = 1) { find(new)() } }
        assertFalse(view.checkOpened("/b", caller = 1) { find(new)() }.isTold)
    }

    /** To replace an open file, libfuse moves it away first. */
    @Test
    fun `the kernel looks again if a file has gone`() {
        view.tell("/a", find(old))
        pass(Duration.ofMillis(100))
        for (needsSize in listOf(true, false)) {
            assertStale { view.checkOpened("/a", needsSize) { find(null)() } }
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
            Found(if (searches == 1) old else new, now)
        }
        assertEquals(new, found)
        // If it is changed all the time, there is an answer nevertheless, but nothing remembers it.
        view.find("/b") { Found(old, now).also { view.changed("/b") } }
        assertEquals(new, view.find("/b", find(new)))
        // Other files do not matter.
        view.find("/c") { Found(old, now).also { view.changed("/b") } }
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
    fun `what the kernel has from a list is enough to open a file`() {
        view.toldInList("/a", Found(old, now), view.change)
        assertEquals(old, view.known("/a"))
        assertEquals(false, view.isFolder("/a"))
        assertTrue(view.hasSize("/a", 5))
        view.requireTold("/a")
        pass(Duration.ofMillis(100))
        val opened = view.checkOpened("/a") { told -> find(old).also { assertEquals(old, told) }() }
        assertTrue(opened.isTold)
    }

    /** With an older list, the file would go back to how it was, and the kernel would cut it off there. */
    @Test
    fun `a list has nothing new about files that we know something newer about`() {
        /** Whether something is known that is newer than a list for which we asked before this [action]. */
        fun isKnown(path: String, action: () -> Unit): Boolean {
            pass(Duration.ofMillis(100))
            val change = view.change
            val time = now
            pass(Duration.ofMillis(1))
            action()
            val hasNews = view.hasNews(path, change, time)
            val before = view.known(path)
            view.toldInList(path, Found(Attributes(size = 99), time), change)
            // Nobody knows whether the kernel uses that, so it has to ask before it opens the file.
            assertEquals(hasNews, !view.hasSize(path, 99))
            if (hasNews) assertEquals(before, view.known(path)) else assertEquals(99, view.known(path)?.size)
            return hasNews
        }
        assertFalse(isKnown("/a") { })
        assertTrue(isKnown("/a") { view.tell("/a", find(old)) })
        assertFalse(isKnown("/a") { view.tell("/b", find(old)) }, "that was before the list")
        assertTrue(isKnown("/a") { view.changed("/a") })
        assertTrue(isKnown("/d/a") { view.gone("/d") })
        assertTrue(isKnown("/a") { view.toldInList("/a", Found(old, now), view.change) }, "from a newer list")
        val time = now
        pass(Duration.ofMillis(1))
        assertFalse(isKnown("/a") { view.toldInList("/a", Found(old, time), view.change) }, "from an older one")
    }

    /** Between the question to the server and its answer, another program can have asked for the same file. */
    @Test
    fun `an answer that is older than the last one is not used`() {
        val time = now
        pass(Duration.ofMillis(1))
        view.tell("/a", find(new))
        pass(Duration.ofMillis(100))
        val found = view.tell("/a") { if (searches++ == 1) Found(old, time) else Found(new, now) }
        assertEquals(new, found)
        assertEquals(3, searches)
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
        // The list of a folder is another one then, and also when that was modified.
        for ((path, isChanged) in listOf("/d" to true, "/" to true, "/d/a" to true, "/d/b" to false, "/e" to false)) {
            assertEquals(isChanged, view.hasChangedIn(path, before), path)
            assertFalse(view.hasChangedIn(path, view.change), path)
        }
    }

    /** If a folder is moved away and another one takes its place, everything in it can be different. */
    @Test
    fun `what is in a folder that we have moved has changed too`() {
        view.changed("/d/a")
        val before = view.change
        view.gone("/d")
        for (path in listOf("/d/a", "/d/e/f")) assertTrue(view.hasChanged(path, before), path)
        assertFalse(view.hasChanged("/dd/a", before))
        // A large folder does not matter, but after many more changes, this one is forgotten, and nothing is certain.
        repeat(5000) { view.toldInList("/x/$it", Found(old, now), view.change) }
        assertFalse(view.hasChanged("/dd/a", before))
        repeat(4096) { view.changed("/x/$it") }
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
