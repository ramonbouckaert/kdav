package io.bouckaert.kdav.standards.rfc5323

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.compare
import io.bouckaert.kdav.compareTyped
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.filesWith
import io.bouckaert.kdav.found
import io.bouckaert.kdav.nextVersion
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.requestSearch
import io.bouckaert.kdav.scope
import io.bouckaert.kdav.search
import io.bouckaert.kdav.searchBody
import io.bouckaert.kdav.setProperty
import io.bouckaert.kdav.sorted
import io.bouckaert.kdav.versionedFile
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.writeText
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The `DAV:basicsearch` grammar (RFC 5323 section 5 and appendix A). */
class BasicSearchTest {
    /** Matches every resource, matches none, or is unknown for all of them. */
    private val isTrue = "<is-defined><prop><resourcetype/></prop></is-defined>"
    private val isFalse = "<is-defined><prop><x:missing/></prop></is-defined>"
    private val isUnknown = compare("eq", "1", property = "<x:missing/>")

    private suspend fun WebDavTestScope.createTree() {
        for (path in listOf("/c", "/c/d")) send("MKCOL", path)
        for (path in listOf("/a", "/c/b", "/c/d/e")) send("PUT", path, "x")
    }

    private suspend fun WebDavTestScope.searched(scope: String, path: String = "/") =
        search(searchBody(scopes = scope), path).hrefs.sorted()

    @Test
    fun `5_2 the parts that are required`() = webDavTest {
        val query = searchBody()
        for (part in listOf("select", "from", "scope", "href", "depth")) {
            val body = query.replace(Regex("<$part>.*</$part>"), "")
            assertTrue(body != query)
            assertEquals(400, requestSearch(body).status.value, body)
        }
        for (body in listOf(
            searchBody(where = ""), searchBody(where = isTrue + isTrue), searchBody(where = "<and/>"),
            searchBody(where = "<or/>"), searchBody(where = "<not/>"), searchBody(where = "<not>$isTrue$isTrue</not>"),
            searchBody(where = "<eq><prop><x:x/></prop></eq>"), searchBody(where = "<eq><literal>x</literal></eq>"),
            searchBody(where = "<eq><prop><x:x/><x:y/></prop><literal/></eq>"), searchBody(where = "<is-defined/>"),
            searchBody(where = "<like><prop><x:x/></prop></like>"), searchBody(order = ""), searchBody(limit = ""),
            searchBody(order = "<order/>"), searchBody(limit = "-1"), searchBody(limit = "many"),
            searchBody(select = ""), searchBody(scopes = scope("/", "2")),
        )) {
            assertEquals(400, requestSearch(body).status.value, body)
        }
    }

    @Test
    fun `5_2_1 the example`() = webDavTest {
        send("MKCOL", "/container1")
        for ((name, size) in listOf("a" to 10_002, "b" to 10_000, "c" to 10_001, "d" to 9)) {
            send("PUT", "/container1/$name", "x".repeat(size))
        }
        val body = """
            <d:searchrequest xmlns:d="DAV:">
              <d:basicsearch>
                <d:select>
                  <d:prop><d:getcontentlength/></d:prop>
                </d:select>
                <d:from>
                  <d:scope>
                    <d:href>/container1/</d:href>
                    <d:depth>infinity</d:depth>
                  </d:scope>
                </d:from>
                <d:where>
                  <d:gt>
                    <d:prop><d:getcontentlength/></d:prop>
                    <d:literal>10000</d:literal>
                  </d:gt>
                </d:where>
                <d:orderby>
                  <d:order>
                    <d:prop><d:getcontentlength/></d:prop>
                    <d:ascending/>
                  </d:order>
                </d:orderby>
              </d:basicsearch>
            </d:searchrequest>
        """.trimIndent()
        val result = search(body)
        assertEquals(listOf("/container1/c", "/container1/a"), result.hrefs)
        assertEquals(listOf("10001", "10002"), result.hrefs.map { result.value(it, "getcontentlength") })
    }

