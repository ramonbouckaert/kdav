package io.bouckaert.kdav

import io.ktor.client.statement.HttpResponse
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
import javax.xml.namespace.QName
import kotlin.io.path.createDirectory
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DATE = "Tue, 14 Nov 2023 22:13:20 GMT"
private const val EARLIER = "Sun, 13 Sep 2020 12:26:40 GMT"

/** Files keep the time at which they were last changed before they were uploaded, if the client says when that was. */
class ModificationTimeTest {
    private val time = Instant.ofEpochSecond(1_700_000_000)
    private val earlier = Instant.ofEpochSecond(1_600_000_000)

    private suspend fun WebDavTestScope.upload(vararg headers: Pair<String, String>, body: String = "x") =
        send("PUT", "/a", body) { headers.forEach { (name, value) -> this.headers[name] = value } }

    /** To the second. */
    private fun WebDavTestScope.modified(name: String = "a"): Instant =
        Instant.ofEpochSecond(Files.getLastModifiedTime(directory.resolve(name)).toInstant().epochSecond)

    private fun WebDavTestScope.isNew(name: String = "a") =
        Duration.between(modified(name), Instant.now()).abs() < Duration.ofMinutes(1)

    private suspend fun WebDavTestScope.set(path: String, properties: String) = proppatch(
        path,
        "<propertyupdate xmlns='DAV:' xmlns:Z='urn:schemas-microsoft-com:'><set><prop>$properties</prop></set>" +
            "</propertyupdate>",
    )

    private suspend fun WebDavTestScope.etag(path: String = "/a") = propfind(path).value(path, "getetag")

    private val windowsTime = QName("urn:schemas-microsoft-com:", "Win32LastModifiedTime")

    private fun names(properties: Map<QName, Element>) = properties.keys.map { it.localPart }.toSet()

    private fun date(response: HttpResponse, header: String) =
        Instant.from(RFC_1123_DATE_TIME.parse(response.headers[header]!!))

    @Test
    fun `an upload keeps the time in X-OC-Mtime`() = webDavTest {
        val created = upload("X-OC-Mtime" to "1700000000")
        assertEquals(listOf("201", "accepted"), listOf("${created.status.value}", created.headers["X-OC-Mtime"]))
        assertEquals(time, modified())
        assertEquals(DATE, send("GET", "/a").headers["Last-Modified"])
        assertEquals(DATE, propfind("/a").value("/a", "getlastmodified"))

        // Even if that makes the file older.
        val replaced = upload("X-OC-Mtime" to "1600000000")
        assertEquals(listOf("204", "accepted"), listOf("${replaced.status.value}", replaced.headers["X-OC-Mtime"]))
        assertEquals(earlier, modified())

        assertNull(upload().headers["X-OC-Mtime"])
        assertTrue(isNew())
    }

    @Test
    fun `a new member of a collection keeps it too`() = webDavTest {
        val response = send("POST", "/", "x") {
            headers["Slug"] = "a"
            headers["X-OC-Mtime"] = "1700000000"
        }
        assertEquals(listOf("201", "accepted"), listOf("${response.status.value}", response.headers["X-OC-Mtime"]))
        assertEquals(time, modified())
    }

    @Test
    fun `X-OC-Mtime can have fractions, or be in milliseconds`() = webDavTest {
        for (value in listOf("1700000000.75", "1700000000000", "1700000000999", " 1700000000 ")) {
            assertEquals("accepted", upload("X-OC-Mtime" to value).headers["X-OC-Mtime"], value)
            assertEquals(time, modified(), value)
        }
    }

    @Test
    fun `an upload does not fail because its time makes no sense`() = webDavTest {
        // Clients that do not know the time send 0, or the start of 1970 where they are.
        val values = listOf("", "x", "0", "36000", "-5", "1e9", "0x6553f100", "17 00000000", DATE, "9".repeat(15))
        for (value in values) {
            val response = upload("X-OC-Mtime" to value)
            assertTrue(response.status.value in 201..204, value)
            assertNull(response.headers["X-OC-Mtime"], value)
            assertTrue(isNew(), value)
        }
    }

