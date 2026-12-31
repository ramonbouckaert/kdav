package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.file.KernelView
import io.bouckaert.kdav.fuse.file.RemoteFiles
import io.bouckaert.kdav.fuse.shell
import java.io.IOException
import java.io.RandomAccessFile
import java.io.SyncFailedException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** Programs use the files through the kernel, like all others. It must not matter which [codings] the client knows. */
abstract class MountTest(codings: List<Coding>) {
    @TempDir
    lateinit var folder: Path

    private val server = TestServer()
    private val client = server.client(codings)
    private val identity = Identity(uid = Identity.current().uid, gid = Identity.current().gid, umask = 0x12)

    /** How much our clock is ahead of the real one. With this, no test has to wait until lists are too old. */
    @Volatile
    private var ahead = 0L

    /** What our clock says while it nearly stands still. It must still show what came first. */
    @Volatile
    private var still: AtomicLong? = null
    private val now = { still?.incrementAndGet() ?: (System.nanoTime() + ahead) }

    /** What other computers change in here is not in our lists, so those are too old whenever a test uses this. */
    private val directory: Path get() = server.directory.also { forgetLists() }
    private val mount = Mount(RemoteFiles(client, KernelView(now), now = now), identity)

    @BeforeTest
    fun setUp() = mount.start(folder, server.url.toString())

    @AfterTest
    fun cleanUp() {
        server.intercept = { null }
        mount.close()
        client.close()
        server.close()
    }

    private fun shell(script: String) = folder.shell(script)

    /**
     * Like [shell], but for our clock this takes nearly no time. If this computer is busy, some lists take long, and
     * then it can be right to ask for a file alone.
     */
    private fun shellInNoTime(script: String): String {
        still = AtomicLong(now())
        return try {
            shell(script)
        } finally {
            still = null
        }
    }

    /** Lists are too old after this, but not what the kernel knows. */
    private fun forgetLists() {
        server.awaitLists()
        ahead += Duration.ofSeconds(2).toNanos()
    }

    /** The kernel does not know anything after this either. */
    private fun forgetAll() {
        Thread.sleep(1100)
        forgetLists() // only now, because other programs on this computer can look at the first folder at any time
    }

    @Test
    fun `it is a file system of its own`() {
        assertEquals("${server.url} fuse.kdav", shell("findmnt -n -o SOURCE,FSTYPE --target . | tr -s ' '"))
        assertEquals("4096 255", shell("stat -f -c '%S %l' ."))
        assertTrue(shell("df --output=avail -B1 . | tail -1").toLong() > 0)
    }

    @Test
    fun `files are made, read, moved and deleted`() {
        assertEquals("hello", shell("mkdir d; echo hello > d/a; cat d/a"))
        assertEquals("hello\n", directory.resolve("d/a").readText())
        assertEquals("d/b", shell("mv d/a d/b; find -type f | cut -c3-"))
        assertContains(shell("rmdir d"), "not empty")
        assertEquals("", shell("rm d/b; rmdir d; ls -A"))
        assertContains(shell("cat x"), "No such file")
        assertEquals("a b\nä\uD83D\uDE00", shell("touch 'a b' 'ä\uD83D\uDE00'; ls"))
    }

    @Test
    fun `any content is the same afterwards`() {
        val content = Random(1).nextBytes((5 shl 20) + 123)
        directory.resolve("a").writeBytes(content)
        assertEquals("", shell("cp a b; cmp a b; dd if=b of=c bs=1000 status=none; cmp a c"))
        assertContentEquals(content, directory.resolve("c").readBytes())
        assertContentEquals(content, folder.resolve("b").readBytes())
    }

