package io.bouckaert.kdav.fuse.mount

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeTest {
    @Test
    fun `libfuse is found without its packages for developers`() {
        val path = Path.of(assertNotNull(findLibfuse()))
        assertTrue(path.isAbsolute)
        assertTrue(Files.isRegularFile(path), "$path")
        assertEquals(path.toString(), findLibfuse(listOf("libnothing.so.1", path.fileName.toString())))
    }

    @Test
    fun `it can also be missing`() = assertNull(findLibfuse(listOf("libnothing.so.1")))

    @Test
    fun `the files belong to whoever runs this`() {
        val identity = Identity.current()
        assertEquals(Files.getAttribute(Path.of("/proc/self"), "unix:uid"), identity.uid)
        assertEquals(Files.getAttribute(Path.of("/proc/self"), "unix:gid"), identity.gid)
        assertTrue(identity.umask in 0..0x1ff)
    }
}