    @Test
    fun `without X-OC-Mtime the date of the request counts`() = webDavTest {
        assertNull(upload("Date" to DATE).headers["X-OC-Mtime"])
        assertEquals(time, modified())
        upload("Date" to DATE, "X-OC-Mtime" to "1600000000")
        assertEquals(earlier, modified())
        upload("Date" to DATE, "X-OC-Mtime" to "x")
        assertEquals(time, modified())
        for (value in listOf("yesterday", "1700000000", "Thu, 01 Jan 1970 00:00:00 GMT")) {
            assertEquals(204, upload("Date" to value).status.value, value)
            assertTrue(isNew(), value)
        }
    }

    /** Entity tags and sync depend on the time, but not only on what the client can set. */
    @Test
    fun `different content is never taken for the same because of the time`() = webDavTest {
        val etags = (1..50).map { upload("X-OC-Mtime" to "1700000000", body = "%02d".format(it)).headers["ETag"] }
        assertEquals(50, etags.toSet().size)
        val token = sync("/").token
        upload("X-OC-Mtime" to "1700000000", body = "xx")
        assertEquals(listOf("/a"), sync("/", token).changed)

        // Also if it was deleted in between.
        val again = (1..20).map {
            send("DELETE", "/a")
            upload("X-OC-Mtime" to "1700000000", body = "%02d".format(it)).headers["ETag"]
        }
        assertEquals(70, (etags + again).toSet().size)
    }

    @Test
    fun `a file is checked out when content with the same time is uploaded`() = webDavTest {
        upload("X-OC-Mtime" to "1700000000", body = "1")
        assertEquals(200, status("VERSION-CONTROL", "/a"))
        upload("X-OC-Mtime" to "1700000000", body = "2")
        val state = "<propfind xmlns='DAV:'><prop><checked-in/><checked-out/></prop></propfind>"
        assertEquals(setOf("checked-out"), names(propfind("/a", body = state).properties("/a")))
    }

    @Test
    fun `PROPPATCH can set the time of a file`() = webDavTest {
        upload(body = "hello")
        for ((value, expected) in listOf("1700000000" to time, "1600000000000" to earlier, DATE to time)) {
            val answer = set("/a", "<lastmodified>$value</lastmodified>")
            assertEquals(setOf("lastmodified"), names(answer.properties("/a")))
            assertEquals(expected, modified(), value)
        }
        assertEquals("hello", directory.resolve("a").readText())
        // It is only a way to set another property.
        val name = "<propfind xmlns='DAV:'><prop><lastmodified/></prop></propfind>"
        assertEquals(setOf("lastmodified"), names(propfind("/a", body = name).properties("/a", 404)))
    }

    @Test
    fun `the entity tag stays the same if the time does`() = webDavTest {
        upload("X-OC-Mtime" to "1700000000")
        val etag = etag()
        val token = sync("/").token
        set("/a", "<lastmodified>1700000000</lastmodified>")
        assertEquals(etag, etag())
        assertEquals(emptyList(), sync("/", token).changed)
        set("/a", "<lastmodified>1600000000</lastmodified>")
        assertNotEquals(etag, etag())
        assertEquals(listOf("/a"), sync("/", token).changed)
    }

    @Test
    fun `PROPPATCH refuses a time that makes no sense, and changes nothing`() = webDavTest {
        upload("X-OC-Mtime" to "1700000000")
        for (value in listOf("", "0", "yesterday")) {
            val answer = set("/a", "<displayname>A</displayname><lastmodified>$value</lastmodified>")
            assertEquals(setOf("lastmodified"), names(answer.properties("/a", 409)), value)
            assertEquals(setOf("displayname"), names(answer.properties("/a", 424)), value)
        }
        val tooBig = "<lastmodified>1600000000</lastmodified><displayname>${"x".repeat(40_000)}</displayname>"
        val etag = etag()
        assertEquals(setOf("lastmodified", "displayname"), names(set("/a", tooBig).properties("/a", 507)))
        assertEquals(etag, etag())
        assertEquals(time, modified())
        assertNull(propfind("/a").value("/a", "displayname"))
    }

