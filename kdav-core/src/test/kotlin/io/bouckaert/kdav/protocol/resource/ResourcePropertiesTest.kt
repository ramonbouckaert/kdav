package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.webDavTest
import java.nio.ByteBuffer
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

    @Test
    fun `a media type that makes no sense is not sent`() = webDavTest {
        // This server refuses it, but another program can store anything.
        val upload = Upload("nonsense") { it.write(ByteBuffer.wrap("x".toByteArray())) }
        testStore(directory).put(ResourcePath(listOf("a.txt")), upload) {}
        assertEquals("text/plain", send("GET", "/a.txt").headers["Content-Type"]!!.substringBefore(';'))
    }
}