    @Test
    fun `5_3 select can ask for all properties`() = webDavTest {
        filesWith("/a" to "1")
        val result = search(searchBody(scopes = scope("/a"), select = "<allprop/>"))
        assertEquals(propfind("/a").properties("/a").keys, result.properties("/a").keys)
    }

    @Test
    fun `5_4 the depth of the scope`() = webDavTest {
        createTree()
        assertEquals(listOf("/c/"), searched(scope("/c/", "0")))
        assertEquals(listOf("/c/", "/c/b", "/c/d/"), searched(scope("/c/", "1")))
        assertEquals(listOf("/c/", "/c/b", "/c/d/", "/c/d/e"), searched(scope("/c/", "infinity")))
        for (depth in listOf("0", "1", "infinity")) assertEquals(listOf("/a"), searched(scope("/a", depth)))
    }

    @Test
    fun `5_4 a redirect reference in the scope stands for itself`() = webDavTest {
        createTree()
        redirect("/c/ref", "/a")
        assertEquals(listOf("/c/", "/c/b", "/c/d/", "/c/d/e", "/c/ref"), searched(scope("/c/")))
        assertEquals(listOf("/c/ref"), searched(scope("/c/ref")))
        val result = search(searchBody(isTrue, scope("/c/ref"), select = "<prop><resourcetype/></prop>"))
        assertEquals("redirectref", result.properties("/c/ref").values.single().firstChild.localName)
    }

    @Test
    fun `5_4 versions in the scope`() = webDavTest {
        createTree()
        val versions = listOf(versionedFile("/c/v", "1"), nextVersion("/c/v", "2"))
        val scope = scope("/c/", more = "<include-versions/>")
        val others = listOf("/c/", "/c/b", "/c/d/", "/c/d/e", "/c/v")
        assertEquals((versions + others).sorted(), searched(scope))
        assertEquals(others, searched(scope("/c/")))
        val isOld = "<is-defined><prop><version-name/></prop></is-defined>"
        assertEquals(versions.toSet(), search(searchBody(isOld, scope)).hrefs.toSet())
    }

    @Test
    fun `5_4_1 a relative scope is relative to the request-URI`() = webDavTest("/dav") {
        for (path in listOf("/dav/c", "/dav/c/d")) send("MKCOL", path)
        for (path in listOf("/dav/a", "/dav/c/b", "/dav/c/d/e")) send("PUT", path, "x")
        for ((reference, found) in listOf(
            "" to "/dav/c/", "." to "/dav/c/", "d/" to "/dav/c/d/", "d" to "/dav/c/d/", "b" to "/dav/c/b",
            "../a" to "/dav/a", "/dav/a" to "/dav/a", "http://localhost/dav/a" to "/dav/a", ".." to "/dav/",
        )) {
            assertEquals(listOf(found), searched(scope(reference, "0"), "/dav/c/"), reference)
        }
        assertEquals(409, requestSearch(searchBody(scopes = scope("/")), "/dav/c/").status.value)
    }

    @Test
    fun `5_5 without a condition everything in the scope matches`() = webDavTest {
        createTree()
        assertEquals(listOf("/", "/a", "/c/", "/c/b", "/c/d/", "/c/d/e"), found(null))
    }

    @Test
    fun `5_5_2 an operator that is not supported`() = webDavTest {
        for (operator in listOf("<x:near/>", "<near/>", "<not><x:near/></not>", "<and>$isFalse<x:near/></and>")) {
            assertEquals(422, requestSearch(searchBody(operator)).status.value, operator)
        }
    }

    @Test
    fun `5_5_3 an empty string is not NULL, and less than any other`() = webDavTest {
        filesWith("/empty" to "", "/a" to "a", "/none" to null)
        val isDefined = "<is-defined><prop><x:x/></prop></is-defined>"
        assertEquals(listOf("/a", "/empty"), found(isDefined))
        assertEquals(listOf("/empty"), found(compare("eq", "")))
        assertEquals(listOf("/empty"), found(compare("lt", "a")))
    }