    @Test
    fun `the time of a collection cannot be set`() = webDavTest {
        directory.resolve("c").createDirectory()
        val answer = set("/c", "<displayname>C</displayname><lastmodified>1700000000</lastmodified>")
        assertEquals(setOf("lastmodified"), names(answer.properties("/c/", 403)))
        assertEquals(setOf("displayname"), names(answer.properties("/c/", 424)))
        assertTrue(isNew("c"))

        val body = "<mkcol xmlns='DAV:'><set><prop><resourcetype><collection/></resourcetype>" +
            "<lastmodified>1700000000</lastmodified></prop></set></mkcol>"
        assertEquals(403, status("MKCOL", "/d", "Content-Type" to "application/xml", body = body))
        assertTrue(!isMapped("/d"))
    }

    @Test
    fun `removing the time changes nothing`() = webDavTest {
        upload("X-OC-Mtime" to "1700000000")
        val answer = proppatch(
            "/a", "<propertyupdate xmlns='DAV:'><remove><prop><lastmodified/></prop></remove></propertyupdate>",
        )
        assertEquals(setOf("lastmodified"), names(answer.properties("/a")))
        assertEquals(time, modified())
    }

    @Test
    fun `the time that Windows sets counts, and is stored as it was`() = webDavTest {
        directory.resolve("c").createDirectory()
        upload()
        for (path in listOf("/a", "/c/")) {
            set(path, "<Z:Win32LastModifiedTime>$DATE</Z:Win32LastModifiedTime>")
            val stored = propfind(path).properties(path)
            assertEquals(DATE, stored[windowsTime]?.textContent)
        }
        assertEquals(time, modified())
        assertTrue(isNew("c"))
    }

    @Test
    fun `other times that Windows sets do not count`() = webDavTest {
        upload("X-OC-Mtime" to "1700000000")
        val none = "Mon, 01 Jan 1601 00:00:00 GMT" // where Windows starts to count
        for (value in listOf(none, "", "x", "1600000000")) {
            val answer = set("/a", "<Z:Win32LastModifiedTime>$value</Z:Win32LastModifiedTime>")
            assertEquals(setOf("Win32LastModifiedTime"), names(answer.properties("/a")))
        }
        set("/a", "<Z:Win32CreationTime>$EARLIER</Z:Win32CreationTime>")
        assertEquals(time, modified())
    }

    @Test
    fun `the last time in a request counts`() = webDavTest {
        upload()
        val windows = "<Z:Win32LastModifiedTime>$DATE</Z:Win32LastModifiedTime>"
        set("/a", "$windows<lastmodified>1600000000</lastmodified>")
        assertEquals(earlier, modified())
        set("/a", "<lastmodified>1600000000</lastmodified>$windows")
        assertEquals(time, modified())
    }

    @Test
    fun `COPY makes a new file and MOVE does not`() = webDavTest {
        upload("X-OC-Mtime" to "1700000000")
        transfer("COPY", "/a", "/b")
        transfer("MOVE", "/a", "/c")
        assertTrue(isNew("b"))
        assertEquals(time, modified("c"))
    }

    /** RFC 9110 section 8.8.2.1. A client's clock can be wrong, and so can a camera's. */
    @Test
    fun `no answer says that a file was changed in the future`() = webDavTest {
        val future = Instant.now().plus(Duration.ofDays(365))
        assertEquals("accepted", upload("X-OC-Mtime" to "${future.epochSecond}").headers["X-OC-Mtime"])
        assertEquals(future.epochSecond, modified().epochSecond)
        for (method in listOf("GET", "HEAD")) {
            val response = send(method, "/a")
            assertTrue(date(response, "Last-Modified") <= date(response, "Date"), method)
        }
        val property = propfind("/a").value("/a", "getlastmodified")!!
        assertTrue(Instant.from(RFC_1123_DATE_TIME.parse(property)) <= Instant.now())
        // It is still a change to someone who read the file a moment ago.
        val now = send("GET", "/a").headers["Date"]!!
        assertEquals(200, status("GET", "/a", "If-Modified-Since" to now))
    }

    @Test
    fun `what another program set is limited in the same way`() = webDavTest {
        upload()
        val future = Instant.now().plus(Duration.ofHours(1))
        Files.setLastModifiedTime(directory.resolve("a"), FileTime.from(future))
        val response = send("GET", "/a")
        assertTrue(date(response, "Last-Modified") <= date(response, "Date"))
    }
}
