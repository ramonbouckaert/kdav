package io.bouckaert.kdav.standards.rfc5323

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.compare
import io.bouckaert.kdav.compareTyped
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.filesWith
import io.bouckaert.kdav.found
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.requestSearch
import io.bouckaert.kdav.scope
import io.bouckaert.kdav.search
import io.bouckaert.kdav.searchBody
import io.bouckaert.kdav.setProperty
import io.bouckaert.kdav.sorted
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

/**
 * The query language `DAV:basicsearch` (RFC 5323 [section 5](https://www.rfc-editor.org/rfc/rfc5323.html#section-5) and
 * appendix A).
 *
 * It is a small version of SQL's `SELECT … FROM … WHERE … ORDER BY` in XML. Most tests create a few files with
 * different values of the property `x:x`, and check which of them a condition finds.
 */
class BasicSearchTest {
    /** Matches every resource. */
    private val isTrue = "<is-defined><prop><resourcetype/></prop></is-defined>"
    /** Matches no resource, but its opposite matches all of them. */
    private val isFalse = "<is-defined><prop><x:missing/></prop></is-defined>"
    /** Matches no resource, and neither does its opposite. */
    private val isUnknown = compare("eq", "1", property = "<x:missing/>")

    /** Creates the collections `/c/` and `/c/d/`, and one file on each of the three levels. */
    private suspend fun WebDavTestScope.createTree() {
        for (path in listOf("/c", "/c/d")) send("MKCOL", path)
        for (path in listOf("/a", "/c/b", "/c/d/e")) send("PUT", path, "x")
    }

    /** Everything that is in the [scope], for a request to [path]. */
    private suspend fun WebDavTestScope.searched(scope: String, path: String = "/") =
        search(searchBody(scopes = scope), path).hrefs.sorted()

    /**
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.2):
     *
     * > `<!ELEMENT basicsearch (select, from, where?, orderby?, limit?) >`
     *
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.2):
     *
     * > `<!ELEMENT scope (href, depth, include-versions?) >`
     *
     * First, each required part of a good query is left out in turn. Then follow parts with the wrong content:
     * conditions with nothing or too much in them, comparisons with only one side, an order without a property, and
     * limits that are not numbers. All must get 400. If a server ignored such a mistake, the client would get a wrong
     * result without noticing.
     */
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

    /**
     * [Section 5.2.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.2.1):
     *
     * > Example Query
     *
     * The body has the structure of the example in the RFC. It searches for files with more than 10,000 bytes and sorts
     * them by length. One file has exactly 10,000 and must not be found. "9" is before "10001" as a number, but not as
     * text.
     */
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

    /**
     * [Section 5.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.3):
     *
     * > This document defines two possible values: DAV:allprop and DAV:prop, both defined in Section 14 of \[RFC4918\].
     *
     * The result must have the same properties as a PROPFIND without a body.
     */
    @Test
    fun `5_3 select can ask for all properties`() = webDavTest {
        filesWith("/a" to "1")
        val result = search(searchBody(scopes = scope("/a"), select = "<allprop/>"))
        assertEquals(propfind("/a").properties("/a").keys, result.properties("/a").keys)
    }

    /**
     * [Section 5.4](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.4):
     *
     * > When the scope is a collection, if DAV:depth is "0", the search includes only the collection. When it is "1",
     * > the search includes the collection and its immediate children. When it is "infinity", it includes the
     * > collection and all its progeny. When the scope is not a collection, the depth is ignored and the search applies
     * > just to the resource itself.
     *
     * There is no condition, so everything in the scope is found. The tree has three levels, and each depth finds
     * something else.
     */
    @Test
    fun `5_4 the depth of the scope`() = webDavTest {
        createTree()
        assertEquals(listOf("/c/"), searched(scope("/c/", "0")))
        assertEquals(listOf("/c/", "/c/b", "/c/d/"), searched(scope("/c/", "1")))
        assertEquals(listOf("/c/", "/c/b", "/c/d/", "/c/d/e"), searched(scope("/c/", "infinity")))
        for (depth in listOf("0", "1", "infinity")) assertEquals(listOf("/a"), searched(scope("/a", depth)))
    }

