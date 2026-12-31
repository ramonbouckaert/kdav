package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.RemoteFiles
import org.cryptomator.jfuse.api.Fuse
import org.cryptomator.jfuse.api.FuseConnInfo
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** What the kernel does not let ordinary programs do. */
class KdavOperationsTest {
    private var response = FakeServer.found("/a")
    private val server = FakeServer { _, output ->
        output.write(FakeServer.text(response))
        true
    }
    private val output = ByteArrayOutputStream()
    private val errno = Fuse.builder().errno()
    private val operations = KdavOperations(
        errno, RemoteFiles(WebDavClient(server.url)), Identity(uid = 5, gid = 6, umask = 0), Log(PrintStream(output)),
        caller = { 0 },
    )

    @AfterTest
    fun cleanUp() = server.close()

    @Test
    fun `a file belongs to whoever has mounted it`() {
        assertEquals(0, operations.chown("/a", 5, 6, null))
        assertEquals(0, operations.chown("/a", -1, -1, null))
        assertEquals(-EPERM, operations.chown("/a", 6, -1, null))
        assertEquals(-EPERM, operations.chown("/a", 5, 5, null))
        assertEquals(emptyList(), server.requests)
    }

    @Test
    fun `only a link leads somewhere`() =
        assertEquals(-errno.einval(), operations.readlink("/a", ByteBuffer.allocate(5), 5))

    @Test
    fun `files cannot be exchanged`() = assertEquals(-errno.einval(), operations.rename("/a", "/b", 2))

    @Test
    fun `only what a program cannot understand is in the log`() {
        response = "HTTP/1.1 404 Not Found\nContent-Length: 0\n\n"
        assertEquals(-errno.enoent(), operations.rmdir("/a"))
        assertEquals("", output.toString())
        response = "HTTP/1.1 500 Internal Server Error\nContent-Length: 0\n\n"
        assertEquals(-errno.eio(), operations.rmdir("/a"))
        assertContains(output.toString(), "/a: ${server.url}/a/ PROPFIND: 500")
        response = "HTTP/1.1 504 Gateway Timeout\nContent-Length: 0\n\n"
        assertEquals(-ETIMEDOUT, operations.rmdir("/a"))
        assertContains(output.toString(), ": 504")
        assertEquals(errno, operations.errno())
    }

    @Test
    fun `an older libfuse is also told to give the kernel all attributes`() {
        var want = -1
        val types = arrayOf(FuseConnInfo::class.java)
        val connection = Proxy.newProxyInstance(javaClass.classLoader, types) { _, method, arguments ->
            when (method.name) {
                "want" -> want
                "setWant" -> want = arguments[0] as Int
                else -> throw UnsupportedOperationException()
            }
        } as FuseConnInfo
        operations.init(connection, null)
        assertEquals(FuseConnInfo.FUSE_CAP_READDIRPLUS_AUTO, want.inv())
    }

    private companion object {
        const val EPERM = 1
        const val ETIMEDOUT = 110
    }
}
