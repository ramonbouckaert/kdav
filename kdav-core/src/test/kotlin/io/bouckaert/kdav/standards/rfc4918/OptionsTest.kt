package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertTrue

class OptionsTest {
    @Test
    fun `10_1 and 18 the DAV header is on every OPTIONS response`() = webDavTest {
        send("PUT", "/a", "x")
        for (path in listOf("/", "/a", "/unmapped")) {
            val classes = send("OPTIONS", path).headers["DAV"]!!.split(", ")
            assertTrue(classes.containsAll(listOf("1", "2", "3")), "$path $classes")
        }
    }
}
