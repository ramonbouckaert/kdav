package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

class OptionsTest {
    @Test
    fun `10_1 and 18 the DAV header is on every OPTIONS response`() = webDavTest {
        send("PUT", "/a", "x")
        for (path in listOf("/", "/a", "/unmapped")) {
            // Class 2 is locking.
            assertEquals("1, 3", send("OPTIONS", path).headers["DAV"], path)
        }
    }
}