    @Test
    fun `a program sees attributes that make sense`() {
        directory.resolve("a").writeText("hello")
        directory.resolve("d").createDirectory()
        shell("touch -d @1000000000 a; ln -s a link")
        assertEquals("regular file 644 5 1000000000 1 1", shell("stat -c '%F %a %s %Y %h %b' a"))
        assertEquals("directory 755", shell("stat -c '%F %a' d"))
        assertEquals("symbolic link 777 1 a", shell("stat -c '%F %a %s' link; readlink link").replace('\n', ' '))
        assertEquals("hello", shell("cat link"))
        assertEquals(shell("id -u; id -g"), shell("stat -c %u a; stat -c %g a"))
    }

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
    fun `a file can have any size`() {
        assertEquals("he", shell("printf hello > a; truncate -s 2 a; cat a"))
        assertEquals("6865000000", shell("truncate -s 5 a; od -An -tx1 a | tr -d ' '"))
        assertEquals("0", shell(": > a; stat -c %s a"))
        assertEquals("xyz", shell("exec 3<> a; printf xyz >&3; cat a"))
    }

    @Test
    fun `a program can use a file that it has deleted`() {
        val script = "echo -n hello > a; exec 3<>a; rm a; cat <&3; echo -n ' world' >&3; cat /dev/fd/3 | tail -c 6"
        assertEquals("hello world", shell(script))
        assertEquals("", shell("ls -A"))
    }

    @Test
    fun `a file is replaced only if that is wanted`() {
        assertEquals("a", shell("echo a > a; echo b > b; mv -f a b; cat b"))
        assertContains(shell("echo c > c; mv --exchange b c"), "mv")
        assertEquals("a\nc", shell("mv -n b c 2>/dev/null; cat b c"))
    }

    @Test
    fun `a folder with many files is complete`() {
        val names = (1..3000).map { "file with a name that is not short $it" }
        for (name in names) directory.resolve(name).createFile()
        directory.resolve("d").createDirectory()
        assertEquals((names + "d").toSet(), folder.listDirectoryEntries().map { it.name }.toSet())
        assertEquals(". ..", shell("ls -a -U | grep '^\\.' | sort | tr '\\n' ' '"))
    }

    @Test
    fun `a program gets the first names of a large folder while the rest is on its way`() {
        // Other programs on this computer can look at the first folder as soon as it is there.
        val large = directory.resolve("d").createDirectory()
        val names = (1..1200).map { "file $it" }
        for (name in names) large.resolve(name).createFile()
        forgetLists()
        val goesOn = CountDownLatch(1)
        var hasWaited = false
        server.beforeMore = { hasWaited = !goesOn.await(20, TimeUnit.SECONDS) || hasWaited }
        Files.newDirectoryStream(folder.resolve("d")).use { list ->
            val files = list.iterator()
            val first = files.next().name
            goesOn.countDown()
            assertEquals(names.toSet(), files.asSequence().map { it.name }.toSet() + first)
        }
        assertFalse(hasWaited, "there was nothing before the end")
    }

    @Test
    fun `a program is told if the rest of a large folder is lost`() {
        val large = directory.resolve("d").createDirectory()
        repeat(1200) { large.resolve("file $it").createFile() }
        forgetLists()
        server.beforeMore = { error("The disk is gone") }
        val found = mutableListOf<Path>()
        Files.newDirectoryStream(folder.resolve("d")).use { list ->
            assertFailsWith<DirectoryIteratorException> { list.forEach(found::add) }
        }
        assertTrue(found.size in 1..<1200, "${found.size}")
        assertContains(shell("ls d"), "Input/output error")
    }

    @Test
    fun `reading a folder needs no requests for its files`() {
        repeat(2000) { directory.resolve("file $it").createFile() }
        val requests = server.requestsOf { assertEquals("2001", shell("ls -l | wc -l")) }
        // The kernel keeps attributes only for a second, which can be too short if the computer is busy.
        assertTrue(requests.size < 200, "${requests.size}")
    }