    /**
     * [Section 5.4](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.4):
     *
     * > If the server supports WebDAV Redirect Reference Resources (\[RFC4437\]) and the search scope contains a
     * > redirect reference resource, then it applies only to that resource, not to its target.
     *
     * The reference points to a file outside the scope, which must not be found. The reference itself is a result, with
     * its own type, also if it is the scope.
     */
    @Test
    fun `5_4 a redirect reference in the scope stands for itself`() = webDavTest {
        createTree()
        redirect("/c/ref", "/a")
        assertEquals(listOf("/c/", "/c/b", "/c/d/", "/c/d/e", "/c/ref"), searched(scope("/c/")))
        assertEquals(listOf("/c/ref"), searched(scope("/c/ref")))
        val result = search(searchBody(isTrue, scope("/c/ref"), select = "<prop><resourcetype/></prop>"))
        assertEquals("redirectref", result.properties("/c/ref").values.single().firstChild.localName)
    }

    /**
     * [Section 5.4](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.4):
     *
     * > When the child element DAV:include-versions is present, the search scope will include all versions (see
     * > \[RFC3253\], Section 2.2.1) of all version-controlled resources in scope.
     *
     * kdav has no versions, so there are none to include. A server that has them but cannot search them must refuse the
     * element. That does not apply here, so a client that sends it anyway must find the same as without it.
     */
    @Test
    fun `5_4 there are no versions to include in the scope`() = webDavTest {
        createTree()
        assertEquals(searched(scope("/c/")), searched(scope("/c/", more = "<include-versions/>")))
    }

    /**
     * [Section 5.4.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.4.1):
     *
     * > If the DAV:scope element is a URI (\[RFC3986\], Section 3), the scope is exactly that URI. If the DAV:scope
     * > element is a relative reference (\[RFC3986\], Section 4.2), the scope is taken to be relative to the
     * > Request-URI.
     *
     * The request is for a collection, and kdav is not at the root of the server here. The references go down, up, and
     * to the collection itself. A path that begins with a slash is relative to the server. So `/` is outside of what
     * kdav serves, and an invalid scope.
     */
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

    /**
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.2):
     *
     * > `<!ELEMENT basicsearch (select, from, where?, orderby?, limit?) >`
     *
     * The question mark says that `where` can be left out. The RFC does not say what this means. As in SQL, there is no
     * restriction then.
     */
    @Test
    fun `5_5 without a condition everything in the scope matches`() = webDavTest {
        createTree()
        assertEquals(listOf("/", "/a", "/c/", "/c/b", "/c/d/", "/c/d/e"), found(null))
    }

    /**
     * [Section 5.5.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.5.2):
     *
     * > If a query contains an operator that is not supported by the server, then the server MUST respond with a 422
     * > (Unprocessable Entity) status code.
     *
     * The operator is from another namespace or an unknown one from `DAV:`, and stands alone, in `not`, and in `and`.
     * In the last case the result is known without it, because the other half is false. The query must be refused all
     * the same.
     */
    @Test
    fun `5_5_2 an operator that is not supported`() = webDavTest {
        for (operator in listOf("<x:near/>", "<near/>", "<not><x:near/></not>", "<and>$isFalse<x:near/></and>")) {
            assertEquals(422, requestSearch(searchBody(operator)).status.value, operator)
        }
    }

    /**
     * [Section 5.5.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.5.3):
     *
     * > Empty strings (zero length strings) are not NULL values. An empty string is "less than" a string with length
     * > greater than zero. The DAV:is-defined operator is defined to test if the value of a property is not NULL.
     *
     * One file has the property with a value, one has it empty, and one does not have it. The last must not be found by
     * any of the conditions, not even by "less than".
     *
     * The section also says that NULL is less than all other values. Appendix A and the example in
     * [section 5.11.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.11.1) say that such a comparison is
     * unknown. kdav follows those for conditions. For the order of results it follows this section, because
     * [section 5.6](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.6) says the same.
     */
    @Test
    fun `5_5_3 an empty string is not NULL, and less than any other`() = webDavTest {
        filesWith("/empty" to "", "/a" to "a", "/none" to null)
        val isDefined = "<is-defined><prop><x:x/></prop></is-defined>"
        assertEquals(listOf("/a", "/empty"), found(isDefined))
        assertEquals(listOf("/empty"), found(compare("eq", "")))
        assertEquals(listOf("/empty"), found(compare("lt", "a")))
    }

