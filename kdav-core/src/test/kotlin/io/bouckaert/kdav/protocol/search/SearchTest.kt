package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.compare
import io.bouckaert.kdav.compareTyped
import io.bouckaert.kdav.filesWith
import io.bouckaert.kdav.found
import io.bouckaert.kdav.hrefs
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.pretendUsersTest
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.protocol.property.value.scalar
import io.bouckaert.kdav.protocol.search.condition.Pattern
import io.bouckaert.kdav.protocol.search.condition.condition
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.requestSearch
import io.bouckaert.kdav.scope
import io.bouckaert.kdav.search
import io.bouckaert.kdav.searchBody
import io.bouckaert.kdav.setProperty
import io.bouckaert.kdav.snapshotsFor
import io.bouckaert.kdav.sorted
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import kotlin.io.path.createDirectory
import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime

/** kdav's own choices in searching. RFC conformance is tested in `standards`. */
class SearchTest {
    private val files = "<not><is-collection/></not>"

    @Test
    fun `everything that PROPFIND lists can be found`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/a", "/c/b")) send("PUT", path, "x")
        redirect("/ref", "/a")
        assertEquals(propfind("/", "infinity").hrefs.sorted(), found(null))
        assertEquals(listOf("/c/", "/c/b"), search(searchBody(scopes = scope("/c"))).hrefs)
    }

    @Test
    fun `the depth is like that in the header`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c/a", "/b")) send("PUT", path, "x")
        val found = search(searchBody(scopes = scope("/", "Infinity"))).hrefs
        assertEquals(listOf("/", "/b", "/c/", "/c/a"), found.sorted())
        assertEquals(400, requestSearch(searchBody(scopes = scope("/", "2"))).status.value)
    }

    @Test
    fun `things can be found by name`() = webDavTest {
        send("MKCOL", "/Reports")
        for (path in listOf("/Reports/a.txt", "/Reports/my%20report.txt", "/other")) send("PUT", path, "x")
        val name = "<k:name xmlns:k='tag:bouckaert.io,2026:kdav'/>"
        val isReport = compare("like", "%report%", "caseless='yes'", property = name)
        assertEquals(listOf("/Reports/", "/Reports/my%20report.txt"), found(isReport))
        val order = "<order caseless='yes'><prop>$name</prop></order>"
        val sorted = search(searchBody(files, order = order)).hrefs
        assertEquals(listOf("/Reports/a.txt", "/Reports/my%20report.txt", "/other"), sorted)
        bind("/Reports", "report-2", "/other")
        assertEquals(listOf("/Reports/", "/Reports/my%20report.txt", "/Reports/report-2"), found(isReport))
    }

    @Test
    fun `a search does not make snapshots unless it is about them`() = webDavTest {
        send("PUT", "/a", "x")
        found("<is-defined><prop><getetag/></prop></is-defined>")
        search(searchBody(select = "<allprop/>"))
        assertEquals(emptyList(), snapshotsFor(directory))
        val isToken = compare("like", "http%", property = "<sync-token/>")
        assertEquals(listOf("/"), found("<not>$isToken</not>"))
        assertEquals(1, snapshotsFor(directory).size)
    }

    @Test
    fun `files can be found by the exact time at which they were changed`() = webDavTest {
        for ((name, nanoseconds) in listOf("a" to 1L, "b" to 2L, "c" to 3L)) {
            send("PUT", "/$name", "x")
            val time = Instant.ofEpochSecond(1_700_000_000, nanoseconds)
            Files.setLastModifiedTime(directory.resolve(name), FileTime.from(time))
        }
        val modified = "<k:modified xmlns:k='tag:bouckaert.io,2026:kdav'/>"
        val isFirst = compare("lt", "2023-11-14T22:13:20.000000002Z", property = modified)
        assertEquals(listOf("/a"), found("<and>$files$isFirst</and>"))
        val order = "<order><prop>$modified</prop><descending/></order>"
        assertEquals(listOf("/c", "/b", "/a"), search(searchBody(files, order = order)).hrefs)
    }

    @Test
    fun `what the user may not look into is not found`() = webDavTest {
        for (name in listOf("c", "d")) directory.resolve(name).createDirectory()
        for (path in listOf("/c/a", "/d/a")) send("PUT", path, "x")
        Files.setPosixFilePermissions(directory.resolve("c"), PosixFilePermissions.fromString("-wx------"))
        assertEquals(listOf("/d/a"), found(files))
        assertEquals(listOf("/", "/c/", "/d/"), found("<is-collection/>"))
        assertEquals("HTTP/1.1 403 Forbidden", invalidScope("/c/"))
        assertEquals(403, requestSearch(searchBody(scopes = scope("/d/")), "/c/").status.value)
    }

    private suspend fun WebDavTestScope.invalidScope(href: String): String? {
        val response = requestSearch(searchBody(scopes = scope(href)))
        assertEquals(409, response.status.value)
        return Regex("HTTP/1.1 [^<]*").find(response.bodyAsText())?.value
    }

    @Test
    fun `scopes that are not a place on this server`() = webDavTest {
        send("PUT", "/a", "x")
        redirect("/ref", "/")
        for ((href, status) in listOf("/a%2Fb" to 400, "/%zz" to 400, "/a/b" to 404, "/ref/a" to 404, "/#x" to 400)) {
            assertTrue(invalidScope(href)!!.startsWith("HTTP/1.1 $status "), href)
        }
    }

    @Test
    fun `a request for a redirect reference is redirected`() = webDavTest {
        send("MKCOL", "/c")
        redirect("/ref", "/c/")
        assertEquals(302, requestSearch(searchBody(), "/ref").status.value)
    }

    @Test
    fun `principals can be searched`() = pretendUsersTest(defaultUser = "alice") {
        val scope = scope("/.kdav-principals/users/")
        val name = search(searchBody(compare("eq", "alice", property = "<displayname/>"), scope)).hrefs
        assertEquals(hrefs("/", "current-user-principal"), name)
        assertEquals(405, requestSearch(searchBody(scopes = scope), "/.kdav-principals/users/").status.value)
    }

    @Test
    fun `properties that are missing can be left out`() = webDavTest {
        send("PUT", "/a", "x")
        val body = searchBody(select = "<prop><getetag/><x:x/></prop>", scopes = scope("/a"))
        val response = send("SEARCH", "/", body) { headers["Prefer"] = "return=minimal" }
        assertEquals("return=minimal", response.headers["Preference-Applied"])
        assertEquals(emptyMap(), multiStatus(response).properties("/a", 404))
    }

    @Test
    fun `a condition can have only so many operators`() = webDavTest {
        val part = "<is-collection/>"
        assertEquals(listOf("/"), found("<and>${part.repeat(999)}</and>"))
        assertEquals(422, requestSearch(searchBody("<and>${part.repeat(1000)}</and>")).status.value)
        val nested = "<not>".repeat(150) + part + "</not>".repeat(150)
        assertEquals(listOf("/"), found(nested))
    }

    @Test
    fun `patterns can have only so many characters together`() = webDavTest {
        filesWith("/a" to "a".repeat(1000))
        assertEquals(listOf("/a"), found(compare("like", "a".repeat(1000))))
        val pattern = compare("like", "%" + "a".repeat(999))
        assertEquals(listOf("/a"), found("<and>${pattern.repeat(2)}</and>"))
        assertEquals(422, requestSearch(searchBody("<and>${pattern.repeat(3)}</and>")).status.value)
    }

    @Test
    fun `a property that is repeated in the order counts only once`() = webDavTest {
        filesWith("/a" to "x", "/b" to "X", "/c" to "a")
        val order = "<order caseless='yes'><prop><x:x/></prop></order>"
        val opposite = "<order caseless='yes'><prop><x:x/></prop><descending/></order>"
        val caseful = "<order><prop><x:x/></prop></order>"
        assertEquals(listOf("/c", "/b", "/a"), sorted(order + opposite.repeat(98) + caseful))
        // Values that are the same have to be compared to the end, which would take very long to do 100 times.
        filesWith(*Array(150) { "/$it" to "x".repeat(30_000) })
        val time = measureTime { assertEquals(153, sorted(order.repeat(100)).size) }
        assertTrue(time.inWholeSeconds < 10, "took $time")
    }

    @Test
    fun `a search can have only so many scopes, and looks at each place once`() {
        var listings = 0
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun members(path: ResourcePath) = store.members(path).also { listings++ }
            }
        }
        webDavTest(wrap = wrap) {
            send("PUT", "/a", "x")
            val scopes = listOf(scope("/", "0"), scope("/", "1"), scope("/"), scope("http://localhost/"))
            assertEquals(listOf("/", "/a"), search(searchBody(scopes = scopes.joinToString("").repeat(25))).hrefs)
            assertEquals(1, listings)
            assertEquals(422, requestSearch(searchBody(scopes = scope("/").repeat(101))).status.value)
        }
    }

    @Test
    fun `values of different kinds are not mixed in the order`() = webDavTest {
        filesWith("/text" to "5", "/structure" to "<x:y/>", "/none" to null)
        for ((path, type, value) in listOf(
            Triple("/ten", "integer", "10"), Triple("/nine", "decimal", "9.5"), Triple("/date", "date", "2026-01-01"),
            Triple("/true", "boolean", "true"), Triple("/real", "double", "-INF"),
        )) {
            send("PUT", path, "x")
            setProperty(path, "<x:x xsi:type='xs:$type'>$value</x:x>")
        }
        val expected = listOf("/none", "/structure", "/true", "/nine", "/ten", "/real", "/date", "/text")
        assertEquals(expected, sorted("<order><prop><x:x/></prop></order>"))
    }

    /**
     * Each of these types is compared only with itself. Times are in the order that they would have on
     * [any one day](https://www.w3.org/TR/xmlschema-2/#time), so there it is the next one in UTC that counts as later.
     */
    @Test
    fun `dates and times have one order, however they are mixed`() = webDavTest {
        val values = listOf(
            "date" to "2026-01-01", "date" to "2026-01-02Z",
            "dateTime" to "2026-01-01T01:00:00+05:00", "dateTime" to "2026-01-01T00:00:00Z",
            "dateTime" to "2026-01-01T23:00:00-05:00", "dateTime" to "2026-01-02T05:00:00",
            "time" to "01:00:00+05:00", "time" to "05:00:00+05:00", "time" to "00:30:00", "time" to "05:30:00Z",
            "time" to "01:00:00-05:00", "time" to "22:00:00-05:00", "time" to "23:00:00-05:00",
        )
        val scalars = values.map { (type, value) -> assertNotNull(scalar(type, value), value) }
        for ((i, one) in scalars.withIndex()) for ((j, other) in scalars.withIndex()) {
            assertEquals(i.compareTo(j), one.compareTo(other).sign, "${values[i]} ${values[j]}")
        }
        val paths = values.indices.map { "/%02d".format(it) }
        for (i in values.indices.shuffled(Random(1))) {
            val (type, value) = values[i]
            send("PUT", paths[i], "x")
            setProperty(paths[i], "<x:x xsi:type='xs:$type'>$value</x:x>")
        }
        assertEquals(paths, sorted("<order><prop><x:x/></prop></order>"))
    }

    @Test
    fun `the order of many files`() = webDavTest {
        val random = Random(1)
        val sizes = (0 until 150).associate { "/$it" to random.nextInt(12) }
        for ((path, size) in sizes) send("PUT", path, "x".repeat(size))
        val length = "<prop><getcontentlength/></prop>"
        for (direction in listOf("ascending", "descending")) for (limit in listOf(null, "1", "20", "150", "151")) {
            val body = searchBody(files, order = "<order>$length<$direction/></order>", limit = limit)
            val found = search(body).hrefs
            val expected = sizes.values.sorted().let { if (direction == "descending") it.reversed() else it }
            assertEquals(expected.take(limit?.toInt() ?: 150), found.map { sizes.getValue(it) }, "$direction $limit")
            assertEquals(found.size, found.toSet().size)
        }
    }

    @Test
    fun `values of types`() {
        for ((type, valid, invalid) in listOf(
            Triple("integer", "0 -1 +5 007", "1.0 1e3 - 0x1 ١"),
            Triple("byte", "127 -128", "128 -129"),
            Triple("unsignedLong", "18446744073709551615 0", "18446744073709551616 -1"),
            Triple("positiveInteger", "1", "0 -0"),
            Triple("decimal", "1 1.5 -.5 5.", "1e3 . INF"),
            Triple("double", "1 1e3 -1.5E-3 INF -INF", "NaN inf 1e 1f 0x1p3"),
            Triple("boolean", "true false 1 0", "TRUE yes"),
            Triple("date", "2026-12-25 2026-12-25Z 2026-12-25+11:00", "2026-02-30 2026-12 25-12-2026"),
            Triple("dateTime", "2026-12-25T10:00:00 2026-12-25T10:00:00.123456789Z", "2026-12-25 2026-12-25T25:00:00Z"),
            Triple("time", "10:00:00 10:00:00.5Z", "10:00 2026-12-25"),
        )) {
            for (value in valid.split(' ')) {
                val scalar = assertNotNull(scalar(type, value), "$type $value")
                assertEquals(0, assertNotNull(scalar(type, " $value\n")).compareTo(scalar))
            }
            for (value in invalid.split(' ') + "") assertNull(scalar(type, value), "$type $value")
        }
    }

    /** Making sense of one takes time that grows with the square of its length, for each file and each comparison. */
    @Test
    fun `numbers and times that are too long are only text`() = webDavTest {
        val digits = "7".repeat(900_000)
        for ((type, start) in listOf("integer" to "", "decimal" to "0.", "double" to "", "time" to "10:00:00.")) {
            assertNotNull(scalar(type, start + digits.take(900)), type)
            assertNull(scalar(type, start + digits), type)
        }
        send("PUT", "/a", "x".repeat(8))
        val length = "<getcontentlength/>"
        val time = measureTime {
            assertEquals(listOf("/a"), found(compare("gt", digits, property = length))) // 8 comes after 7
            assertEquals(emptyList(), found(compare("lt", digits, property = length)))
        }
        assertTrue(time.inWholeSeconds < 10, "took $time")
        assertEquals(422, requestSearch(searchBody(compareTyped("gt", "xs:integer", digits.take(2000), length))).status.value)
    }

    /** The spaces make that slow enough to see it. Without them it is still most of the work for a file. */
    @Test
    fun `a literal that is no value of a type is looked at only once`() {
        val literal = " ".repeat(1_000_000) + "tomorrow"
        val where = "<where xmlns='DAV:' xmlns:x='urn:x'>${compare("gt", literal)}</where>"
        val condition = parseXml(where.toByteArray()).condition()
        val date = PropertyValue("2026-12-25", datatype = "date")
        val file = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Described::class.java)) { _, _, _ -> date }
        val time = measureTime { repeat(5_000) { assertEquals(true, condition.test(file as Described)) } }
        assertTrue(time.inWholeSeconds < 5, "took $time")
    }

    @Test
    fun `the order of values`() {
        for ((type, values) in listOf(
            "decimal" to "-1.5 0 0.1 0.10 9 10 1000000000000000000000",
            "double" to "-INF -1 -0 0 1e-3 5 1e3 INF",
            "dateTime" to "2026-01-01T12:00:00+11:00 2026-01-01T02:00:00 2026-01-01T02:00:00Z 2026-01-01T02:00:00.1Z",
            "date" to "0001-01-01 2025-12-31 2026-01-01",
            "time" to "00:00:00 09:59:59.9 10:00:00",
            "boolean" to "false 0 true 1",
            "string" to "A Z a aa ab b é \uFF5E \uD83D\uDE00", // not the order of UTF-16 at the end
        )) {
            val same = setOf("0.1 0.10", "-0 0", "2026-01-01T02:00:00 2026-01-01T02:00:00Z", "false 0", "true 1")
            val scalars = values.split(' ').map { it to scalar(type, it)!! }
            for ((i, first) in scalars.withIndex()) for ((j, second) in scalars.withIndex()) {
                val names = listOf(minOf(i, j), maxOf(i, j)).joinToString(" ") { scalars[it].first }
                val expected = if (names in same) 0 else i.compareTo(j)
                assertEquals(expected, first.second.compareTo(second.second).coerceIn(-1, 1), "$type $names")
            }
        }
    }

    @Test
    fun `patterns match what the same regular expression does`() {
        val random = Random(1)
        repeat(20_000) {
            fun text(characters: String) = (1..random.nextInt(8)).joinToString("") { "${characters.random(random)}" }
            val pattern = text("ab%_%")
            val value = text("ab")
            val regex = pattern.replace("%", ".*").replace("_", ".").toRegex()
            assertEquals(regex.matches(value), Pattern(pattern, false).matches(value), "$pattern $value")
        }
        // This would take forever if every way to match it was tried.
        assertTrue(!Pattern("%a".repeat(5000) + "b", false).matches("a".repeat(30_000)))
    }

    @Test
    fun `a search that makes no sense is refused`() = webDavTest {
        val order = "<order><prop><x:x/></prop>%s</order>"
        val bodies = mapOf(
            searchBody("") to 400,
            searchBody("<not/>") to 400,
            searchBody("<and/>") to 400,
            searchBody("<is-collection/><is-collection/>") to 400,
            searchBody(compare("like", "a\\")) to 400,
            searchBody(compare("like", "\\a")) to 400,
            searchBody(compareTyped("eq", "xs:integer", "one")) to 422,
            searchBody(compareTyped("eq", "xs:duration", "P1D")) to 422,
            searchBody(order = "") to 400,
            searchBody(order = order.format("<ascending/><descending/>")) to 400,
            searchBody(order = "<order><score/></order>") to 422,
            searchBody(scopes = scope("/", "2")) to 400,
            searchBody(scopes = "<scope><href>/</href></scope>") to 400,
        )
        for ((body, status) in bodies) assertEquals(status, requestSearch(body).status.value, body)
    }

    @Test
    fun `a pattern does not say anything about what is not text`() = webDavTest {
        filesWith("/text" to "a", "/structure" to "<x:y/>", "/none" to null)
        val matches = compare("like", "%")
        assertEquals(listOf("/text"), found(matches))
        assertEquals(emptyList(), found("<not>$matches</not>"))
    }

    @Test
    fun `a value of an unknown type is only text`() = webDavTest {
        send("PUT", "/a", "x")
        setProperty("/a", "<x:x xsi:type='xs:duration'>P1D</x:x>")
        assertEquals(listOf("/a"), found(compare("eq", "P1D")))
    }

    @Test
    fun `a float is less precise than a double`() {
        val (one, other) = "0.1" to "0.10000000001"
        assertEquals(0, scalar("float", one)!!.compareTo(scalar("float", other)!!))
        assertTrue(scalar("double", one)!! < scalar("double", other)!!)
    }

    @Test
    fun `something that is deleted while results are sorted is left out`() {
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                // Only the paths of the results are kept, so each is looked up again at the end.
                override suspend fun find(path: ResourcePath): Resource? =
                    store.find(path).takeUnless { path.segments == listOf("b") }
            }
        }
        webDavTest(wrap = wrap) {
            for (path in listOf("/a", "/b", "/c")) send("PUT", path, "x")
            val body = searchBody(files, order = "<order><prop><getcontentlength/></prop></order>")
            assertEquals(listOf("/a", "/c"), search(body).hrefs)
        }
    }

    @Test
    fun `a value that is not of its own type is only text`() = webDavTest {
        send("PUT", "/a", "x")
        // PROPPATCH refuses this, but another program can store anything.
        val property = parseXml(
            ("<x xmlns='urn:x' xmlns:xs='http://www.w3.org/2001/XMLSchema' xsi:type='xs:integer' " +
                "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'>many</x>").toByteArray(),
        )
        testStore(directory).updateProperties(ResourcePath(listOf("a"))) { mapOf(property.qName to property) }
        assertEquals(listOf("/a"), found(compare("gt", "5"))) // although 5 could be an integer
        assertEquals(listOf("/a"), found(compare("eq", "many")))
    }

    @Test
    fun `a scope that cannot be looked at is reported`() {
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun members(path: ResourcePath) =
                    if (path.isRoot) store.members(path) else throw StoreException(Reason.NotPermitted)
            }
        }
        webDavTest(wrap = wrap) {
            send("MKCOL", "/c")
            val response = requestSearch(searchBody(scopes = scope("/", "1") + scope("/c", "1")))
            assertEquals(409, response.status.value)
            val body = response.bodyAsText()
            val problems = Regex("HTTP/1.1 [^<]*").findAll(body).map { it.value }
            assertEquals(listOf("HTTP/1.1 403 Forbidden"), problems.toList())
        }
    }
}
