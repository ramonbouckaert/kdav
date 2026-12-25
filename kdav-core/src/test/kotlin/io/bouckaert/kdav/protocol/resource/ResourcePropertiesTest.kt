package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ResourcePropertiesTest {
    @Test
    fun `quota is reported on collections only`() = webDavTest {
        send("PUT", "/a", "x")
        val prop = "<prop><quota-available-bytes/><quota-used-bytes/></prop>"
        val result = propfind("/a", body = "<propfind xmlns='DAV:'>$prop</propfind>")
        val names = setOf(davName("quota-available-bytes"), davName("quota-used-bytes"))
        assertEquals(names, result.properties("/a", 404).keys)
    }
}
