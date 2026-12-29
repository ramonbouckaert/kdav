package io.bouckaert.kdav.protocol.property.file

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
import javax.xml.namespace.QName
import kotlin.io.path.createDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

private const val DATE = "Tue, 14 Nov 2023 22:13:20 GMT"
private const val EARLIER = "Sun, 13 Sep 2020 12:26:40 GMT"

/** Files keep the time at which they were last changed before they were uploaded, if the client says when that was. */
class ModificationTimeTest {
    private val time = Instant.ofEpochSecond(1_700_000_000)
    private val earlier = Instant.ofEpochSecond(1_600_000_000)

    private suspend fun WebDavTestScope.upload(vararg headers: Pair<String, String>, body: String = "x") =
        send("PUT", "/a", body) { headers.forEach { (name, value) -> this.headers[name] = value } }

    private fun WebDavTestScope.modified(name: String = "a"): Instant =
        Files.getLastModifiedTime(directory.resolve(name)).toInstant()

    private fun WebDavTestScope.isNew(name: String = "a") =
        Duration.between(modified(name), Instant.now()).abs() < Duration.ofMinutes(1)

    private suspend fun WebDavTestScope.set(path: String, properties: String) = proppatch(
        path,
        "<propertyupdate xmlns='DAV:' xmlns:Z='urn:schemas-microsoft-com:' xmlns:k='${exactTime.namespaceURI}'>" +
            "<set><prop>$properties</prop></set></propertyupdate>",
    )

    private suspend fun WebDavTestScope.etag(path: String = "/a") = propfind(path).value(path, "getetag")

    /** What kdav's own property says. */
    private suspend fun WebDavTestScope.exactly(path: String = "/a"): String? {
        val body = "<propfind xmlns='DAV:'><prop><modified xmlns='${exactTime.namespaceURI}'/></prop></propfind>"
        return propfind(path, body = body).properties(path)[exactTime]?.textContent
    }