    /**
     * [Section 5.5.4](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.5.4):
     *
     * > Comparisons of properties that do not have simple types (text-only content) is out of scope for the standard
     * > operators defined for DAV:basicsearch and therefore is defined to be UNKNOWN (as per Appendix A).
     *
     * One file has the text 1 directly in the property, and the other has it in an element. Only the first may be
     * found, also by the condition "not 2", because the opposite of unknown is still unknown. The property is defined
     * all the same.
     */
    @Test
    fun `5_5_4 a property with elements in it cannot be compared`() = webDavTest {
        filesWith("/a" to "<x:y>1</x:y>", "/b" to "1")
        for (condition in listOf(compare("eq", "1"), "<not>${compare("eq", "2")}</not>", compare("lte", "1"))) {
            assertEquals(listOf("/b"), found(condition), condition)
        }
        assertEquals(emptyList(), found(compare("eq", "", property = "<resourcetype/>")))
        assertEquals(listOf("/a", "/b"), found("<is-defined><prop><x:x/></prop></is-defined>"))
    }

    /**
     * [Section 5.5.6](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.5.6):
     *
     * > This DAV:where expression matches those resources of type "image/gif" over 4K in size.
     *
     * These are the two examples of the RFC: files with exactly 100 bytes, and large GIF images. One file has the right
     * type but is too small, and one has the right size but another type.
     */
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

    /**
     * [Section 5.6](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.6):
     *
     * > If neither direction is specified, the default is DAV:ascending. In the context of the DAV:orderby element,
     * > null values are considered to collate before any actual (i.e., non-null) value, including strings of zero
     * > length
     *
     * The files are created in another order than the expected one. With `descending` the whole order is reversed, so
     * the file without the property comes last.
     */
    @Test
    fun `5_6 results are in order, with NULL first`() = webDavTest {
        filesWith("/b" to "b", "/none" to null, "/empty" to "", "/c" to "c", "/a" to "a")
        val property = "<prop><x:x/></prop>"
        val expected = listOf("/none", "/empty", "/a", "/b", "/c")
        assertEquals(expected, sorted("<order>$property</order>"))
        assertEquals(expected, sorted("<order>$property<ascending/></order>"))
        assertEquals(expected.reversed(), sorted("<order>$property<descending/></order>"))
    }

    /**
     * [Section 5.6](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.6):
     *
     * > Comparisons are applied in the order they occur in the DAV:orderby element, earlier comparisons being more
     * > significant.
     *
     * The files are sorted by author, and those of one author by size with the largest first, like the example in
     * [section 5.6.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.6.1).
     */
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

    /**
     * A sort key is kept for each criterion of every result, so a query that sorts by an unreasonable number of
     * properties is refused with 422 rather than allowed to ask for a great deal of memory from a short request.
     */
    @Test
    fun `a query that sorts by too many properties is refused`() = webDavTest {
        val order = "<order><prop><x:x/></prop></order>"
        assertEquals(207, requestSearch(searchBody(order = order.repeat(100))).status.value)
        assertEquals(422, requestSearch(searchBody(order = order.repeat(101))).status.value)
    }

