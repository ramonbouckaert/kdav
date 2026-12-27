package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.file.RemoteFiles
import kotlin.io.path.createFile
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertTrue

/** WebDAV locks (RFC 4918 section 6), which are optional for clients. */
class LockTest {
    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4918.html#section-6):
     *
     * > The ability to lock a resource provides a mechanism for serializing access to that resource. Using a lock, an
     * > authoring client can provide a reasonable guarantee that another principal will not modify a resource while it
     * > is being edited. In this way, a client can prevent the "lost update" problem.
     *
     * If the client did this, it would lock a file as long as a program has it open for writing.
     */
    @Ignore(
        "The RFC does not ask clients to use locks. On a disk, a program that opens a file does not keep others from " +
            "changing it, and programs rely on that: a log is read and moved away while it is written. If kdav-fuse " +
            "locked files, those would be errors on other computers, for up to the timeout of the lock if this one " +
            "is switched off. Programs can lock files themselves with flock and fcntl, and the kernel takes care of " +
            "these among the programs of this computer. To have them on the server too, kdav-fuse would have to " +
            "renew locks for as long as a program holds them, and there is nothing in WebDAV for waiting until a " +
            "lock is free, or for locking a part of a file.",
    )
    @Test
    fun `6 a file is locked while a program writes to it`() = TestServer().use {
        it.directory.resolve("a").createFile()
        val files = RemoteFiles(it.client())
        assertTrue("LOCK /a" in it.requestsOf { files.close(files.open("/a", isWritable = true)) })
    }
}