    @Test
    fun `5_5_4 a property with elements in it cannot be compared`() = webDavTest {
        filesWith("/a" to "<x:y>1</x:y>", "/b" to "1")
        for (condition in listOf(compare("eq", "1"), "<not>${compare("eq", "2")}</not>", compare("lte", "1"))) {
            assertEquals(listOf("/b"), found(condition), condition)
        }
        assertEquals(emptyList(), found(compare("eq", "", property = "<resourcetype/>")))
        assertEquals(listOf("/a", "/b"), found("<is-defined><prop><x:x/></prop></is-defined>"))
    }

    @Test
    fun `5_5_5 and 5_5_6 the examples`() = webDavTest {
        for ((name, size) in listOf("a.gif" to 100, "b.gif" to 4097, "c.png" to 4097)) {
            directory.resolve(name).writeText("x".repeat(size)) // the name says what type it is
        }
        assertEquals(listOf("/a.gif"), found(compare("eq", "100", property = "<getcontentlength/>")))
        val type = compare("eq", "image/gif", property = "<getcontenttype/>")
        assertEquals(
            listOf("/b.gif"),
            found("<and>$type${compare("gt", "4096", property = "<getcontentlength/>")}</and>"),
        )
    }

    @Test
    fun `5_6 results are in order, with NULL first`() = webDavTest {
        filesWith("/b" to "b", "/none" to null, "/empty" to "", "/c" to "c", "/a" to "a")
        val property = "<prop><x:x/></prop>"
        val expected = listOf("/none", "/empty", "/a", "/b", "/c")
        assertEquals(expected, sorted("<order>$property</order>"))
        assertEquals(expected, sorted("<order>$property<ascending/></order>"))
        assertEquals(expected.reversed(), sorted("<order>$property<descending/></order>"))
    }

    @Test
    fun `5_6 earlier comparisons are more significant`() = webDavTest {
        for ((path, author, size) in listOf(
            Triple("/1", "Smith", 5), Triple("/2", "Jones", 5), Triple("/3", "Smith", 10), Triple("/4", "Jones", 9),
        )) {
            send("PUT", path, "x".repeat(size))
            setProperty(path, "<x:x>$author</x:x>")
        }
        // By author, and for each the largest first. As text, 9 would come after 10.
        val order = "<order><prop><x:x/></prop><ascending/></order>" +
            "<order><prop><getcontentlength/></prop><descending/></order>"
        assertEquals(listOf("/4", "/2", "/3", "/1"), sorted(order))
    }

    @Test
    fun `5_6 and 5_18 the order can ignore case`() = webDavTest {
        filesWith("/1" to "b", "/2" to "A", "/3" to "a", "/4" to "B", "/5" to "c")
        val more = "<order><prop><getcontentlength/></prop></order>"
        val caseless = sorted("<order caseless='yes'><prop><x:x/></prop></order>$more")
        assertEquals(listOf(setOf("/2", "/3"), setOf("/1", "/4"), setOf("/5")), caseless.chunked(2).map { it.toSet() })
        assertEquals(listOf("/2", "/4", "/3", "/1", "/5"), sorted("<order caseless='no'><prop><x:x/></prop></order>"))
    }

    @Test
    fun `5_7 and appendix A, three-valued logic`() = webDavTest {
        send("PUT", "/a", "x")
        val values = mapOf("T" to isTrue, "F" to isFalse, "U" to isUnknown)
        // An operator has one of three values. It is true if it matches, and false if its opposite does.
        suspend fun value(condition: String) = when {
            found(condition) == listOf("/", "/a") -> "T"
            found("<not>$condition</not>") == listOf("/", "/a") -> "F"
            else -> "U"
        }
        for ((name, condition) in values) assertEquals(name, value(condition))
        assertEquals(listOf("F", "T", "U"), values.values.map { value("<not>$it</not>") })
        val and = listOf("TT" to "T", "TF" to "F", "FF" to "F", "UT" to "U", "UF" to "F", "UU" to "U")
        val or = listOf("TT" to "T", "TF" to "T", "FF" to "F", "UT" to "T", "UF" to "U", "UU" to "U")
        for ((operator, table) in listOf("and" to and, "or" to or)) for ((operands, expected) in table) {
            for (order in listOf(operands, operands.reversed())) {
                val parts = order.map { values.getValue("$it") }.joinToString("")
                assertEquals(expected, value("<$operator>$parts</$operator>"), "$operator $order")
            }
        }
        assertEquals("T", value("<and>$isTrue</and>"))
        assertEquals("U", value("<and>$isTrue$isTrue$isUnknown</and>"))
    }