    /**
     * [Section 5.6](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.6):
     *
     * > The "caseless" attribute may be used to indicate case-sensitivity for comparisons (Section 5.18).
     *
     * Without case, "a" and "A" are equal, so there are three groups. The test does not say in which order equal ones
     * come. With case, all capital letters come before the small ones, because kdav compares the numbers of the
     * characters.
     */
    @Test
    fun `5_6 and 5_18 the order can ignore case`() = webDavTest {
        filesWith("/1" to "b", "/2" to "A", "/3" to "a", "/4" to "B", "/5" to "c")
        val more = "<order><prop><getcontentlength/></prop></order>"
        val caseless = sorted("<order caseless='yes'><prop><x:x/></prop></order>$more")
        assertEquals(listOf(setOf("/2", "/3"), setOf("/1", "/4"), setOf("/5")), caseless.chunked(2).map { it.toSet() })
        assertEquals(listOf("/2", "/4", "/3", "/1", "/5"), sorted("<order caseless='no'><prop><x:x/></prop></order>"))
    }

    /**
     * [Appendix A](https://www.rfc-editor.org/rfc/rfc5323.html#appendix-A):
     *
     * > The Boolean operators DAV:and, DAV:or, and DAV:not are evaluated according to the following rules:
     *
     * [Section 5.5.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.5.1):
     *
     * > Each operator defined for use in the where clause that returns a Boolean value MUST evaluate to TRUE, FALSE, or
     * > UNKNOWN. The resource under scan is included as a member of the result set if and only if the search condition
     * > evaluates to TRUE.
     *
     * The third value is needed because a resource may not have the property that a condition is about. A search only
     * shows what is true, so the test also searches for the opposite. If neither finds anything, the value is unknown.
     *
     * The tables of the appendix are checked completely, with the operands in both orders. An example: "unknown and
     * false" is false, since the missing value could not change that, but "unknown and true" is unknown.
     */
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

    /**
     * [Section 5.9](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.9):
     *
     * > The DAV:lt, DAV:lte, DAV:gt, and DAV:gte operators provide comparisons on property values, using less-than,
     * > less-than or equal, greater-than, and greater-than or equal, respectively.
     *
     * Each operator is compared with the middle one of three values, and then its opposite. The file without the
     * property must be in neither result.
     */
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

    /**
     * [Section 5.10](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.10):
     *
     * > White space in literal values is significant in comparisons. ... In comparisons, the contents of DAV:literal
     * > SHOULD be treated as string
     *
     * So "10" is not equal to " 10 " or "10.0", and is less than "9".
     */
    @Test
    fun `5_10 a literal is a string, whose white space matters`() = webDavTest {
        filesWith("/a" to "10", "/b" to "9", "/c" to " 10 ", "/d" to "10.0")
        assertEquals(listOf("/a"), found(compare("eq", "10")))
        assertEquals(listOf("/c"), found(compare("eq", " 10 ")))
        assertEquals(listOf("/a", "/c", "/d"), found(compare("lt", "9")))
    }

    /**
     * [Section 5.10](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.10):
     *
     * > when operand for a comparison with a DAV:getcontentlength property, it SHOULD be treated as an unsigned integer
     * > value
     *
     * Here 9 is less than 10, unlike in the test before this one, and "010" is 10.
     */
    @Test
    fun `5_10 lengths are numbers`() = webDavTest {
        for (size in listOf(9, 10, 100)) send("PUT", "/$size", "x".repeat(size))
        assertEquals(listOf("/9"), found(compare("lt", "10", property = "<getcontentlength/>")))
        assertEquals(listOf("/10", "/100"), found(compare("gte", "010", property = "<getcontentlength/>")))
    }

    /**
     * [Section 5.10](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.10):
     *
     * > when operand for a comparison with a DAV:creationdate or DAV:getlastmodified property, it SHOULD be treated as
     * > a date value in the ISO-8601 subset defined for the DAV:creationdate property
     *
     * PROPFIND shows `getlastmodified` in another format, like `Tue, 03 Feb 2026 04:05:06 GMT`, which would sort by the
     * day of the week. The query must have the other format, and may use another time zone. The property has whole
     * seconds, so the fraction of a second that the file has must not count.
     *
     * The creation time cannot be set in ZFS, so the test only checks that both files were created within the last day.
     */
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