    /** The list is from before the change, and with it, the kernel gets the attributes of all files. */
    @Test
    fun `a file has its new size if it is written while a program reads the folder`() {
        repeat(1000) { directory.resolve("file $it").createFile() }
        // The kernel gets the last ones long after the first.
        val (written, open) = folder.listDirectoryEntries().takeLast(2)
        Files.newDirectoryStream(folder).use { list ->
            val files = list.iterator().apply { next() }
            written.writeText("hello")
            FileChannel.open(open, WRITE).use {
                it.write(ByteBuffer.wrap("hello".toByteArray()))
                assertEquals(999, files.asSequence().count())
                assertEquals(listOf(5L, 5L), listOf(written.fileSize(), open.fileSize()))
            }
        }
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

    @Test
    fun `programs cause no more requests than they have to`() {
        val folders = listOf("PROPFIND /", "PROPFIND /d", "PROPFIND /d/")
        // Each time, the kernel has forgotten everything.
        fun requestsOf(script: String): List<String> {
            forgetAll()
            return server.requestsOf { assertEquals("", shellInNoTime("cd d; $script")) }.filter { it !in folders }
        }
        directory.resolve("d").createDirectory().resolve("a").writeText("a")
        assertEquals(listOf("MOVE /d/a"), requestsOf("mv a b"))
        val copied = listOf("PUT /d/c", "PATCH /d/c")
        assertEquals(copied, requestsOf("cp /etc/hostname c"), "a new file")
        assertEquals(copied, requestsOf("cp /etc/hostname c"), "a file that there was")
        assertEquals(copied, requestsOf("cp -p /etc/hostname c"), "the date is sent with the content")
        assertEquals(listOf("MKCOL /d/n/"), requestsOf("mkdir n"))
        assertEquals(listOf("PROPFIND /d/n/", "PROPFIND /d/n/", "DELETE /d/n/"), requestsOf("rmdir n"))
        directory.resolve("d/n").createDirectory()
        val read = requestsOf("echo x > new; cat new > /dev/null").dropWhile { it != "PATCH /d/new" }
        // If this computer is busy, it takes so long until the file is opened that we have to ask for it again.
        assertEquals(listOf("PATCH /d/new", "GET /d/new"), read - "PROPFIND /d/new")
    }

    /** The size that the kernel knows is always wrong then, and it looks for the file again only once. */
    @Test
    fun `several programs can open a file while all of them change it`() {
        val script = """
            |import threading
            |def add(number):
            |    for line in range(20):
            |        with open(\"log\", \"a\") as file: file.write(f\"{number} {line}\\n\")
            |        with open(\"log\") as file: assert f\"{number} {line}\\n\" in file.readlines()
            |threads = [threading.Thread(target=add, args=(number,)) for number in range(5)]
            |for thread in threads: thread.start()
            |for thread in threads: thread.join()
        """.trimMargin()
        assertEquals("", shell("python3 -c \"$script\""))
        val lines = (0..<5).flatMap { number -> (0..<20).map { "$number $it" } }
        assertEquals(lines.sorted(), directory.resolve("log").readText().trim().lines().sorted())
    }

    /** If a program may not execute a file, the kernel does not believe what it has just got. It also forgets that. */
    @Test
    fun `programs can ask what they may do with every file`() {
        repeat(150) { directory.resolve("$it").writeText("a") }
        val script = """
            |import os, time
            |for name in os.listdir():
            |    assert os.stat(name).st_size == 1 and not os.access(name, os.X_OK)
            |    time.sleep(0.01)
        """.trimMargin()
        val requests = server.requestsOf { assertEquals("", shell("python3 -c \"$script\"")) }
        assertTrue(requests.size < 10, "$requests")
    }

    @Test
    fun `what was read once is not read again`() {
        directory.resolve("a").writeBytes(ByteArray(100_000))
        shell("cat a")
        assertEquals(emptyList(), server.requestsOf { shell("cat a; cat a") }.filter { it.startsWith("GET") })
        directory.resolve("a").writeText("new")
        forgetAll()
        assertEquals("new", shell("cat a"))
    }

    @Test
    fun `a file with another size than the kernel knows is not cut off`() {
        directory.resolve("a").writeText("1")
        assertEquals("1", shell("cat a"))
        directory.resolve("a").writeText("one, two, three")
        assertEquals("one, two, three", shell("cat a"))
    }

    /**
     * GNOME Files makes thumbnails in a sandbox, in which only that one file is mounted. The kernel then opens it
     * without its name, like here, and cannot look for it again.
     */
    @Test
    fun `a file can be opened without its name`() {
        repeat(1500) { directory.resolve("$it").writeText("$it") }
        val script = """
            |import os, sys
            |def text(place):
            |    with open(f'/proc/self/fd/{place}') as file: return file.read()
            |places = {name: os.open(name, os.O_PATH) for name in os.listdir() if int(name) % 50 == 0}
            |assert len(places) == 30 and all(text(place) == name for name, place in places.items())
            |with open(sys.argv[1] + '/0', 'w') as file: file.write('another one')
            |assert text(places['0']) == 'another one'
        """.trimMargin()
        assertEquals("", shell("ls -l > /dev/null; python3 -c \"$script\" $directory"))
    }

    @Test
    fun `several programs can add to a file`() {
        directory.resolve("log").writeText("0\n")
        val channel = FileChannel.open(folder.resolve("log"), WRITE, APPEND)
        channel.use {
            Files.writeString(directory.resolve("log"), "server\n", APPEND)
            it.write(ByteBuffer.wrap("here\n".toByteArray()))
        }
        assertEquals("0\nserver\nhere\nshell", shell("echo shell >> log; cat log"))
    }

    /** The kernel writes this when it wants to, through any of the open files. */
    @Test
    fun `a file can be changed in memory`() {
        val script = """
            |import mmap
            |with open('a', 'r+b') as file, mmap.mmap(file.fileno(), 0) as memory, open('a', 'ab'):
            |    memory[1:3] = b'EL'
            |    memory.flush()
        """.trimMargin()
        directory.resolve("a").writeText("hello")
        assertEquals("", shell("python3 -c \"$script\""))
        assertEquals("hELlo", directory.resolve("a").readText())
    }

    @Test
    fun `a program is told if the server has no room`() {
        server.intercept = { if (it.startsWith("PATCH")) 507 else null }
        assertContains(shell("cp /etc/hostname a"), "No space left")
        RandomAccessFile(folder.resolve("b").toFile(), "rw").use {
            it.write(1)
            assertFailsWith<SyncFailedException> { it.fd.sync() }
        }
    }

    @Test
    fun `names that are not UTF-8 are refused, because they could be mixed up`() {
        assertContains(shell("echo a > \$'\\xff'"), "Invalid or incomplete multibyte")
        assertContains(shell("ln -s \$'\\xff' a"), "a")
        assertContains(shell("echo a > a; mv a \$'\\xff'"), "mv")
        assertEquals("a", shell("ls"))
    }

    @Test
    fun `links that the server cannot have are refused`() {
        assertContains(shell("ln -s /etc x"), "ln")
        assertEquals("", shell("ls"))
        assertFailsWith<FileSystemException> { Files.createSymbolicLink(folder.resolve("x"), Path.of("/etc")) }
    }

    @Test
    fun `a long target fits`() {
        val target = "a/".repeat(500) + "b"
        shell("ln -s '$target' link")
        assertEquals(target, Files.readSymbolicLink(folder.resolve("link")).toString())
    }

    @Test
    fun `what a program has written is there after the end`() {
        val channel = FileChannel.open(folder.resolve("a"), WRITE, CREATE)
        channel.write(ByteBuffer.wrap("hello".toByteArray()))
        mount.close()
        assertEquals("hello", directory.resolve("a").readText())
        assertFalse(Files.exists(folder.resolve("a")))
        assertFailsWith<IOException> { channel.use { it.write(ByteBuffer.wrap("!".toByteArray())) } }
    }

    @Test
    fun `a moved file is where it should be`() {
        folder.resolve("d").createDirectory()
        folder.resolve("a").writeText("hello")
        folder.resolve("a").moveTo(folder.resolve("d/b"))
        assertEquals("hello", folder.resolve("d/b").readText())
        assertEquals(listOf("d"), folder.listDirectoryEntries().map { it.name })
    }
}