    @Test
    fun `5_8 and 5_9 comparisons`() = webDavTest {
        filesWith("/a" to "a", "/b" to "b", "/c" to "c", "/none" to null)
        val expected = mapOf(
            "eq" to listOf("/b"), "lt" to listOf("/a"), "lte" to listOf("/a", "/b"),
            "gt" to listOf("/c"), "gte" to listOf("/b", "/c"),
        )
        for ((operator, found) in expected) {
            assertEquals(found, found(compare(operator, "b")), operator)
            // For the file without the property, the answer is unknown, and so is the opposite.
            val others = listOf("/a", "/b", "/c") - found.toSet()
            assertEquals(others, found("<not>${compare(operator, "b")}</not>"), operator)
        }
    }

    @Test
    fun `5_10 a literal is a string, whose white space matters`() = webDavTest {
        filesWith("/a" to "10", "/b" to "9", "/c" to " 10 ", "/d" to "10.0")
        assertEquals(listOf("/a"), found(compare("eq", "10")))
        assertEquals(listOf("/c"), found(compare("eq", " 10 ")))
        assertEquals(listOf("/a", "/c", "/d"), found(compare("lt", "9")))
    }

    @Test
    fun `5_10 lengths are numbers`() = webDavTest {
        for (size in listOf(9, 10, 100)) send("PUT", "/$size", "x".repeat(size))
        assertEquals(listOf("/9"), found(compare("lt", "10", property = "<getcontentlength/>")))
        assertEquals(listOf("/10", "/100"), found(compare("gte", "010", property = "<getcontentlength/>")))
    }

    @Test
    fun `5_10 dates are dates`() = webDavTest {
        for ((name, time) in listOf("old" to "2001-09-09T01:46:40.5Z", "new" to "2026-02-03T04:05:06Z")) {
            send("PUT", "/$name", "x")
            Files.setLastModifiedTime(directory.resolve(name), FileTime.from(Instant.parse(time)))
        }
        val files = "<not><is-collection/></not>"
        suspend fun modified(operator: String, time: String) =
            found("<and>$files${compare(operator, time, property = "<getlastmodified/>")}</and>")
        assertEquals(listOf("/old"), modified("lt", "2026-02-03T04:05:06Z"))
        assertEquals(listOf("/new"), modified("eq", "2026-02-03T04:05:06Z"))
        assertEquals(listOf("/new"), modified("eq", "2026-02-03T15:05:06+11:00"))
        assertEquals(listOf("/old"), modified("eq", "2001-09-09T01:46:40Z")) // the property has whole seconds
        assertEquals(listOf("/new"), modified("gt", "2002-01-01T00:00:00Z"))
        assertEquals(listOf("/old", "/new"), sorted("<order><prop><getlastmodified/></prop></order>"))
        val isNew = compare("gt", Instant.now().minusSeconds(86400).toString(), property = "<creationdate/>")
        assertEquals(listOf("/new", "/old"), found("<and>$files$isNew</and>"))
    }

    @Test
    fun `5_10 a literal can be of the type that the property has`() = webDavTest {
        filesWith("/untyped" to "9")
        for (value in listOf("9", "10")) {
            send("PUT", "/$value", "x")
            setProperty("/$value", "<x:x xsi:type='xs:integer'>$value</x:x>")
        }
        assertEquals(listOf("/9"), found(compare("lt", "10")))
        assertEquals(listOf("/10", "/9", "/untyped"), found(compare("lt", "many"))) // not a number, so all are text
    }