    /**
     * [Section 5.10](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.10):
     *
     * > when operand for a comparison with a property for which the type is known and when compatible with that type,
     * > it MAY be treated according to this type.
     *
     * A client can store a type with a property (RFC 4316). kdav uses this option: 9 is less than 10 if the property
     * says that it is an integer, and not if it is text. If the value in the query is not a number, everything is
     * compared as text.
     */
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

    /**
     * [Section 5.11.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.11.1):
     *
     * > will evaluate to TRUE for the resources "/a" and "/b" (their property values can be parsed as type xs:integer,
     * > and the numerical comparison evaluates to true), to FALSE for "/c" (property value is compatible, but numerical
     * > comparison evaluates to false), and UNKNOWN for "/d" and "/e"
     *
     * The files have the names and values of the example. The second query is the opposite. It finds only `/c`, which
     * shows that the other two are unknown and not false.
     */
    @Test
    fun `5_11_1 the example of a typed literal`() = webDavTest {
        filesWith("/a" to "-1", "/b" to "01", "/c" to "3", "/d" to "test", "/e" to null)
        val condition = compareTyped("lt", "xs:integer", "3")
        assertEquals(listOf("/a", "/b"), found(condition))
        assertEquals(listOf("/c"), found("<not>$condition</not>"))
    }

    /**
     * [Section 5.11](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.11):
     *
     * > The data type is specified using the xsi:type attribute defined in Section 2.6.1 of \[XS1\]. If the type is not
     * > specified, it defaults to "xs:string".
     *
     * The type decides which spellings are equal: 1.50 and 1.5 as decimals, `true` and 1 as booleans, 1e3 and 1000 as
     * floating-point numbers. The types here are only a selection. kdav has the types of XML Schema for
     * numbers, booleans, dates, times, strings and URIs. The others, such as `duration`, are refused with 422.
     */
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

    /**
     * [Section 5.11](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.11):
     *
     * > A server MUST reject a request using an unknown type with a status of 422 (Unprocessable Entity). It SHOULD
     * > reject a request if the value provided in DAV:typed-literal cannot be cast to the specified type.
     *
     * The first four are not types of XML Schema: a wrong namespace, none, an invented name, and nothing at all. The
     * others are types, but the value is no number, too large, or a date without a time.
     */
    @Test
    fun `5_11 an unknown type, or a value that does not have it`() = webDavTest {
        for ((type, literal) in listOf(
            "x:integer" to "1", "integer" to "1", "xs:number" to "1", "" to "1", "xs:integer" to "one",
            "xs:byte" to "128", "xs:dateTime" to "2026-01-01",
        )) {
            assertEquals(422, requestSearch(searchBody(compareTyped("eq", type, literal))).status.value, type)
        }
    }

    /**
     * [Section 5.12.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.12.1):
     *
     * > This operator evaluates to TRUE if the language for the value of the given property is known, FALSE if it
     * > isn't, and UNKNOWN if the property itself is not defined.
     *
     * [Section 5.12.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.12.2):
     *
     * > Languages are considered to match if they are the same, or if the language of the property value is a
     * > sublanguage of the language specified in the `<literal>` element
     *
     * British English matches English, but not the other way around. The code `eng` only begins with the same letters
     * and must not match. Case does not count. The last query is the example of
     * [section 5.12.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.12.3): everything in English, or in a
     * language that is not known.
     */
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

    /**
     * [Section 5.13](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.13):
     *
     * > The DAV:is-collection operator allows clients to determine whether a resource is a collection (that is, whether
     * > its DAV:resourcetype element contains the element DAV:collection).
     *
     * It needs its own operator, because properties with elements in them cannot be compared.
     */
    @Test
    fun `5_13 is-collection`() = webDavTest {
        createTree()
        assertEquals(listOf("/", "/c/", "/c/d/"), found("<is-collection/>"))
        assertEquals(listOf("/a", "/c/b", "/c/d/e"), found("<not><is-collection/></not>"))
    }

