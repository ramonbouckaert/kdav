package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.dav
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import javax.xml.namespace.QName
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What COPY and MOVE have in common. */
class CopyMoveTest {
    private val methods = listOf("COPY", "MOVE")

    @Test
    fun `8_8 the validators of the destination change with its content`() = webDavTest {
        for (method in methods) {
            send("PUT", "/a", "new")
            send("PUT", "/b", "old")
            val future = Instant.now().plusSeconds(1000)
            Files.setLastModifiedTime(directory.resolve("b"), FileTime.from(future))
            val etag = send("HEAD", "/b").headers["ETag"]
            transfer(method, "/a", "/b")
            assertNotEquals(etag, send("HEAD", "/b").headers["ETag"], method)
            assertTrue(Files.getLastModifiedTime(directory.resolve("b")).toInstant() > future, method)
        }
    }

    @Test
    fun `9_8_2 and 9_9_1 properties go with the resource`() = webDavTest {
        val note = QName("urn:x", "note")
        for (method in methods) {
            send("PUT", "/a", byteArrayOf(1)) {
                headers["Content-Type"] = "text/x-a"
                headers["Content-Language"] = "mi"
            }
            send("MKCOL", "/c")
            for (path in listOf("/a", "/c/")) {
                proppatch(
                    path,
                    "<propertyupdate xmlns='DAV:'><set><prop><displayname>Name</displayname>" +
                        "<note xmlns='urn:x'>Note</note></prop></set></propertyupdate>",
                )
            }
            transfer(method, "/a", "/$method-a")
            transfer(method, "/c/", "/$method-c/")
            for (path in listOf("/$method-a", "/$method-c/")) {
                val result = propfind(path)
                assertEquals("Name", result.value(path, "displayname"), path)
                assertEquals("Note", result.properties(path)[note]?.textContent, path)
            }
            assertEquals("text/x-a", propfind("/$method-a").value("/$method-a", "getcontenttype"))
            assertEquals("mi", propfind("/$method-a").value("/$method-a", "getcontentlanguage"))
            send("DELETE", "/a")
            send("DELETE", "/c/")
        }
    }

    @Test
    fun `9_8_4 and 9_9_3 a replaced resource leaves nothing behind`() = webDavTest {
        for (method in methods) {
            for (destination in listOf("file", "collection")) {
                for (source in listOf("file", "collection")) {
                    val case = "$method $source to $destination"
                    for ((path, type) in listOf("/from" to source, "/to" to destination)) {
                        if (type == "file") send("PUT", path, path) else send("MKCOL", path)
                        send("PUT", "$path/in$path", "x")
                        val property = "<p-${path.drop(1)} xmlns=''/>"
                        proppatch(
                            path,
                            "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>",
                        )
                    }
                    assertEquals(204, transfer(method, "/from", "/to").status.value, case)

                    val href = if (source == "file") "/to" else "/to/"
                    val result = propfind("/to", "infinity")
                    val members = if (source == "file") emptyList() else listOf("/to/in/")
                    assertEquals(listOf(href), result.hrefs - members.toSet(), case)
                    val dead = result.properties(href).keys.filter { it.namespaceURI == "" }
                    assertEquals(listOf(QName("p-from")), dead, case)
                    if (source == "file") assertEquals("/from", text("/to"), case)
                    send("DELETE", "/from")
                    send("DELETE", "/to")
                }
            }
        }
    }

    @Test
    fun `9_8_5 and 9_9_4 the status says whether the destination was mapped`() = webDavTest {
        for (method in methods) {
            send("PUT", "/a", "x")
            val created = transfer(method, "/a", "/new-$method")
            assertEquals(201, created.status.value)
            assertEquals("/new-$method", created.headers["Location"])
            send("PUT", "/a", "x")
            assertEquals(204, transfer(method, "/a", "/new-$method").status.value)
        }
    }

