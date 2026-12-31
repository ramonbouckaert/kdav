package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.compression.Coding
import java.nio.file.attribute.FileTime
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * With `--vanilla`, and a real kdav that offers all of its extensions. Everything has to work without them, but no
 * request can set a date or make a file executable then.
 */
class VanillaMountTest : MountTest(Coding.available, isVanilla = true) {
    private val date = FileTime.fromMillis(1_600_000_000_000)

    /** What Linux says if a program does this. The words in which other programs say that are not always the same. */
    private fun errorOf(call: String) = shell(
        "python3 -c \"import errno, os\ntry: $call\nexcept OSError as e: print(errno.errorcode[e.errno])\"",
    )

    /** Programs like rsync and tar would otherwise believe that a file has the date of the original. */
    @Test
    fun `a program is told that it cannot set a date`() {
        val old = directory.resolve("old").apply {
            writeText("old")
            setLastModifiedTime(date)
        }
        assertEquals("EPERM", errorOf("os.utime('old')"))
        assertEquals("EPERM", errorOf("os.utime('old', (0, 1000000000))"))
        assertEquals(date, old.getLastModifiedTime())
        assertContains(shell("cp -p old new"), "cp: ")
        assertEquals("old", directory.resolve("new").readText())
    }

    /** That has the right date without a request for it. */
    @Test
    fun `a file that is new can be touched`() {
        assertEquals("", shellInNoTime("touch new; echo hello > other; touch other"))
        assertEquals("", shell("echo hello > other; sleep 0.1; touch other"), "It is opened with a new answer")
        assertEquals("", directory.resolve("new").readText())
        assertTrue(shell("stat -c %Y new").toLong() > date.toInstant().epochSecond)
        forgetAll()
        assertEquals("EPERM", errorOf("os.utime('new')"), "It is not new anymore")
    }

    /** As with `chmod 600`, an error would keep programs from copying anything. */
    @Test
    fun `nothing is executable, but that is no error`() {
        val script = "import os; os.close(os.open('b', os.O_CREAT | os.O_WRONLY, 0o755))"
        assertEquals("", shell("echo a > a; chmod +x a; python3 -c \"$script\""))
        for (name in listOf("a", "b")) {
            assertEquals("no", shell("test -x $name || echo no"))
            assertFalse(directory.resolve(name).toFile().canExecute())
        }
    }

    /** There are few servers that have links. */
    @Test
    fun `a server can have no links`() {
        server.intercept = { if (it.startsWith("MKREDIRECTREF")) 501 else null }
        assertEquals("EPERM", errorOf("os.symlink('old', 'link')"))
        assertEquals("", shell("ls"))
    }
}