    /**
     * [Section 5.14](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.14):
     *
     * > The DAV:is-defined operator allows clients to determine whether a property is defined on a resource.
     *
     * A dead property, a live one that only files have, one that everything has, and one that kdav does not set by
     * itself.
     */
    @Test
    fun `5_14 is-defined`() = webDavTest {
        filesWith("/a" to "1", "/b" to null)
        suspend fun defined(name: String) = found("<is-defined><prop><$name/></prop></is-defined>")
        assertEquals(listOf("/a"), defined("x:x"))
        assertEquals(listOf("/a", "/b"), defined("getcontentlength"))
        assertEquals(listOf("/", "/a", "/b"), defined("resourcetype"))
        assertEquals(emptyList(), defined("displayname"))
    }

    /**
     * [Section 5.15.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.15.1):
     *
     * > The "_" wildcard matches exactly one character. The "%" wildcard matches zero or more characters. The "\"
     * > character is an escape sequence so that the literal can include "_" and "%". To include the "\" character in
     * > the pattern, the escape sequence "\\" is used.
     *
     * Every pattern has the list of files that it must find. The values contain the special characters themselves, a
     * line break, and a character outside the first 65,536 of Unicode. Java stores that as two, but `_` must match it
     * as one, because the RFC counts code points. A backslash before any other character is not in the syntax, and a
     * bad request.
     */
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

    /**
     * [Section 5.15.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.15.2):
     *
     * > Example of DAV:like
     *
     * This is the pattern for all images, of whatever type. It is the kind of search that a photo app could use.
     */
    @Test
    fun `5_15_2 the example of like`() = webDavTest {
        for (name in listOf("a.gif", "b.png", "c.txt")) directory.resolve(name).writeText("x")
        val condition = compare("like", "image/%", "caseless='yes'", "<getcontenttype/>")
        assertEquals(listOf("/a.gif", "/b.png"), found(condition))
    }

    /**
     * [Section 5.16](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.16):
     *
     * > The DAV:contains operator is an optional operator that provides content-based search capability. This operator
     * > implicitly searches against the text content of a resource, not against the content of properties.
     *
     * [Section 5.16.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.16.1):
     *
     * > Servers SHOULD indicate scores for the DAV:contains condition by adding a DAV:score XML element to the
     * > DAV:response element. ... The value is a string representing the score, an integer from zero to 10000 inclusive
     *
     * The test would search for a word that one of two files contains. That file must be the only result, and must have
     * a score.
     */
    @Ignore(
        "This operator is optional. ZFS has no index of what is in files, so kdav would have to read every file in " +
            "the scope for each search. An index of its own would be a database next to the files, which kdav " +
            "deliberately does not have. It refuses the operator with 422, as any operator that it does not know.",
    )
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

    /**
     * [Section 5.17](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.17):
     *
     * > The DAV:nresults XML element contains a requested maximum number of DAV:response elements to be returned in the
     * > response body.
     *
     * [Section 5.17.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.17.1):
     *
     * > If the result set is both limited by DAV:limit and ordered according to DAV:orderby, the results that are
     * > included in the response document SHOULD be those that order highest.
     *
     * The limits go from none to more than there are, and one is larger than an `Int` can be. With an order, the result
     * must have the first ones in that order, not just any. There must be no response with 507 either, because the
     * client itself asked for only so many.
     */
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

    /**
     * [Section 5.18](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.18):
     *
     * > Caseless matching SHOULD be implemented as defined in Section 5.18 of the Unicode Standard (\[UNICODE5\]).
     *
     * This is more than writing everything in small letters. The German "ß" is equal to "ss", and there is a capital
     * "ẞ". The Greek sigma has two small forms. The default is up to the server, and in kdav case counts. Any value but
     * `yes` and `no` is a bad request.
     */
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

    /**
     * [Section 5.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.3):
     *
     * > DAV:select defines the result record, which is a set of properties and values.
     *
     * The file is found, and the property is reported with 404, as in a PROPFIND.
     */
    @Test
    fun `4 and 5_3 a property that nothing has can be selected`() = webDavTest {
        send("PUT", "/a", "x")
        val result = search(searchBody(scopes = scope("/a"), select = "<prop><displayname/></prop>"))
        assertEquals(setOf(davName("displayname")), result.properties("/a", 404).keys)
    }
}
