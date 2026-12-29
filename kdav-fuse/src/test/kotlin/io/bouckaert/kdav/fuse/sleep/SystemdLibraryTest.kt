package io.bouckaert.kdav.fuse.sleep

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** [SleepTest] has what it does. */
class SystemdLibraryTest {
    @Test
    fun `computers without systemd do not need it`() {
        assertNull(SystemdLibrary.load("libnothing.so.0"))
        assertNull(SystemdLibrary.load("libc.so.6"), "This has other functions")
        assertNotNull(SystemdLibrary.load())
    }
}