    @Test
    fun `9_8_5 and 9_9_4 a resource cannot replace itself`() = webDavTest {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        for (method in methods) {
            assertEquals(403, transfer(method, "/a", "/a").status.value, method)
            assertEquals(403, transfer(method, "/c/", "/c/").status.value, method)
            assertEquals(403, transfer(method, "/c/a", "/c/").status.value, "$method to its own parent")
            assertEquals(403, transfer(method, "/c/", "/").status.value, "$method to the root")
        }
        assertEquals("x", text("/a"))
        assertEquals("x", text("/c/a"))
    }

    @Test
    fun `9_8_5 and 9_9_4 missing parents are a conflict and are not created`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in methods) {
            assertEquals(409, transfer(method, "/a", "/no/b").status.value, method)
            assertFalse(isMapped("/no"))
        }
        assertEquals("x", text("/a"))
    }

    @Test
    fun `9_8_4 and 9_9_3 if the destination cannot be deleted nothing is transferred`() = webDavTest {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        send("PUT", "/c/stuck", "x")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/stuck", "x")
        directory.resolve("c/d").toFile().setWritable(false)
        for (method in methods) {
            val result = multiStatus(transfer(method, "/a", "/c/"))
            assertEquals(listOf("/c/d/stuck"), result.hrefs, method)
            assertEquals("HTTP/1.1 403 Forbidden", result.status("/c/d/stuck"), method)
            assertEquals("x", text("/a"), method)
            assertEquals("x", text("/c/d/stuck"), method)
        }
    }

    @Test
    fun `10_3 Destination is required and must be a valid reference`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in methods) {
            assertEquals(400, send(method, "/a").status.value, method)
            for (invalid in listOf("b", "", "/b#c", "//host/b", "/%zz", "/x/../b", "mailto:a@b", "/a b")) {
                assertEquals(400, transfer(method, "/a", invalid).status.value, "$method $invalid")
            }
        }
        assertEquals("x", text("/a"))
    }

    @Test
    fun `10_3 Destination can be an absolute URI or an absolute path`() = webDavTest("/dav") {
        val path = "/dav/b%20%C3%A9"
        for (method in methods) {
            for (destination in listOf(path, "http://localhost$path", "https://LOCALHOST:443$path")) {
                send("PUT", "/dav/a", "x")
                assertEquals(201, transfer(method, "/dav/a", destination).status.value, "$method $destination")
                assertEquals("x", directory.resolve("b é").readText())
                send("DELETE", path)
            }
        }
    }

    @Test
    fun `9_8_5 and 9_9_4 a destination outside the server is a bad gateway`() = webDavTest("/dav") {
        send("PUT", "/dav/a", "x")
        for (method in methods) {
            for (elsewhere in listOf("http://example.com/dav/b", "http://localhost:81/dav/b", "/other/b", "/")) {
                assertEquals(502, transfer(method, "/dav/a", elsewhere).status.value, "$method $elsewhere")
            }
        }
        assertEquals("x", text("/dav/a"))
    }

    @Test
    fun `10_6 Overwrite F protects a mapped destination`() = webDavTest {
        for (method in methods) {
            send("PUT", "/a", "a")
            send("PUT", "/b", "b")
            send("MKCOL", "/c")
            for (destination in listOf("/b", "/c/")) {
                assertEquals(412, transfer(method, "/a", destination, "Overwrite" to "F").status.value)
            }
            assertEquals("b", text("/b"))
            assertTrue(isMapped("/c/"))
            assertEquals(201, transfer(method, "/a", "/new-$method", "Overwrite" to "F").status.value)
        }
    }

    @Test
    fun `10_6 Overwrite T is the default`() = webDavTest {
        for (method in methods) {
            for (headers in listOf(emptyArray(), arrayOf("Overwrite" to "T"))) {
                send("PUT", "/a", "a")
                send("PUT", "/b", "b")
                assertEquals(204, transfer(method, "/a", "/b", *headers).status.value)
                assertEquals("a", text("/b"))
            }
        }
    }

    @Test
    fun `9_8 and 9_9 an unmapped source is not found`() = webDavTest {
        send("PUT", "/b", "b")
        for (method in methods) {
            assertEquals(404, transfer(method, "/a", "/b").status.value, method)
        }
        assertEquals("b", send("GET", "/b").bodyAsText())
        assertNull(propfind("/b").properties("/b")[dav("displayname")])
    }
}