    private val exactTime = QName("tag:bouckaert.io,2026:kdav", "modified")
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
        val expected = mapOf(
            "1700000000.75" to 750_000_000L, "1700000000.000000001" to 1L, "1700000000.1234567899" to 123_456_789L,
            "1700000000000" to 0L, "1700000000999" to 999_000_000L, " 1700000000 " to 0L,
        )
        for ((value, nanoseconds) in expected) {
            assertEquals("accepted", upload("X-OC-Mtime" to value).headers["X-OC-Mtime"], value)
            assertEquals(time.plusNanos(nanoseconds), modified(), value)
        }
    }

    @Test
    fun `an upload keeps the exact time in X-KDAV-Mtime`() = webDavTest {
        for (value in listOf("2023-11-14T22:13:20.123456789Z", "1970-01-01T00:00:00Z")) {
            val response = upload("X-KDAV-Mtime" to value)
            assertEquals(Instant.parse(value), modified())
            assertEquals(value, response.headers["X-KDAV-Mtime"])
            assertNull(response.headers["X-OC-Mtime"], "The client has not asked for that")
        }
        val added = send("POST", "/", "x") {
            headers["Slug"] = "b"
            headers["X-KDAV-Mtime"] = "2023-11-15T00:13:20.5+02:00"
        }
        assertEquals(201, added.status.value)
        assertEquals(time.plusMillis(500), modified("b"))
    }

    /** A client that has only the end of the file left to send can set the time with that. */
    @Test
    fun `a part of a file can bring the time too`() = webDavTest {
        suspend fun append(path: String, vararg headers: Pair<String, String>) = send("PATCH", path, "y") {
            this.headers["Content-Type"] = "application/x-sabredav-partialupdate"
            this.headers["X-Update-Range"] = "append"
            headers.forEach { (name, value) -> this.headers[name] = value }
        }
        val exact = "X-KDAV-Mtime" to "2023-11-14T22:13:20.123456789Z"
        upload()
        val etags = (1..3).map {
            val response = append("/a", exact)
            assertEquals(204, response.status.value)
            assertEquals(exact.second, response.headers["X-KDAV-Mtime"])
            assertEquals(time.plusNanos(123_456_789), modified())
            assertEquals(etag(), response.headers["ETag"])
            response.headers["ETag"]
        }
        assertEquals(3, etags.toSet().size)
        assertEquals("xyyy", directory.resolve("a").readText())
        assertEquals("accepted", append("/a", "X-OC-Mtime" to "1600000000").headers["X-OC-Mtime"])
        assertEquals(earlier, modified())
        assertEquals(201, append("/b", exact).status.value)
        assertEquals(time.plusNanos(123_456_789), modified("b"))
        // Unlike for a whole file, the date of the request is not that of the file.
        for (header in listOf("Date" to DATE, "X-KDAV-Mtime" to "x")) {
            assertNull(append("/a", header).headers["X-OC-Mtime"])
            assertTrue(isNew(), header.first)
        }
    }

    @Test
    fun `the most exact time of an upload counts`() = webDavTest {
        val exact = "X-KDAV-Mtime" to "2023-11-14T22:13:20.123456789Z"
        val both = upload("X-OC-Mtime" to "1700000000", exact, "Date" to EARLIER)
        assertEquals(time.plusNanos(123_456_789), modified())
        assertEquals("accepted", both.headers["X-OC-Mtime"], "It has that second")
        // The client must not believe that the file has this one.
        assertNull(upload("X-OC-Mtime" to "1600000000", exact).headers["X-OC-Mtime"])
        assertEquals(time.plusNanos(123_456_789), modified())
        // If it makes no sense, the next one counts.
        for (value in listOf("", "1700000000", DATE, "1969-12-31T23:59:59Z")) {
            val response = upload("X-KDAV-Mtime" to value, "X-OC-Mtime" to "1600000000")
            assertEquals(earlier, modified(), value)
            assertEquals("accepted", response.headers["X-OC-Mtime"], value)
            assertEquals("$earlier", response.headers["X-KDAV-Mtime"], value)
            assertEquals(204, upload("X-KDAV-Mtime" to value).status.value, value)
            assertTrue(isNew(), value)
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

    /** They would otherwise take away what a client that knows more has set, each time that they synchronise. */
    @Test
    fun `clients that know only seconds do not change a time that fits`() = webDavTest {
        upload("X-OC-Mtime" to "1700000000.123456789")
        val etag = etag()
        for (value in listOf("1700000000", "1700000000123", DATE)) {
            set("/a", "<lastmodified>$value</lastmodified>")
            assertEquals(time.plusNanos(123_456_789) to etag, modified() to etag(), value)
        }
        for (value in listOf("1700000000.0", "1700000000124")) {
            set("/a", "<lastmodified>$value</lastmodified>")
            assertNotEquals(time.plusNanos(123_456_789), modified(), value)
        }
    }

    @Test
    fun `kdav's own property has the exact time`() = webDavTest {
        upload()
        directory.resolve("c").createDirectory()
        // Also if it is in the future: this is for clients that want to know what the file has.
        val times = listOf(
            "2023-11-14T22:13:20.123456789Z", "2023-11-14T22:13:20Z", "1960-01-01T00:00:00Z", "2200-01-01T00:00:00Z",
        )
        for (value in times) {
            for (name in listOf("a", "c")) {
                Files.setLastModifiedTime(directory.resolve(name), FileTime.from(Instant.parse(value)))
            }
            assertEquals(value, exactly())
            assertEquals(value, exactly("/c/"))
        }
        assertTrue(exactTime !in propfind("/a").properties("/a"))
    }

    @Test
    fun `it can be set, exactly`() = webDavTest {
        upload(body = "hello")
        val etags = mutableSetOf(etag())
        val times = listOf(
            "2023-11-14T22:13:20.123456789Z", "2023-11-14T22:13:20.123456788Z", "2023-11-14T22:13:20Z",
            "1970-01-01T00:00:00Z", "2262-04-11T23:47:16.854775807Z",
        )
        for (value in times) {
            assertEquals(setOf("modified"), names(set("/a", "<k:modified>$value</k:modified>").properties("/a")))
            assertEquals(Instant.parse(value), modified())
            assertEquals(200, status("GET", "/a"))
            assertTrue(etags.add(etag()), value)
            val token = sync("/").token
            set("/a", "<k:modified>$value</k:modified>")
            assertTrue(etag() in etags, value)
            assertEquals(emptyList(), sync("/", token).changed, value)
        }
        set("/a", "<k:modified> 2023-11-15T00:13:20.5+02:00 </k:modified>")
        assertEquals(time.plusMillis(500), modified())
        assertEquals("hello", directory.resolve("a").readText())
    }

    @Test
    fun `it is refused like the other one`() = webDavTest {
        upload("X-OC-Mtime" to "1700000000")
        directory.resolve("c").createDirectory()
        val nonsense = listOf(
            "", "x", "1600000000", DATE, "2023-11-14T22:13:20", "2023-02-30T00:00:00Z",
            "1969-12-31T23:59:59.999999999Z", "2262-04-11T23:47:16.854775808Z",
        )
        for (value in nonsense) {
            val answer = set("/a", "<k:modified>$value</k:modified>")
            assertEquals(setOf("modified"), names(answer.properties("/a", 409)), value)
        }
        val removal = "<k:modified xmlns:k='${exactTime.namespaceURI}'/>"
        val removed = proppatch(
            "/a", "<propertyupdate xmlns='DAV:'><remove><prop>$removal</prop></remove></propertyupdate>",
        )
        assertEquals(setOf("modified"), names(removed.properties("/a", 409)))
        assertEquals(time, modified())
        val answer = set("/c", "<k:modified>2023-11-14T22:13:20Z</k:modified>")
        assertEquals(setOf("modified"), names(answer.properties("/c/", 403)))
        assertTrue(isNew("c"))
    }

    /** A client that shows it would otherwise have to ask for it after each change. */
    @Test
    fun `answers with a version have the exact time too`() = webDavTest {
        val property = "<k:modified xmlns:k='${exactTime.namespaceURI}'>2023-11-14T22:13:20.123456789Z</k:modified>"
        val change = "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>"
        val part = arrayOf("Content-Type" to "application/x-sabredav-partialupdate", "X-Update-Range" to "append")
        val answers = mapOf<String, suspend () -> HttpResponse>(
            "PUT" to { upload() },
            "PUT with a time" to { upload("X-OC-Mtime" to "1700000000.5") },
            "GET" to { send("GET", "/a") },
            "HEAD" to { send("HEAD", "/a") },
            "GET of a part" to { send("GET", "/a") { headers["Range"] = "bytes=0-0" } },
            "PATCH" to { send("PATCH", "/a", "y") { part.forEach { (name, value) -> headers[name] = value } } },
            "PROPPATCH" to { send("PROPPATCH", "/a", change) { headers["Prefer"] = "return=minimal" } },
        )
        for ((name, answer) in answers) {
            val sent = answer().headers["X-KDAV-Mtime"]
            assertEquals("${modified()}", sent, name)
        }
        val folder = send("MKCOL", "/c").headers["X-KDAV-Mtime"]
        assertEquals("${modified("c")}", folder)
    }

    /** `kdav-fuse` takes an answer without it for that of an older server, and from then on uses only seconds. */
    @Test
    fun `the answer to PROPPATCH of a link has the exact time too`() = webDavTest {
        val target = "<mkredirectref xmlns='DAV:'><reftarget><href>a</href></reftarget></mkredirectref>"
        assertEquals(201, send("MKREDIRECTREF", "/link", target).status.value)
        val property = "<k:modified xmlns:k='${exactTime.namespaceURI}'>2023-11-14T22:13:20.123456789Z</k:modified>"
        val change = "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>"
        val answer = send("PROPPATCH", "/link", change) {
            headers["Prefer"] = "return=minimal"
            headers["Apply-To-Redirect-Ref"] = "T"
        }
        assertEquals(204, answer.status.value)
        assertEquals("2023-11-14T22:13:20.123456789Z", answer.headers["X-KDAV-Mtime"])
        assertEquals("${modified("link")}", answer.headers["X-KDAV-Mtime"])
        assertNull(answer.headers["ETag"])
    }

    @Test
    fun `a time that a file cannot have is ignored in an upload`() = webDavTest {
        for (header in listOf("X-OC-Mtime" to "10000000000", "Date" to "Sat, 12 Apr 2262 00:00:00 GMT")) {
            assertNull(upload(header).headers["X-OC-Mtime"])
            assertTrue(modified() < Instant.parse("2262-01-01T00:00:00Z"), header.first)
        }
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
        for (name in listOf("<lastmodified/>", "<Z:Win32LastModifiedTime xmlns:Z='${windowsTime.namespaceURI}'/>")) {
            val answer = proppatch(
                "/a", "<propertyupdate xmlns='DAV:'><remove><prop>$name</prop></remove></propertyupdate>",
            )
            assertEquals(1, answer.properties("/a").size, name)
            assertEquals(time, modified())
        }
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

    /** Files from before that have none, and other programs can write anything. */
    @Test
    fun `only a version that makes sense is in the entity tag`() = webDavTest {
        directory.resolve("a").writeText("x")
        val parts = etag()!!.split('-').size
        for ((version, count) in listOf("12ab" to 1, "\"" to 0, "a b" to 0, "é" to 0, "" to 0, "1".repeat(17) to 0)) {
            Files.setAttribute(directory.resolve("a"), "user:kdav.version", ByteBuffer.wrap(version.toByteArray()))
            assertEquals(parts + count, etag()!!.split('-').size, version)
        }
        upload("X-OC-Mtime" to "1700000000")
        assertEquals(parts + 1, etag()!!.split('-').size)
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
