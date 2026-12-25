package io.bouckaert.kdav

import io.bouckaert.kdav.Privilege.Bind
import io.bouckaert.kdav.Privilege.Read
import io.bouckaert.kdav.Privilege.Unbind
import io.bouckaert.kdav.Privilege.WriteAcl
import io.bouckaert.kdav.Privilege.WriteContent
import io.bouckaert.kdav.Privilege.WriteProperties
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.response.header
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.w3c.dom.Element
import java.nio.ByteBuffer
import java.nio.channels.WritableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.xml.namespace.QName
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/** kdav's own choices, and plain HTTP behaviour. RFC conformance is tested in `standards`. */
class WebDavTest {
    @Test
    fun `OPTIONS advertises only what works on the resource`() = webDavTest {
        send("PUT", "/a", "x")
        val expected = mapOf(
            "/" to "OPTIONS, DELETE, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK, REPORT, ACL, SEARCH, " +
                "HEAD, POST, BIND, UNBIND, REBIND, ORDERPATCH",
            "/a" to "OPTIONS, DELETE, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK, REPORT, ACL, SEARCH, " +
                "GET, HEAD, PUT, VERSION-CONTROL, CHECKIN, UPDATE",
            "/missing" to "OPTIONS, PUT, MKCOL, LOCK, MKREDIRECTREF",
            "/ref" to "OPTIONS, DELETE, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK, REPORT, ACL, SEARCH, " +
                "UPDATEREDIRECTREF",
        )
        redirect("/ref", "/a")
        for ((path, allow) in expected) {
            val response = send("OPTIONS", path) { headers["Apply-To-Redirect-Ref"] = "T" }
            assertEquals(allow, response.headers["Allow"], path)
        }
    }

    @Test
    fun `unimplemented methods get 501`() = webDavTest {
        assertEquals(HttpStatusCode.NotImplemented, send("CHECKOUT", "/").status)
    }

    @Test
    fun `every answer has the date`() = webDavTest {
        val etag = send("PUT", "/a", "x").headers["ETag"]!!
        val answers = listOf(
            200 to send("GET", "/a"), 201 to send("MKCOL", "/b"), 204 to send("DELETE", "/b"),
            207 to send("PROPFIND", "/"), 304 to send("GET", "/a") { headers["If-None-Match"] = etag },
            404 to send("GET", "/none"), 405 to send("GET", "/"), 501 to send("CHECKOUT", "/"),
        )
        for ((status, response) in answers) {
            assertEquals(status, response.status.value)
            val date = ZonedDateTime.parse(response.headers["Date"]!!, DateTimeFormatter.RFC_1123_DATE_TIME)
            assertTrue(Duration.between(date, ZonedDateTime.now()).abs() < Duration.ofMinutes(1), "$status: $date")
        }
    }

