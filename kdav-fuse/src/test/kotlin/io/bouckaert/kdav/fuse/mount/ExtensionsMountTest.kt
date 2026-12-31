package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.compression.Coding
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What also works if the client may use what is not in an RFC, mostly the extensions of kdav. */
abstract class ExtensionsMountTest(codings: List<Coding>) : MountTest(codings, isVanilla = false) {
    @Test
    fun `a file can be made executable, and its other permissions stay as they are`() {
        assertEquals("yes", shell("printf '#!/bin/sh\\necho yes' > a; chmod +x a; ./a"))
        assertTrue(Files.isExecutable(directory.resolve("a")))
        assertEquals("644", shell("chmod 644 a; stat -c %a a"))
        assertEquals("644", shell("chmod 600 a; stat -c %a a"))
        assertEquals("755", shell("chmod 700 a; stat -c %a a"))
        assertEquals("", shell("mkdir d; chmod 755 d; chown \$(id -u):\$(id -g) a; chgrp \$(id -g) a"))
        assertEquals("755", shell("chmod 700 d; stat -c %a d"))
        assertContains(shell("chown 12345 a"), "chown")
        assertContains(shell("chgrp 12345 a"), "chgrp")
    }

    @Test
    fun `times can be set, but only for files`() {
        assertEquals("1000000000", shell("touch a; touch -d @1000000000 a; stat -c %Y a"))
        assertEquals("1000000000", shell("touch -a a; stat -c %Y a"))
        assertTrue(shell("touch a; stat -c %Y a").toLong() > 1_000_000_000)
        assertContains(shell("mkdir d; touch d"), "touch")
    }

    @Test
    fun `times are exact`() {
        val time = Instant.ofEpochSecond(1_000_000_000, 123_456_789)
        shell("touch a; touch -d @1000000000.123456789 a; cp -p a b; echo x > c; mkdir d")
        for (root in listOf(folder, directory)) {
            for (name in listOf("a", "b")) assertEquals(time, root.modified(name), "$root $name")
        }
        // What the kernel is told of a change has to be what it finds later.
        val made = listOf("c", "d").map { folder.modified(it) }
        assertEquals(made, listOf("c", "d").map { directory.modified(it) })
        forgetAll()
        shell("ls -la")
        assertEquals(made, listOf("c", "d").map { folder.modified(it) })
    }

    @Test
    fun `times stay exact after that of a link is set`() {
        val time = Instant.ofEpochSecond(1_000_000_000, 123_456_789)
        shell("ln -s a link; touch -h -d @1000000000.5 link; touch a; touch -d @1000000000.123456789 a")
        for (root in listOf(folder, directory)) assertEquals(time, root.modified("a"), "$root")
    }

    private fun Path.modified(name: String) = resolve(name).getLastModifiedTime().toInstant()

    @Test
    fun `the date is sent with the content`() {
        val requests = server.requestsOf { assertEquals("", shellInNoTime("cp -p /etc/hostname a")) }
        assertEquals(listOf("PUT /a", "PATCH /a"), requests.filter { !it.startsWith("PROPFIND") })
    }

    /** The kernel has forgotten the folders after a second, and wants to know each of them again. */
    @Test
    fun `a program that uses a file again waits for the folders only once`() {
        directory.resolve("a/b/c/d").createDirectories().resolve("file").writeText("hello")
        assertEquals("hello", shellInNoTime("cat a/b/c/d/file"))
        forgetAll()
        // The kernel still has the content.
        val requests = server.requestsOf { assertEquals("hello", shellInNoTime("cat a/b/c/d/file")) }
        assertEquals(listOf("PROPFIND /a/b/c/d/"), requests)
    }

    /**
     * For each folder, it wants to know how much room there is and whether there is a trash, and then what is in it. It
     * also counts what is in the folders in it, from the last one to the first.
     */
    @Test
    fun `GNOME Files does not wait long for a folder`() {
        for (folder in 1..3) for (inner in 1..9) directory.resolve("d/$folder/$inner/x").createDirectories()
        val script = """
            |import os, sys
            |folder = sys.argv[1]
            |os.stat(folder), os.statvfs(folder)
            |assert not os.path.exists(folder + \"/.Trash\") and not os.path.exists(folder + \"/.Trash-1000\")
            |for name in sorted(os.listdir(folder), reverse=True): os.listdir(folder + \"/\" + name)
        """.trimMargin()
        fun requestsOf(path: String): List<String> {
            forgetAll()
            return server.requestsOf { assertEquals("", shell("python3 -c \"$script\" $folder/$path")) }
        }
        for (path in listOf("d/2", "d/2/9", "d/3")) {
            val requests = requestsOf(path)
            assertTrue(requests.none { "Trash" in it }, "$requests")
            // For the folders on the way, what is in there, and a few that it could have needed.
            assertTrue(requests.size <= if (path == "d/2/9") 5 else 8, "$path: $requests")
        }
    }
}
