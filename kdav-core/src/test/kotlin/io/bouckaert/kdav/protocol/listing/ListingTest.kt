package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The page that GET sends for a collection. */
class ListingTest {
    /** One line of the page, as a browser shows it. */
    private data class Row(val href: String, val name: String, val size: String, val date: String)

    private val row = Regex("""<tr[^>]*><td><a href="([^"]*)">([^<]*)</a><td>([^<]*)<td>([^<]*?)(?=<|\n|$)""")

    private fun String.unescaped() =
        replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#x27;", "'").replace("&amp;", "&")

    private suspend fun rows(response: HttpResponse): List<Row> {
        assertEquals(200, response.status.value)
        return row.findAll(response.bodyAsText()).map { match ->
            val (href, name, size, date) = match.destructured
            Row(href.unescaped(), name.unescaped(), size, date)
        }.toList()
    }

    private suspend fun WebDavTestScope.rows(path: String) = rows(send("GET", path))

    private fun Path.modifiedAt(year: Int, month: Int, day: Int) {
        val time = LocalDateTime.of(year, month, day, 9, 5).toInstant(ZoneOffset.UTC)
        Files.setLastModifiedTime(this, FileTime.from(time))
    }

    /** Creates a file that takes up hardly any space, whatever its [length]. */
    private fun Path.withLength(length: Long) = RandomAccessFile(toFile(), "rw").use { it.setLength(length) }

    @Test
    fun `folders come first, and then the newest`() = webDavTest {
        directory.resolve("b.txt").apply { writeText("hello") }.modifiedAt(2026, 9, 1)
        directory.resolve("A.zip").apply { withLength(1_258_291) }.modifiedAt(2026, 11, 30)
        directory.resolve("old").createDirectory().modifiedAt(2024, 1, 2)
        directory.resolve("new").createDirectory().modifiedAt(2025, 1, 2)
        val expected = listOf(
            Row("new/", "new/", "-", "2025-01-02 09:05Z"),
            Row("old/", "old/", "-", "2024-01-02 09:05Z"),
            Row("A.zip", "A.zip", "1.2 MiB", "2026-11-30 09:05Z"),
            Row("b.txt", "b.txt", "5 B", "2026-09-01 09:05Z"),
        )
        assertEquals(expected, rows("/"))
    }

    @Test
    fun `the page can be sorted by each column, and links to folders keep that`() = webDavTest {
        directory.resolve("c").createDirectory().modifiedAt(2026, 1, 1)
        for ((name, length, day) in listOf(Triple("b", 10, 1), Triple("A", 30, 2), Triple("d", 20, 3))) {
            directory.resolve(name).apply { writeText("x".repeat(length)) }.modifiedAt(2026, 5, day)
        }
        val expected = mapOf(
            "C=N&O=A" to "A b d", "C=N&O=D" to "d b A", "C=N" to "A b d",
            "C=S&O=A" to "b d A", "C=S&O=D" to "A d b",
            "C=M&O=A" to "b A d", "C=M&O=D" to "d A b",
        )
        for ((query, names) in expected) {
            val rows = rows("/?$query")
            assertEquals("c/ $names", rows.joinToString(" ") { it.name }, query)
            assertEquals("c/?" + if ("O" in query) query else "$query&O=A", rows.first().href)
            assertEquals("b", rows.single { it.name == "b" }.href)
        }
        assertEquals("../?C=S&O=D", rows("/c/?C=S&O=D").single().href)
        for (query in listOf("C=X&O=A", "O=A", "C=", "x")) {
            assertEquals(rows("/"), rows("/?$query"), query)
        }
    }

    @Test
    fun `the first line leads to the parent, except in the root`() = webDavTest("/dav/files") {
        send("MKCOL", "/dav/files/c%20d")
        send("MKCOL", "/dav/files/c%20d/e")
        assertEquals(listOf("c%20d/"), rows("/dav/files/").map { it.href })
        val expected = listOf("../" to "Parent directory/", "e/" to "e/")
        assertEquals(expected, rows("/dav/files/c%20d/").map { it.href to it.name })
        assertEquals("../", rows("/dav/files/c%20d/e/").single().href)
        assertContains(text("/dav/files/c%20d/"), "<title>/dav/files/c d/</title>")
    }

