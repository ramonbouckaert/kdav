package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.RemoteFiles
import io.bouckaert.kdav.fuse.shell
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What programs see with `--vanilla`, where no request can set a date or make a file executable. */
class VanillaTest {
    @TempDir
    lateinit var folder: Path

    private val server = TestServer()
    private val directory = server.directory
    private val client = WebDavClient(server.url, isVanilla = true).apply { assertTrue(learnFeatures()) }
    private val mount = Mount(RemoteFiles(client))
    private val date = FileTime.from(Instant.ofEpochSecond(1_600_000_000))

    @BeforeTest
    fun setUp() {
        // Before anybody has a list in which it is missing.
        directory.resolve("old").run {
            writeText("old")
            setLastModifiedTime(date)
        }
        mount.start(folder, server.url.toString())
    }

    @AfterTest
    fun cleanUp() {
        mount.close()
        client.close()
        server.close()
    }

    private fun shell(script: String) = folder.shell(script)

    /** What Linux says if a program does this. The words in which other programs say that are not always the same. */
    private fun errorOf(call: String) = shell(
        "python3 -c \"import errno, os\ntry: $call\nexcept OSError as e: print(errno.errorcode[e.errno])\"",
    )

    @Test
    fun `everything else works`() {
        assertEquals("hello", shell("mkdir -p d/e; echo hello > d/e/a; cat d/e/a"))
        assertEquals("d d/b d/link", shell("mv d/e/a d/b; ln -s b d/link; rmdir d/e; find d | sort | xargs"))
        assertEquals("hello", shell("cat d/link"))
        assertEquals("old", shell("rm -r d; ls -A"))
        assertTrue(shell("df --output=avail -B1 . | tail -1").toLong() > 0)
    }

    /** Programs like rsync and tar would otherwise believe that a file has the date of the original. */
    @Test
    fun `a program is told that it cannot set a date`() {
        assertEquals("EPERM", errorOf("os.utime('old')"))
        assertEquals("EPERM", errorOf("os.utime('old', (0, 1000000000))"))
        assertEquals(date, directory.resolve("old").getLastModifiedTime())
        assertContains(shell("cp -p old new"), "cp: ")
        assertEquals("old", directory.resolve("new").readText())
    }

    /** That has the right date without a request for it. */
    @Test
    fun `a file that is new can be touched`() {
        assertEquals("", shell("touch new; echo hello > other; touch other"))
        assertEquals("", directory.resolve("new").readText())
        assertTrue(shell("stat -c %Y new").toLong() > date.toInstant().epochSecond)
        Thread.sleep(1100)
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
        assertEquals("old", shell("ls"))
    }
}