    @Test
    fun `5_11_1 the example of a typed literal`() = webDavTest {
        filesWith("/a" to "-1", "/b" to "01", "/c" to "3", "/d" to "test", "/e" to null)
        val condition = compareTyped("lt", "xs:integer", "3")
        assertEquals(listOf("/a", "/b"), found(condition))
        assertEquals(listOf("/c"), found("<not>$condition</not>"))
    }

    @Test
    fun `5_11 types`() = webDavTest {
        filesWith("/a" to "1", "/b" to "1.50", "/c" to "true", "/d" to "2026-01-01", "/e" to "1e3")
        for ((type, literal, found) in listOf(
            Triple("xs:decimal", "1.5", listOf("/b")), Triple("xs:boolean", "1", listOf("/a", "/c")),
            Triple("xs:date", "2026-01-01Z", listOf("/d")), Triple("xs:double", "1000", listOf("/e")),
            Triple("xs:string", "1", listOf("/a")), Triple("xs:byte", "1", listOf("/a")),
        )) {
            assertEquals(found, found(compareTyped("eq", type, literal)), type)
        }
        // The default is a string.
        assertEquals(listOf("/a"), found("<eq><prop><x:x/></prop><typed-literal>1</typed-literal></eq>"))
    }

    @Test
    fun `5_11 an unknown type, or a value that does not have it`() = webDavTest {
        for ((type, literal) in listOf(
            "x:integer" to "1", "integer" to "1", "xs:number" to "1", "" to "1", "xs:integer" to "one",
            "xs:byte" to "128", "xs:dateTime" to "2026-01-01",
        )) {
            assertEquals(422, requestSearch(searchBody(compareTyped("eq", type, literal))).status.value, type)
        }
    }

    @Test
    fun `5_12 the language of a property`() = webDavTest {
        filesWith("/none" to null, "/unknown" to "x")
        for (language in listOf("en", "EN-gb", "fr", "eng")) {
            send("PUT", "/$language", "x")
            setProperty("/$language", "<x:x xml:lang='$language'>x</x:x>")
        }
        val isDefined = "<language-defined><prop><x:x/></prop></language-defined>"
        assertEquals(listOf("/EN-gb", "/en", "/eng", "/fr"), found(isDefined))
        assertEquals(listOf("/unknown"), found("<not>$isDefined</not>"))
        val matches = compare("language-matches", "en")
        assertEquals(listOf("/EN-gb", "/en"), found(matches))
        assertEquals(listOf("/eng", "/fr", "/unknown"), found("<not>$matches</not>"))
        assertEquals(listOf("/EN-gb"), found(compare("language-matches", "en-GB")))
        // Section 5.12.3.
        assertEquals(listOf("/EN-gb", "/en", "/unknown"), found("<or><not>$isDefined</not>$matches</or>"))
    }

    @Test
    fun `5_13 is-collection`() = webDavTest {
        createTree()
        assertEquals(listOf("/", "/c/", "/c/d/"), found("<is-collection/>"))
        assertEquals(listOf("/a", "/c/b", "/c/d/e"), found("<not><is-collection/></not>"))
    }

    @Test
    fun `5_14 is-defined`() = webDavTest {
        filesWith("/a" to "1", "/b" to null)
        suspend fun defined(name: String) = found("<is-defined><prop><$name/></prop></is-defined>")
        assertEquals(listOf("/a"), defined("x:x"))
        assertEquals(listOf("/a", "/b"), defined("getcontentlength"))
        assertEquals(listOf("/", "/a", "/b"), defined("resourcetype"))
        assertEquals(emptyList(), defined("displayname"))
    }