    @Test
    fun `without the slash at the end the page is the same`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val response = send("GET", "/c")
        assertEquals("/c/", response.headers["Content-Location"])
        assertEquals(rows("/c/"), rows(response))
        // Or the browser would look for them next to the folder.
        assertContains(response.bodyAsText(), """<head><base href="/c/">""")
        assertFalse("<base" in text("/c/"))
        assertNull(send("GET", "/c/").headers["Content-Location"])
    }

    @Test
    fun `any name is shown as it is, and its link works`() = webDavTest {
        val names = listOf(
            "<script>alert(1)", "\"onclick='x' &amp;", "a:b", "é #1?.txt", "100%25", "{rows}",
            "?C=N", "a\\b", "+", ";x", "{path}",
        )
        for (name in names) directory.resolve(name).writeText(name)
        val rows = rows("/?C=N&O=A")
        assertEquals(names.sortedWith(String.CASE_INSENSITIVE_ORDER), rows.map { it.name })
        for (row in rows) assertEquals(row.name, text("/${row.href}"), row.href)
        assertEquals("a%3Ab", rows.single { it.name == "a:b" }.href) // without the scheme a

        directory.resolve("<b>").createDirectory().resolve("<i> & {rows}").createDirectory().resolve("x").writeText("x")
        val folder = rows("/").first { it.name == "<b>/" }
        val inner = rows("/${folder.href}").single { it.name == "<i> & {rows}/" }
        val innerUrl = "/${folder.href}${inner.href}"
        assertEquals("x", text(innerUrl + rows(innerUrl).last().href))
        assertFalse("<i>" in text(innerUrl))
    }

    /** The files that the page at [url] and its style use. Their names have a hash of what is in them. */
    private suspend fun WebDavTestScope.files(url: String): Set<String> {
        val inPage = Regex("""(?:href|src)="([^"?]*/\.kdav-[^"]*)"""").findAll(text(url))
            .map { it.groupValues[1] }.toSet()
        val style = inPage.single { it.endsWith(".css") }
        val inStyle = Regex("""url\("?\./([^")]*)"?\)""").findAll(text(style))
        return inPage + inStyle.map { style.substringBeforeLast('/') + "/" + it.groupValues[1] }
    }

    @Test
    fun `the page has files with their own URLs, which a browser can keep`() = webDavTest("/dav/files") {
        val files = files("/dav/files/")
        val types = mapOf(
            "css" to "text/css; charset=UTF-8",
            "js" to "text/javascript; charset=UTF-8",
            "webp" to "image/webp",
        )
        val counts = files.groupingBy { it.substringAfterLast('.') }.eachCount()
        assertEquals(mapOf("css" to 1, "js" to 1, "webp" to 10), counts)
        for (url in files) {
            assertTrue(Regex("""/dav/files/\.kdav-listing/assets/[a-z]+-[\w-]{8}\.[a-z]+""").matches(url), url)
            val (get, head) = listOf("GET", "HEAD").map { send(it, url) }
            for (response in listOf(get, head)) {
                assertEquals(200, response.status.value, url)
                assertEquals(types[url.substringAfterLast('.')], response.headers["Content-Type"], url)
                assertEquals("max-age=31536000, immutable", response.headers["Cache-Control"], url)
                assertEquals(get.bodyAsBytes().size.toString(), response.headers["Content-Length"])
                assertEquals(get.headers["ETag"], response.headers["ETag"])
            }
            assertEquals(304, status("GET", url, "If-None-Match" to get.headers["ETag"]!!))
            assertEquals(412, status("GET", url, "If-Match" to "\"other\""))
        }
    }

    @Test
    fun `the files of the page can only be read`() = webDavTest {
        val image = files("/").first { it.endsWith(".webp") }
        for (method in listOf("PUT", "DELETE", "PROPFIND", "PROPPATCH", "MOVE", "LOCK")) {
            val response = send(method, image)
            assertEquals(405, response.status.value, method)
            assertEquals("OPTIONS, GET, HEAD", response.headers["Allow"])
        }
        assertEquals("OPTIONS, GET, HEAD", send("OPTIONS", image).headers["Allow"])
        val name = image.substringAfterLast('/')
        val others = listOf(
            "", "/", "/assets", "/assets/", "/assets/x.webp", "/index.html", "/assets/index.html", "/$name",
            "/assets/assets/$name", "/assets/$name/",
        )
        for (path in others.map { "/.kdav-listing$it" } + "/c$image") assertEquals(404, status("GET", path), path)
        assertEquals(400, status("GET", "/.kdav-listing/assets/..%2Findex.html"))
        assertEquals(emptyList(), rows("/"))
    }

    /** The script adds buttons only for these. */
    @Test
    fun `the page says what its user can do here`() {
        val expected = mapOf(
            emptySet<Privilege>() to "add remove",
            setOf(Privilege.WriteContent) to "add remove",
            setOf(Privilege.Unbind) to "add",
            setOf(Privilege.Bind) to "remove",
            setOf(Privilege.Bind, Privilege.Unbind) to "",
        )
        for ((denied, can) in expected) webDavTest(user = { User("alice", denied = denied) }) {
            assertContains(text("/"), " data-can=\"$can\"")
        }
        webDavTest {
            send("MKCOL", "/c")
            Files.setPosixFilePermissions(directory.resolve("c"), PosixFilePermissions.fromString("r-xr-xr-x"))
            assertContains(text("/c/"), " data-can=\"\"")
        }
    }

    @Test
    fun `no other site can show the page as its own`() = webDavTest {
        assertEquals("frame-ancestors 'self'", send("GET", "/").headers["Content-Security-Policy"])
    }

    /** The script shows the time where the user is instead. */
    @Test
    fun `times are in UTC`() = webDavTest {
        val time = Instant.parse("2026-02-03T04:05:06Z")
        Files.setLastModifiedTime(directory.resolve("a").apply { writeText("x") }, FileTime.from(time))
        assertEquals("2026-02-03 04:05Z", rows("/").single().date)
    }

    @Test
    fun `sizes have one decimal and the unit that fits`() = webDavTest {
        val sizes = mapOf(
            1L to "1 B", 1023L to "1023 B", 1024L to "1.0 KiB", 55_000L to "53.7 KiB", 1_048_575L to "1.0 MiB",
            1_048_576L to "1.0 MiB", 1_288_490_189L to "1.2 GiB", 1_100_000_000_000L to "1.0 TiB",
        )
        send("PUT", "/0", "")
        for (size in sizes.keys) directory.resolve(size.toString()).withLength(size)
        val shown = rows("/").associate { it.name.toLong() to it.size }
        assertEquals(sizes + (0L to "0 B"), shown)
    }

    @Test
    fun `a page shows no more than its user may know`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        send("PUT", "/c/b", "x")
        redirect("/c/ref", "/target")
        Files.setPosixFilePermissions(directory.resolve("c/a"), PosixFilePermissions.fromString("-w-------"))
        val rows = rows("/c/").drop(1).associateBy { it.name }
        assertEquals(listOf("-", "-"), rows.getValue("a").let { listOf(it.size, it.date) })
        assertEquals("1 B", rows.getValue("b").size)
        assertEquals("-", rows.getValue("ref").size)
        Files.setPosixFilePermissions(directory.resolve("c"), PosixFilePermissions.fromString("-wx------"))
        assertEquals(403, status("GET", "/c/"))
        assertEquals(404, status("GET", "/missing/"))
    }

    /** Changing a file does not change the date of its folder, so a browser must not rely on that. */
    @Test
    fun `an old page is not used again`() = webDavTest {
        val file = directory.resolve("a").apply { writeText("x") }
        val response = send("GET", "/")
        assertEquals("private, no-cache", response.headers["Cache-Control"])
        file.writeText("longer")
        val since = propfind("/").value("/", "getlastmodified")!!
        assertEquals("6 B", rows(send("GET", "/") { headers["If-Modified-Since"] = since }).single().size)
    }

    @Test
    fun `no date is in the future, as in getlastmodified`() = webDavTest {
        val file = directory.resolve("a").apply { writeText("x") }
        file.modifiedAt(LocalDateTime.now().year + 2, 1, 1)
        assertContains(rows("/").single().date, LocalDateTime.now().year.toString())
    }

    /** What the page has of a list, and the version of that. */
    private suspend fun WebDavTestScope.pageRows(url: String): Pair<String, String> {
        val page = text(url)
        val version = Regex(""" data-version="([0-9a-f]{32})"""").find(page)!!.groupValues[1]
        return page.substringAfter("<tbody>\n").substringBefore("</tbody>") to "\"$version\""
    }

    @Test
    fun `the script can load the rows alone, and only if they have changed`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/b", "x")
        send("PUT", "/c/a", "xy")
        for ((page, url) in mapOf("/c/" to "/c/?action=rows", "/c/?C=N&O=A" to "/c/?C=N&O=A&action=rows")) {
            val (rows, version) = pageRows(page)
            val (get, head) = listOf("GET", "HEAD").map { send(it, url) }
            assertEquals(rows, get.bodyAsText())
            for (response in listOf(get, head)) {
                assertEquals(200, response.status.value)
                assertEquals("text/html; charset=UTF-8", response.headers["Content-Type"])
                assertEquals("no-store", response.headers["Cache-Control"])
                assertEquals("frame-ancestors 'self'", response.headers["Content-Security-Policy"])
                assertEquals(version, response.headers["ETag"])
            }
            val same = send("GET", url) { headers["If-None-Match"] = version }
            assertEquals(304, same.status.value)
            assertEquals(version, same.headers["ETag"])
            assertEquals(304, status("GET", url, "If-None-Match" to "W/$version")) // proxies can do that
        }
        val (_, version) = pageRows("/c/?C=N&O=A")
        assertEquals(200, status("GET", "/c/?C=N&O=D&action=rows", "If-None-Match" to version))
        send("PUT", "/c/a", "xyz")
        assertEquals(200, status("GET", "/c/?C=N&O=A&action=rows", "If-None-Match" to version))
    }

    /** RFC 4918 section 15.6 would want it as a property too. */
    @Test
    fun `the page itself has no entity tag`() = webDavTest {
        assertNull(send("GET", "/").headers["ETag"])
    }

    @Test
    fun `the rows alone show no more than the page`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertEquals("x", text("/c/a?action=rows"))
        assertEquals(404, status("GET", "/missing/?action=rows"))
        val (_, version) = pageRows("/c/")
        Files.setPosixFilePermissions(directory.resolve("c"), PosixFilePermissions.fromString("-wx------"))
        assertEquals(403, status("GET", "/c/?action=rows"))
        assertEquals(403, status("GET", "/c/?action=rows", "If-None-Match" to version))
    }

    @Test
    fun `the script gets only the rows that have changed since a version that kdav remembers`() = webDavTest {
        send("MKCOL", "/c")
        for (name in listOf("a", "b", "c", "d", "e")) send("PUT", "/c/$name", name)
        val page = "/c/?C=N&O=A"
        val (old, version) = pageRows(page)
        send("PUT", "/c/b", "longer")
        send("DELETE", "/c/d")
        val (new, newVersion) = pageRows(page)
        val response = send("GET", "$page&action=rows") {
            headers["If-None-Match"] = "\"other\", $version"
            headers["A-IM"] = "vcdiff, kdav-rows"
        }
        assertEquals(226, response.status.value)
        assertEquals("kdav-rows", response.headers["IM"])
        assertEquals(version, response.headers["Delta-Base"])
        assertEquals(newVersion, response.headers["ETag"])
        val changes = response.bodyAsText().split("<tr").drop(1)
        assertEquals(" data-keep=0-1>", changes[0]) // the parent, and a
        assertContains(changes[1], "6 B")
        assertEquals(listOf(" data-keep=3-3>", " data-keep=5-5>"), changes.drop(2))
        val rows = old.split("<tr").drop(1)
        assertEquals(new, listOf(rows[0], rows[1], changes[1], rows[3], rows[5]).joinToString("") { "<tr$it" })
    }

    @Test
    fun `the script gets all rows if it cannot use anything else`() = webDavTest {
        send("PUT", "/a", "x")
        val (_, version) = pageRows("/")
        send("PUT", "/b", "x")
        val (rows, _) = pageRows("/")
        val requests = listOf(
            mapOf("If-None-Match" to version), mapOf("A-IM" to "kdav-rows"),
            mapOf("If-None-Match" to version, "A-IM" to "vcdiff"),
            mapOf("If-None-Match" to version, "A-IM" to "kdav-rows;q=0"),
            mapOf("If-None-Match" to "\"other\"", "A-IM" to "kdav-rows"),
        )
        for (request in requests) {
            val response = send("GET", "/?action=rows") { request.forEach { (name, value) -> headers[name] = value } }
            assertEquals(200, response.status.value, "$request")
            assertNull(response.headers["IM"])
            assertEquals(rows, response.bodyAsText())
        }
    }
}
