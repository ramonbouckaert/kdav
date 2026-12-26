package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.withTestDirectory
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeCallsTest {
    private val value = "x".toByteArray()

    @Test
    fun `an attribute can be replaced and removed`() = withTestDirectory { directory ->
        val file = directory.resolve("a").apply { writeText("x") }
        for (size in listOf(1, 5000)) { // the second is more than fits at first
            val value = ByteArray(size) { it.toByte() }
            assertTrue(NativeCalls.replaceAttribute(file, "user.x", value))
            assertContentEquals(value, NativeCalls.attribute(file, "user.x"))
        }
        repeat(2) { assertTrue(NativeCalls.replaceAttribute(file, "user.x", null)) }
        assertNull(NativeCalls.attribute(file, "user.x"))
    }

    @Test
    fun `failures are the exceptions that Java has for them`() = withTestDirectory { directory ->
        val missing = directory.resolve("missing")
        assertFailsWith<NoSuchFileException> { NativeCalls.attribute(missing, "user.x") }
        for (value in listOf(value, null)) {
            assertFailsWith<NoSuchFileException> { NativeCalls.replaceAttribute(missing, "user.x", value) }
        }
        // Only root may change this file.
        val acl = PosixAcl.ofMode("644".toInt(8)).toByteArray()
        for ((name, value) in listOf("user.x" to value, "system.posix_acl_access" to acl)) {
            assertFailsWith<AccessDeniedException>(name) {
                NativeCalls.replaceAttribute(Path.of("/etc/passwd"), name, value)
            }
        }
        val file = directory.resolve("a").apply { writeText("x") }
        val failure = assertFailsWith<FileSystemException> {
            NativeCalls.replaceAttribute(file, "user." + "x".repeat(255), value)
        }
        assertEquals(describe(34), failure.reason) // what Linux says about a name that is too long
        assertContains(failure.message.orEmpty(), "$file")
    }

    @Test
    fun `a file system without the attribute`() {
        val file = Path.of("/proc/self/status")
        assertNull(NativeCalls.attribute(file, "system.posix_acl_access"))
        assertFalse(NativeCalls.replaceAttribute(file, "system.posix_acl_access", PosixAcl.ofMode(0).toByteArray()))
    }

    @Test
    fun `nothing has no ID`() = withTestDirectory { directory ->
        assertNull(NativeCalls.fileId(directory.resolve("missing")))
        assertEquals(NativeCalls.fileId(directory), NativeCalls.fileId(directory))
    }
}