    @Test
    fun `5_15 like`() = webDavTest {
        filesWith(
            "/1" to "abc", "/2" to "ac", "/3" to "a%c", "/4" to "a_c", "/5" to "a\\c", "/6" to "a\nc", "/7" to "",
            "/8" to "ABC", "/9" to "a\uD83D\uDE00c", "/none" to null,
        )
        for ((pattern, found) in listOf(
            "abc" to "1", "a_c" to "1 3 4 5 6 9", "a%c" to "1 2 3 4 5 6 9", "a\\%c" to "3", "a\\_c" to "4",
            "a\\\\c" to "5", "%" to "1 2 3 4 5 6 7 8 9", "" to "7", "_" to "", "__" to "2", "%b%" to "1",
            "a%" to "1 2 3 4 5 6 9", "%c%c%" to "", "___" to "1 3 4 5 6 8 9",
            "a\uD83D\uDE00%" to "9",
        )) {
            val paths = found.split(' ').filter { it.isNotEmpty() }.map { "/$it" }
            assertEquals(paths, found(compare("like", pattern)), pattern)
        }
        assertEquals(listOf("/1", "/8"), found(compare("like", "aB_", "caseless='yes'")))
        assertEquals(400, requestSearch(searchBody(compare("like", "a\\b"))).status.value)
    }

    @Test
    fun `5_15_2 the example of like`() = webDavTest {
        for (name in listOf("a.gif", "b.png", "c.txt")) directory.resolve(name).writeText("x")
        val condition = compare("like", "image/%", "caseless='yes'", "<getcontenttype/>")
        assertEquals(listOf("/a.gif", "/b.png"), found(condition))
    }

    @Ignore("D-5323-1: ZFS has no index of contents, so each search would read every file")
    @Test
    fun `5_16 contains searches the contents of files, and gives each result a score`() = webDavTest {
        send("PUT", "/a", "Peter Forsberg")
        send("PUT", "/b", "somebody else")
        val response = requestSearch(
            searchBody("<contains>Peter</contains>", order = "<order><score/><descending/></order>"),
        )
        assertEquals(207, response.status.value)
        val result = parseXml(response.bodyAsBytes()).childElements.single()
        assertEquals("/a", result.child(davName("href"))?.textContent)
        assertContains(0..10_000, result.child(davName("score"))?.textContent?.toInt())
    }

    @Test
    fun `5_17 the result can be limited`() = webDavTest {
        filesWith("/a" to "3", "/b" to "1", "/c" to "2")
        val files = "<not><is-collection/></not>"
        for ((limit, size) in listOf("0" to 0, "1" to 1, "2" to 2, "3" to 3, "4" to 3, "99999999999" to 3)) {
            assertEquals(size, search(searchBody(files, limit = limit)).hrefs.size, limit)
        }
        // Section 5.17.1: the ones that order highest.
        val order = "<order><prop><x:x/></prop></order>"
        assertEquals(listOf("/b", "/c"), search(searchBody(files, order = order, limit = "2")).hrefs)
        assertEquals(emptyList(), search(searchBody(files, order = order, limit = "0")).hrefs)
    }

    @Test
    fun `5_18 caseless`() = webDavTest {
        filesWith("/a" to "Straße", "/b" to "STRASSE", "/c" to "strasse", "/f" to "STRAẞE")
        filesWith("/d" to "ΌΣΟΣ", "/e" to "όσος")
        assertEquals(listOf("/a", "/b", "/c", "/f"), found(compare("eq", "strasse", "caseless='yes'")))
        assertEquals(listOf("/d", "/e"), found(compare("eq", "Όσοσ", "caseless='yes'")))
        assertEquals(listOf("/c"), found(compare("eq", "strasse", "caseless='no'")))
        assertEquals(listOf("/c"), found(compare("eq", "strasse")))
        assertEquals(400, requestSearch(searchBody(compare("eq", "x", "caseless='maybe'"))).status.value)
    }

    @Test
    fun `4 and 5_3 a property that nothing has can be selected`() = webDavTest {
        send("PUT", "/a", "x")
        val result = search(searchBody(scopes = scope("/a"), select = "<prop><displayname/></prop>"))
        assertEquals(setOf(davName("displayname")), result.properties("/a", 404).keys)
    }
}