    @Test
    fun `the date is that of the answer, not of the request`() {
        val delay = 1.seconds
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun find(path: ResourcePath) = store.find(path).also { delay(delay) }
            }
        }
        webDavTest(wrap = wrap) {
            val start = ZonedDateTime.now()
            val answer = send("PROPFIND", "/")
            val date = ZonedDateTime.parse(answer.headers["Date"]!!, DateTimeFormatter.RFC_1123_DATE_TIME)
            assertTrue(!date.isBefore(start.truncatedTo(ChronoUnit.SECONDS).plus(delay.toJavaDuration())), "$date")
        }
    }

    @Test
    fun `the application may set the date itself`() = withTestDirectory { directory ->
        testApplication {
            install(createApplicationPlugin("Dates") { onCall { it.response.header("Date", "set already") } })
            routing { webDav(testStore(directory)) }
            assertEquals(listOf("set already"), client.get("/").headers.getAll("Date"))
        }
    }

    @Test
    fun `OPTIONS tells Microsoft's clients to use WebDAV`() = webDavTest {
        for (path in listOf("/", "/missing")) assertEquals("DAV", send("OPTIONS", path).headers["MS-Author-Via"], path)
    }

    @Test
    fun `hrefs include the mount path`() = webDavTest("/dav/files") {
        send("PUT", "/dav/files/a", "x")
        assertEquals(listOf("/dav/files/", "/dav/files/a"), propfind("/dav/files", "1").hrefs)
    }

    @Test
    fun `paths cannot leave the root`() = webDavTest {
        directory.resolve("inner").createDirectory()
        for (path in listOf("/%2e%2e/x", "/inner/%2E%2E/%2e%2e/x", "/a%2Fb", "/a%00b")) {
            assertEquals(HttpStatusCode.BadRequest, send("PUT", path, "x").status, path)
        }
    }

    @Test
    fun `symlinks are not followed, listed or overwritten`() = webDavTest {
        val outside = createTestDirectory()
        try {
            outside.resolve("secret").writeText("secret")
            Files.createSymbolicLink(directory.resolve("dir"), outside)
            Files.createSymbolicLink(directory.resolve("file"), outside.resolve("secret"))
            assertEquals(HttpStatusCode.NotFound, send("GET", "/file").status)
            assertEquals(HttpStatusCode.NotFound, send("GET", "/dir/secret").status)
            assertEquals(HttpStatusCode.Conflict, send("PUT", "/dir/new", "x").status)
            assertEquals(HttpStatusCode.Forbidden, send("PUT", "/file", "x").status)
            assertEquals(setOf("bind-source-exists"), conditions(changeBinding("BIND", "/", "b", "/file")))
            send("PUT", "/a", "x")
            for (method in listOf("BIND", "REBIND")) {
                assertEquals(setOf("name-allowed"), conditions(changeBinding(method, "/", "file", "/a")))
            }
            assertEquals(HttpStatusCode.NoContent, send("DELETE", "/a").status)
            assertEquals(listOf("/"), propfind("/", "infinity").hrefs)
            assertEquals("secret", outside.resolve("secret").readText())
        } finally {
            outside.toFile().deleteRecursively()
        }
    }

    @Test
    fun `reserved names are hidden and refused`() = webDavTest {
        directory.resolve(".kdav-upload-x").writeText("partial")
        assertEquals(listOf("/"), propfind("/", "1").hrefs)
        for (path in listOf("/.kdav-upload-x", "/.kdav-other", "/.zfs")) {
            assertEquals(HttpStatusCode.NotFound, send("GET", path).status)
            assertEquals(HttpStatusCode.Forbidden, send("PUT", path, "x").status)
            assertEquals(HttpStatusCode.Forbidden, send("MKCOL", path).status)
        }
        send("PUT", "/a", "x")
        for (name in listOf(".kdav-upload-x", ".kdav-other", ".zfs")) {
            assertEquals(setOf("name-allowed"), conditions(changeBinding("BIND", "/", name, "/a")))
            assertEquals(setOf("name-allowed"), conditions(changeBinding("REBIND", "/", name, "/a")))
            assertEquals(setOf("bind-source-exists"), conditions(changeBinding("BIND", "/", "b", "/$name")))
            assertEquals(setOf("unbind-source-exists"), conditions(changeBinding("UNBIND", "/", name)))
        }
        assertEquals("x", text("/a"))
    }

    @Test
    fun `the root cannot be deleted`() = webDavTest {
        assertEquals(HttpStatusCode.Forbidden, send("DELETE", "/").status)
    }

    @Test
    fun `a partial PUT is refused`() = webDavTest {
        send("PUT", "/a", "hello")
        val response = send("PUT", "/a", "x") { headers["Content-Range"] = "bytes 0-0/5" }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("hello", send("GET", "/a").bodyAsText())
    }

    @Test
    fun `a name that is too long gets 414`() = webDavTest {
        assertEquals(HttpStatusCode.RequestURITooLong, send("PUT", "/" + "x".repeat(2000), "x").status)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `an oversized XML body gets 413`() = webDavTest {
        assertEquals(HttpStatusCode.PayloadTooLarge, send("PROPFIND", "/", " ".repeat(1024 * 1024 + 1)).status)
    }

    @Test
    fun `entity expansion is refused`() = webDavTest {
        val entities = """<!ENTITY a "aaaa"><!ENTITY b "&a;&a;">"""
        val body = "<!DOCTYPE p [$entities]><propfind xmlns='DAV:'><prop>&b;</prop></propfind>"
        assertEquals(HttpStatusCode.BadRequest, send("PROPFIND", "/", body).status)
    }

    @Test
    fun `conditional GET`() = webDavTest {
        send("PUT", "/a", "x")
        val headers = send("GET", "/a").headers
        val etag = headers["ETag"]!!
        val modified = headers["Last-Modified"]!!
        val old = "Sun, 06 Nov 1994 08:49:37 GMT"
        suspend fun status(vararg conditions: Pair<String, String>) =
            send("GET", "/a") { conditions.forEach { (name, value) -> this.headers[name] = value } }.status.value

        assertEquals(304, status("If-None-Match" to etag))
        assertEquals(304, status("If-None-Match" to "\"other\", W/$etag"))
        assertEquals(304, status("If-None-Match" to "*"))
        assertEquals(200, status("If-None-Match" to "\"other\""))
        assertEquals(304, status("If-Modified-Since" to modified))
        assertEquals(200, status("If-Modified-Since" to old))
        assertEquals(200, status("If-Modified-Since" to "nonsense"))
        assertEquals(200, status("If-None-Match" to "\"other\"", "If-Modified-Since" to modified))
        assertEquals(200, status("If-Match" to etag))
        assertEquals(412, status("If-Match" to "\"other\""))
        assertEquals(412, status("If-Match" to "W/$etag"))
        assertEquals(412, status("If-Unmodified-Since" to old))
    }

    @Test
    fun `conditional writes`() = webDavTest {
        val created = send("PUT", "/a", "one") { headers["If-None-Match"] = "*" }
        assertEquals(HttpStatusCode.Created, created.status)
        val etag = created.headers["ETag"]!!
        suspend fun status(method: String, path: String, name: String, value: String) =
            send(method, path, if (method == "PUT") "two" else null) { headers[name] = value }.status.value

        assertEquals(412, status("PUT", "/a", "If-None-Match", "*"))
        assertEquals(412, status("PUT", "/new", "If-Match", "*"))
        assertEquals(204, status("PUT", "/a", "If-Match", etag))
        assertEquals(412, status("PUT", "/a", "If-Match", etag))
        assertEquals(412, status("DELETE", "/a", "If-Match", etag))
        assertEquals("two", send("GET", "/a").bodyAsText())
    }

    @Test
    fun `conditional property changes`() = webDavTest {
        val etag = send("PUT", "/a", "x").headers["ETag"]!!
        val set = "<set><prop><displayname>n</displayname></prop></set>"
        val body = "<propertyupdate xmlns='DAV:'>$set</propertyupdate>"
        assertEquals(412, send("PROPPATCH", "/a", body) { headers["If-Match"] = "\"other\"" }.status.value)
        assertNull(propfind("/a").value("/a", "displayname"))
        assertEquals(207, send("PROPPATCH", "/a", body) { headers["If-Match"] = etag }.status.value)
        assertEquals("n", propfind("/a").value("/a", "displayname"))
    }

    @Test
    fun `a file cannot be copied or moved to a new URL that ends in a slash`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in listOf("COPY", "MOVE")) {
            assertEquals(HttpStatusCode.Conflict, transfer(method, "/a", "/b/").status, method)
        }
        assertEquals(listOf("/", "/a"), propfind("/", "1").hrefs)
    }

    @Test
    fun `only a collection has a mount document, and only if asked for`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/a", "x")
        redirect("/ref", "/c/")
        for (path in listOf("/c/", "/c/?x", "/c/?action", "/c/?action=other")) {
            assertEquals(HttpStatusCode.MethodNotAllowed, send("GET", path).status, path)
        }
        assertEquals("x", text("/a?action=davmount"))
        assertEquals(404, status("GET", "/missing/?action=davmount"))
        val redirected = send("GET", "/ref/?action=davmount").headers["Location"]!!
        assertTrue(redirected.endsWith("/c/?action=davmount"), redirected)
    }

    @Test
    fun `a type is checked when a collection is created too`() = webDavTest {
        suspend fun create(value: String) = send(
            "MKCOL",
            "/c",
            """<D:mkcol xmlns:D="DAV:" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"><D:set><D:prop>
                <p xsi:type="xs:date">$value</p></D:prop></D:set></D:mkcol>""",
        ) { contentType(ContentType.Application.Xml) }
        assertEquals(HttpStatusCode.UnprocessableEntity, create("today").status)
        assertEquals(false, isMapped("/c"))
        assertEquals(HttpStatusCode.Created, create("2026-12-24").status)
        assertContains(send("PROPFIND", "/c").bodyAsText(), "xsi:type=\"xs:date\"")
    }

    @Test
    fun `an order that is too big is reported for what could not be changed`() = webDavTest {
        orderedCollection("/c", "a", "b")
        val type = "<ordering-type><href>urn:${"x".repeat(20_000)}</href></ordering-type>"
        val result = multiStatus(orderpatch("/c", type + place("b", "<first/>")))
        assertEquals(listOf("/c/"), result.hrefs)
        assertEquals("HTTP/1.1 507 Insufficient Storage", result.status("/c/"))
        assertEquals(507, status("MKCOL", "/d", "Ordering-Type" to "urn:" + "x".repeat(7_000).repeat(3)))
        assertFalse(isMapped("/d"))
        assertEquals(listOf("a", "b"), members("/c"))
    }

    @Test
    fun `a position needs permission to change the collection`() {
        webDavTest(user = { User("alice", denied = setOf(Bind)) }) {
            directory.resolve("a").writeText("x")
            Files.setAttribute(directory, "user:kdav.order", ByteBuffer.wrap("DAV:custom\na".toByteArray()))
            assertEquals(204, status("PUT", "/a", body = "x"))
            assertEquals(403, status("PUT", "/a", "Position" to "first", body = "x"))
        }
    }

    @Test
    fun `HEAD says whether a collection exists`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/", "/c", "/c/")) {
            val response = send("HEAD", path)
            assertEquals(200, response.status.value, path)
            assertEquals("", response.bodyAsText(), path)
        }
        assertEquals(404, status("HEAD", "/missing/"))
        assertEquals(412, status("HEAD", "/c/", "If-Match" to "\"other\""))
        assertEquals(304, status("HEAD", "/c/", "If-None-Match" to "*"))
        val get = send("GET", "/c/")
        assertEquals(405, get.status.value)
        val allowed = get.headers["Allow"]!!.split(", ")
        assertContains(allowed, "HEAD")
        assertFalse("GET" in allowed)
        Files.setPosixFilePermissions(directory.resolve("c"), PosixFilePermissions.fromString("-wx------"))
        assertEquals(403, status("HEAD", "/c/"))
    }

    @Test
    fun `HEAD describes a mount document`() = webDavTest {
        val (get, head) = listOf("GET", "HEAD").map { send(it, "/?action=davmount") }
        assertEquals("", head.bodyAsText())
        assertEquals(get.bodyAsText().length.toString(), head.headers["Content-Length"])
        for (header in listOf("Content-Type", "Content-Length", "Cache-Control")) {
            assertEquals(get.headers[header], head.headers[header], header)
        }
    }

    @Test
    fun `a mount document says which scheme the client is using`() = webDavTest(isSecure = true) {
        val response = send("GET", "/?action=davmount") { headers["Host"] = "example.com" }
        assertContains(response.bodyAsText(), "<dm:url>https://example.com/</dm:url>")
    }

    @Test
    fun `a redirect says which scheme the client is using`() {
        for ((isSecure, scheme) in listOf(false to "http", true to "https")) webDavTest(isSecure = isSecure) {
            redirect("/ref", "/target")
            redirect("/elsewhere", "http://example.com/")
            val response = send("GET", "/ref") { headers["Host"] = "localhost" }
            assertEquals("$scheme://localhost/target", response.headers["Location"])
            assertEquals("http://example.com/", send("GET", "/elsewhere").headers["Location"])
            assertEquals("$scheme://localhost:80/target", propfind("/", "1").location("/ref"))
        }
    }

    @Test
    fun `a redirect works whatever characters the client leaves unencoded`() = webDavTest {
        for (name in listOf("a|b", "é", "[x]", "a^b", "p%25q")) {
            redirect("/$name", "target")
            val response = send("GET", "/$name/c|d") { headers["Host"] = "example.com" }
            assertEquals(302, response.status.value, name)
            assertTrue(response.headers["Location"]!!.startsWith("http://example.com/target/"), name)
        }
        for (host in listOf("bad host", "a/b", "a?b")) {
            assertEquals(400, status("GET", "/p%25q", "Host" to host))
            assertEquals(400, status("PROPFIND", "/", "Host" to host))
        }
    }

    @Test
    fun `a redirect does not look at the conditions of the request`() = webDavTest {
        redirect("/ref", "/target")
        val conditions =
            listOf("If" to "(<urn:x:y>)", "If" to "junk", "If-Match" to "\"x\"", "If-None-Match" to "*")
        for (condition in conditions) {
            assertEquals(302, status("PUT", "/ref", condition, body = "x"), "$condition")
        }
        assertEquals(412, status("DELETE", "/ref", conditions[0], "Apply-To-Redirect-Ref" to "T"))
        assertEquals("Apply-To-Redirect-Ref", send("GET", "/ref").headers["Vary"])
    }

    @Test
    fun `a redirect has no content to return`() = webDavTest {
        redirect("/ref", "/target")
        val prefer = "Prefer" to "return=representation"
        val toReference = "Apply-To-Redirect-Ref" to "T"
        val refused = transfer("MOVE", "/ref", "/new", prefer, toReference, "If-Match" to "\"x\"")
        val moved = transfer("MOVE", "/ref", "/new", prefer, toReference)
        for ((status, response) in listOf(412 to refused, 201 to moved)) {
            assertEquals(status, response.status.value)
            assertNull(response.headers["Preference-Applied"])
        }
        val names = propfind("/", "1", "<propfind xmlns='DAV:'><propname/></propfind>").properties("/").keys
        assertFalse(davName("reftarget") in names)
        val properties = multiStatus(send("PROPFIND", "/new") { headers["Apply-To-Redirect-Ref"] = "T" })
        val content = listOf("getetag", "getcontentlength", "getcontenttype").map { davName(it) }.toSet()
        assertEquals(emptySet(), properties.properties("/new").keys intersect content)
    }

    @Test
    fun `a copy over a redirect replaces it, and the other way round`() = webDavTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "y")
        redirect("/ref", "/target")
        assertEquals(204, transfer("COPY", "/a", "/ref").status.value)
        assertEquals("x", text("/ref"))
        redirect("/ref2", "/target")
        assertEquals(204, transfer("COPY", "/ref2", "/b", "Apply-To-Redirect-Ref" to "T").status.value)
        assertEquals("/target", send("GET", "/b").headers["Redirect-Ref"])
        assertEquals(409, transfer("COPY", "/a", "/ref2/a").status.value)
    }

    @Test
    fun `an upload does not replace a redirect that was created in the meantime`() {
        class ContestedStore(private val store: ResourceStore) : ResourceStore by store {
            override suspend fun put(
                path: ResourcePath,
                contentType: String?,
                properties: Map<QName, Element>,
                lockTokens: Set<String>,
                position: Position?,
                modified: Instant?,
                check: (Resource?) -> Unit,
                write: suspend (WritableByteChannel) -> Unit,
            ) = store.put(path, contentType, properties, lockTokens, position, modified, check) {
                write(it)
                store.createRedirect(path, Redirect("/target", isPermanent = false))
            }
        }
        webDavTest(wrap = { ContestedStore(it) }) {
            assertEquals(403, status("PUT", "/a", body = "x"))
            assertEquals("/target", send("GET", "/a").headers["Redirect-Ref"])
        }
    }

    @Test
    fun `reserved names cannot be redirects`() = webDavTest {
        for (name in listOf(".kdav-upload-x", ".zfs")) {
            val response = changeRedirect("MKREDIRECTREF", "/$name", "/target")
            assertEquals(403 to setOf("name-allowed"), response.status.value to conditions(response))
        }
    }

    @Test
    fun `a target that is too long for a header is refused`() = webDavTest {
        redirect("/long", "/" + "x".repeat(8000))
        assertEquals(8001, send("GET", "/long").headers["Redirect-Ref"]!!.length)
        for (length in listOf(9000, 900_000)) {
            assertEquals(507, changeRedirect("MKREDIRECTREF", "/new", "/" + "x".repeat(length)).status.value)
        }
        assertEquals(listOf("/", "/long"), propfind("/", "1").hrefs)
    }

    @Test
    fun `parent-set is not supported`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/a", body = "<propfind xmlns='DAV:'><prop><parent-set/></prop></propfind>")
        assertEquals(setOf(davName("parent-set")), result.properties("/a", 404).keys)
    }

    @Test
    fun `REBIND does not replace the collection that the source is in`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertEquals(HttpStatusCode.Forbidden, changeBinding("REBIND", "/", "c", "/c/a").status)
        assertEquals("x", text("/c/a"))
        // BIND can, because the file is not in only one place.
        assertEquals(HttpStatusCode.NoContent, changeBinding("BIND", "/", "c", "/c/a").status)
        assertEquals("x", text("/c"))
    }

    @Test
    fun `COPY does not overwrite a read-only file`() = webDavTest {
        send("PUT", "/a", "new")
        send("MKCOL", "/c")
        send("PUT", "/c/a", "old")
        send("PUT", "/c/b", "old")
        directory.resolve("c/a").toFile().setWritable(false)
        assertEquals(HttpStatusCode.Forbidden, transfer("COPY", "/a", "/c/a").status)
        assertEquals("old", text("/c/a"))
        send("MKCOL", "/d")
        for (path in listOf("/d/a", "/d/b")) send("PUT", path, "new")
        val result = multiStatus(transfer("COPY", "/d/", "/c/"))
        assertEquals(listOf("/c/a"), result.hrefs)
        assertEquals(listOf("old", "new"), listOf(text("/c/a"), text("/c/b")))
    }

    @Test
    fun `locks last an hour by default and at most a week`() = webDavTest {
        send("PUT", "/a", "x")
        val week = 7 * 24 * 3600L
        val expected = mapOf(null to 3600L, "Infinite" to week, "Second-4100000000" to week, "Second-0" to 1L)
        for ((timeout, seconds) in expected) {
            val headers = listOfNotNull(timeout).map { "Timeout" to it }.toTypedArray()
            val lock = activeLocks(lock("/a", *headers)).single()
            assertTrue(lock.seconds in (seconds - 5)..seconds, "$timeout gave ${lock.seconds}")
            unlock("/a", lock.token)
        }
    }

    @Test
    fun `POST tidies up the name that the client suggests`() = webDavTest {
        val long = "\uD83D\uDE00".repeat(100)
        val expected = mapOf(
            "a%2Fb/../c%00d%0A" to "a-b-..-c-d-",
            " .hidden. " to "hidden",
            ".zfs" to "zfs",
            ".kdav-upload-x" to "kdav-upload-x",
            "100% done" to "100% done", // not encoded properly
            long.encodeURLPathPart() + ".jpeg" to long.take(48 * 2) + ".jpeg",
        )
        for ((slug, name) in expected) {
            assertEquals(HttpStatusCode.Created, send("POST", "/", "x") { headers["Slug"] = slug }.status, slug)
            assertEquals("x", directory.resolve(name).readText(), slug)
        }
        for (slug in listOf("", "%20", "..", null)) {
            val response = send("POST", "/", "x") { if (slug != null) headers["Slug"] = slug }
            UUID.fromString(response.headers["Location"]!!.removePrefix("/"))
        }
    }

    @Test
    fun `POST adds a number to a name that is taken`() = webDavTest {
        send("MKCOL", "/a.txt")
        Files.createSymbolicLink(directory.resolve("a-2.txt"), Path.of("nowhere"))
        // At the same time, so that some of them race for the same name.
        val locations = coroutineScope {
            (3..120).map { async { send("POST", "/", "$it") { headers["Slug"] = "a.txt" }.headers["Location"]!! } }
                .awaitAll()
        }
        assertEquals((3..120).map { "$it" }, locations.map { text(it) })
        val numbered = locations.filter { Regex("/a-\\d{1,2}\\.txt").matches(it) }
        assertEquals((3..99).map { "/a-$it.txt" }.toSet(), numbered.toSet())
        assertTrue((locations - numbered.toSet()).all { Regex("/a-[0-9a-f-]{36}\\.txt").matches(it) }, "$locations")
    }

    @Test
    fun `POST works only on collections`() = webDavTest {
        send("PUT", "/a", "x")
        val response = send("POST", "/a", "y")
        assertEquals(HttpStatusCode.MethodNotAllowed, response.status)
        assertFalse("POST" in response.headers["Allow"]!!.split(", "))
        assertEquals("x", text("/a"))
        assertEquals(404, status("POST", "/unmapped/", body = "y"))
        assertContains(send("OPTIONS", "/").headers["Allow"]!!.split(", "), "POST")
    }

    @Test
    fun `POST from another website's page is refused`() = webDavTest {
        val host = "Host" to "dav.example.com"
        for (origin in listOf("https://example.org", "null", "http://dav.example.com:8080", "http://example.com")) {
            assertEquals(403, status("POST", "/", host, "Origin" to origin, body = "x"), origin)
        }
        assertEquals(emptyList(), directory.listDirectoryEntries())
        // Its own page, perhaps through a proxy that handles HTTPS.
        for (origin in listOf("http://dav.example.com", "https://dav.example.com", "https://DAV.example.com:443")) {
            assertEquals(201, status("POST", "/", host, "Origin" to origin, body = "x"), origin)
        }
    }

    @Test
    fun `a user cannot do what is denied to them`() {
        val setup = mapOf("/a" to "PUT", "/b" to "PUT", "/c" to "MKCOL", "/d" to "MKCOL")
        val toReference = "Apply-To-Redirect-Ref" to "T"
        val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"
        val isDenied: Map<String, Pair<Set<Privilege>, suspend WebDavTestScope.() -> Int>> = mapOf(
            "OPTIONS" to (setOf(Read) to { status("OPTIONS", "/a") }),
            "GET" to (setOf(Read) to { status("GET", "/a") }),
            "GET of a mount document" to (setOf(Read) to { status("GET", "/c/?action=davmount") }),
            "PROPFIND" to (setOf(Read) to { status("PROPFIND", "/") }),
            "PUT over a file" to (setOf(WriteContent) to { status("PUT", "/a", body = "new") }),
            "PUT" to (setOf(Bind) to { status("PUT", "/new", body = "new") }),
            "POST" to (setOf(Bind) to { status("POST", "/", body = "new") }),
            "MKCOL" to (setOf(Bind) to { status("MKCOL", "/new") }),
            "DELETE" to (setOf(Unbind) to { status("DELETE", "/a") }),
            "PROPPATCH" to (setOf(WriteProperties) to { status("PROPPATCH", "/a", body = patch) }),
            "LOCK of a file" to (setOf(WriteContent) to { status("LOCK", "/a", body = lockInfo()) }),
            "LOCK" to (setOf(Bind) to { status("LOCK", "/new", body = lockInfo()) }),
            "COPY" to (setOf(Read, Bind) to { transfer("COPY", "/a", "/new").status.value }),
            "COPY over a file" to
                (setOf(Read, WriteContent, WriteProperties) to { transfer("COPY", "/a", "/b").status.value }),
            "COPY over a collection" to
                (Privilege.entries.toSet() - WriteAcl to { transfer("COPY", "/c", "/d").status.value }),
            "MOVE" to (setOf(Bind, Unbind) to { transfer("MOVE", "/a", "/new").status.value }),
            "MOVE over a file" to (setOf(Bind, Unbind) to { transfer("MOVE", "/a", "/b").status.value }),
            "BIND" to (setOf(Bind) to { changeBinding("BIND", "/", "new", "/a").status.value }),
            "BIND over a file" to (setOf(Bind, Unbind) to { changeBinding("BIND", "/", "b", "/a").status.value }),
            "REBIND" to (setOf(Bind, Unbind) to { changeBinding("REBIND", "/", "new", "/a").status.value }),
            "UNBIND" to (setOf(Unbind) to { changeBinding("UNBIND", "/", "a").status.value }),
            "ORDERPATCH" to (setOf(WriteProperties) to { orderpatch("/", place("a", "<last/>")).status.value }),
            "PUT over a file at a position" to (setOf(WriteContent, Bind) to {
                status("PUT", "/a", "Position" to "last", body = "new")
            }),
            "REPORT" to (setOf(Read) to { status("REPORT", "/a", body = "<expand-property xmlns='DAV:'/>") }),
            "ACL" to (setOf(WriteAcl) to {
                val owner = "<principal><property><owner/></property></principal>"
                val privileges = "<privilege><read/></privilege><privilege><write/></privilege>"
                status("ACL", "/a", body = "<acl xmlns='DAV:'><ace>$owner<grant>$privileges</grant></ace></acl>")
            }),
            "any method on a reference" to (setOf(Read) to { status("DELETE", "/ref") }),
            "MKREDIRECTREF" to (setOf(Bind) to { changeRedirect("MKREDIRECTREF", "/new", "/a").status.value }),
            "UPDATEREDIRECTREF" to (setOf(WriteProperties) to {
                changeRedirect("UPDATEREDIRECTREF", "/ref", "/b", null, toReference).status.value
            }),
        )
        for (denied in Privilege.entries) for ((name, request) in isDenied) {
            var restricted = emptySet<Privilege>()
            webDavTest(user = { User("a", denied = restricted) }) {
                for ((path, method) in setup) send(method, path, if (method == "PUT") "old" else null)
                redirect("/ref", "/a")
                restricted = setOf(denied)
                val (needed, send) = request
                val status = send()
                assertEquals(denied in needed, status == 403, "$name without $denied got $status")
                if (status != 403) return@webDavTest
                restricted = emptySet()
                assertEquals("/a", send("GET", "/ref").headers["Redirect-Ref"])
                val paths = propfind("/", "1").hrefs.map { it.trimEnd('/').ifEmpty { "/" } }.toSet()
                assertEquals(setup.keys + "/ref" + "/", paths)
                assertEquals(listOf("old", "old"), listOf(text("/a"), text("/b")))
            }
        }
    }

    @Test
    fun `a user who cannot read is not sent content in other responses`() {
        webDavTest(user = { User("a", denied = setOf(Read)) }) {
            for (etag in listOf("*", "\"other\"")) {
                directory.resolve("a").writeText("secret")
                val response = send("PUT", "/a", "x") {
                    headers["If-Match"] = etag
                    headers["Prefer"] = "return=representation"
                }
                assertEquals("", response.bodyAsText())
            }
        }
    }

    @Test
    fun `a collection has no representation to return`() = webDavTest {
        send("MKCOL", "/c")
        val response = transfer("COPY", "/c", "/d", "Prefer" to "return=representation")
        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals("", response.bodyAsText())
        assertNull(response.headers["Preference-Applied"])
    }

    @Test
    fun `a long upload that is refused gets only the status`() = webDavTest {
        send("PUT", "/a", "current")
        for ((size, expected) in listOf(1024 * 1024 to "current", 1024 * 1024 + 1 to "")) {
            val response = send("PUT", "/a", ByteArray(size)) {
                headers["If-Match"] = "\"other\""
                headers["Prefer"] = "return=representation"
            }
            assertEquals(HttpStatusCode.PreconditionFailed, response.status)
            assertEquals(expected, response.bodyAsText())
            assertEquals(expected.isNotEmpty(), "Preference-Applied" in response.headers)
        }
    }

    @Test
    fun `another client's content is not returned as the result of a request`() {
        /** Another client overwrites everything as soon as it is written. */
        class ContestedStore(private val store: ResourceStore) : ResourceStore by store {
            private suspend fun overwrite(path: ResourcePath) =
                store.put(path, null, emptyMap(), check = {}) { it.write(ByteBuffer.wrap("theirs".toByteArray())) }

            override suspend fun put(
                path: ResourcePath,
                contentType: String?,
                properties: Map<QName, Element>,
                lockTokens: Set<String>,
                position: Position?,
                modified: Instant?,
                check: (Resource?) -> Unit,
                write: suspend (WritableByteChannel) -> Unit,
            ) = store.put(path, contentType, properties, lockTokens, position, modified, check, write)
                .also { overwrite(path) }

            override suspend fun move(
                from: ResourcePath,
                to: ResourcePath,
                lockTokens: Set<String>,
                position: Position?,
                check: (source: Resource, destination: Resource?) -> Unit,
            ) = store.move(from, to, lockTokens, position, check).also { overwrite(to) }
        }
        webDavTest(wrap = { ContestedStore(it) }) {
            val prefer = "Prefer" to "return=representation"
            val put = send("PUT", "/a", "mine") { headers["Prefer"] = "return=representation" }
            for (response in listOf(put, transfer("MOVE", "/a", "/b", prefer))) {
                assertEquals(HttpStatusCode.Created, response.status)
                assertEquals("", response.bodyAsText())
                assertNull(response.headers["Preference-Applied"])
            }
        }
    }

    @Test
    fun `quota is reported on collections only`() = webDavTest {
        send("PUT", "/a", "x")
        val prop = "<prop><quota-available-bytes/><quota-used-bytes/></prop>"
        val result = propfind("/a", body = "<propfind xmlns='DAV:'>$prop</propfind>")
        val names = setOf(davName("quota-available-bytes"), davName("quota-used-bytes"))
        assertEquals(names, result.properties("/a", 404).keys)
    }

    @Test
    fun `a limit of kdav's own is not reported as a quota`() = webDavTest {
        send("PUT", "/a", "x")
        val response = lock("/a", body = lockInfo(owner = "<D:owner>${"x".repeat(20_000)}</D:owner>"))
        assertEquals(HttpStatusCode.InsufficientStorage, response.status)
        assertEquals("", response.bodyAsText())
    }

    @Test
    fun `a new URL that ends in a slash cannot be locked`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, lock("/new/").status)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `lock roots include the mount path`() = webDavTest("/dav/files") {
        lockToken("/dav/files/a b")
        assertEquals("/dav/files/a%20b", activeLocks("/dav/files/a%20b").single().root)
    }

    @Test
    fun `PUT refuses an invalid Content-Language`() = webDavTest {
        val response = send("PUT", "/a", "x") { headers["Content-Language"] = "not a language" }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(HttpStatusCode.NotFound, send("GET", "/a").status)
    }
}
