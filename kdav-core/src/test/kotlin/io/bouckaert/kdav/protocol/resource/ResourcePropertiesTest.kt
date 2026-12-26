package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.webDavTest
import java.nio.ByteBuffer
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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
    fun `the name is a property that clients can ask for, but not change`() = webDavTest {
        val name = QName("tag:bouckaert.io,2026:kdav", "name")
        val prop = "<prop><k:name xmlns:k='${name.namespaceURI}'/></prop>"
        send("MKCOL", "/c%20d")
        send("PUT", "/c%20d/a%26%25.txt", "x")
        val result = propfind("/", "infinity", "<propfind xmlns='DAV:'>$prop</propfind>")
        assertEquals("c d", result.properties("/c%20d/")[name]?.textContent)
        assertEquals("a&%.txt", result.properties(result.hrefs.last())[name]?.textContent)
        assertEquals(setOf(name), result.properties("/", 404).keys)
        assertFalse(name in propfind("/c%20d/").properties("/c%20d/"))

        val change = "<propertyupdate xmlns='DAV:'><set>${prop.replace("/>", ">x</k:name>")}</set></propertyupdate>"
        assertEquals(setOf(name), proppatch("/c%20d/", change).properties("/c%20d/", 403).keys)
    }

    @Test
    fun `a media type that makes no sense is not sent`() = webDavTest {
        // This server refuses it, but another program can store anything.
        val upload = Upload("nonsense") { it.write(ByteBuffer.wrap("x".toByteArray())) }
        testStore(directory).put(ResourcePath(listOf("a.txt")), upload) {}
        assertEquals("text/plain", send("GET", "/a.txt").headers["Content-Type"]!!.substringBefore(';'))
    }
}
