package io.bouckaert.kdav.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SystemUserTest {
    @Test
    fun `users and groups have numbers and names`() {
        val root = SystemUser.find("root")
        assertEquals(0, root.id)
        assertEquals("root", root.name)
        assertEquals(0, root.group)
        assertEquals("root", root.groups.first { it.id == 0 }.name)
    }

    @Test
    fun `the user that runs this process is known`() {
        val name = System.getProperty("user.name")
        val process = SystemUser.process
        assertEquals(name, process.name)
        assertEquals(SystemUser.find(name).id, process.id)
        assertEquals(process.groups.size, process.groups.distinctBy { it.id }.size)
        assertEquals(true, process.groups.any { it.id == process.group })
    }

    @Test
    fun `an unknown user is refused`() {
        for (name in listOf("no-such-user", "", "-u")) {
            assertFailsWith<IllegalArgumentException>(name) { SystemUser.find(name) }
        }
    }
}
