package io.bouckaert.kdav.standards.rfc3744

import io.bouckaert.kdav.ALICE
import io.bouckaert.kdav.BOB
import io.bouckaert.kdav.MultiStatus
import io.bouckaert.kdav.STAFF
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.hrefs
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.pretendUsersTest
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.setAcl
import io.ktor.client.statement.bodyAsBytes
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The reports about principals (RFC 3744 [section 9](https://www.rfc-editor.org/rfc/rfc3744.html#section-9)). With them
 * a client can show names instead of URLs, and let its user look for people.
 *
 * `expand-property`, which this RFC also requires
 * ([section 9.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.1)), comes from RFC 3253 and is tested in
 * `standards/rfc3253`.
 */
class AclReportTest {
    /** The collection of all users. */
    private val users = "/.kdav-principals/users/"
    /** The collection of all groups. */
    private val groups = "/.kdav-principals/groups/"
    /** Asks for the name of each principal in the answer. */
    private val name = "<prop><displayname/></prop>"

    /** A report with this [name] and [content] on [path], which must succeed. */
    private suspend fun WebDavTestScope.report(
        path: String,
        name: String,
        content: String,
        vararg headers: Pair<String, String>,
    ): MultiStatus = multiStatus(
        send("REPORT", path, "<$name xmlns='DAV:'>$content</$name>") {
            headers.forEach { (name, value) -> this.headers[name] = value }
        },
    )

    /** A part of a search for principals: those with [text] in this [property]. */
    private fun search(text: String, property: String = "displayname") =
        "<property-search><prop><$property/></prop><match>$text</match></property-search>"

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.2):
     *
     * > returns, for all principals in the DAV:acl property (of the Request-URI) that are identified by http(s) URLs or
     * > by a DAV:property principal, the value of the properties specified in the REPORT request body. In the case
     * > where a principal URL appears multiple times, the DAV:acl-principal-prop-set report MUST return the properties
     * > for that principal only once.
     *
     * The ACL has the owner twice, because of the protected ACE, and an ACE for everybody, which is not a principal
     * with a URL. The report must have the owner, bob, the group and staff, in the order of the ACL, and the names of
     * those that have one. After the ACL has been changed, only the owner is left. The ACL of a principal has only an
     * ACE for everybody, so its report is empty.
     */
    @Test
    fun `9_2 acl-principal-prop-set has each principal in the ACL once`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read"), grant(STAFF, "read write"), grant("all", "read"))
        val result = report("/a", "acl-principal-prop-set", name)
        val (owner, group) = listOf("owner", "group").map { hrefs("/a", it).single() }
        assertEquals(listOf(owner, BOB, group, STAFF), result.hrefs)
        assertEquals("bob", result.value(BOB, "displayname"))
        assertEquals("staff", result.value(STAFF, "displayname"))
        setAcl("/a", grant("owner", "read write"))
        assertEquals(listOf(owner), report("/a", "acl-principal-prop-set", name).hrefs)
        // The one ACE here is for everyone.
        assertEquals(emptyList(), report(BOB, "acl-principal-prop-set", name).hrefs)
    }

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.3):
     *
     * > used to identify all members (at any depth) of the collection identified by the Request-URI that are principals
     * > and that match the current user.
     *
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.3):
     *
     * > When the DAV:self element is used in a DAV:principal-match report issued against a group, it matches the group
     * > if a member identifies the same principal as the current user.
     *
     * The same report is sent by alice and by bob. Among the users each finds only themselves, and among the groups
     * those that they are in. An ordinary collection has no principals in it, so nothing is found there.
     */
    @Test
    fun `9_3 principal-match with self finds the current user and their groups`() = aclTest {
        assertEquals(listOf(ALICE), report(users, "principal-match", "<self/>").hrefs)
        val mine = report(groups, "principal-match", "<self/>$name")
        assertEquals(listOf("alice", "staff"), mine.hrefs.map { mine.value(it, "displayname") })
        assertEquals(listOf(BOB), report(users, "principal-match", "<self/>", "X-User" to "bob").hrefs)
        assertEquals(listOf(STAFF), report(groups, "principal-match", "<self/>", "X-User" to "bob").hrefs)
        send("PUT", "/a", "x")
        assertEquals(emptyList(), report("/", "principal-match", "<self/>").hrefs)
    }

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.3):
     *
     * > if the collection contains resources that have a property that identifies a principal (e.g., DAV:owner), the
     * > report can be used to identify all members of the collection whose property identifies a principal that matches
     * > the current user.
     *
     * A dead property `reviewer` has the URL of a principal: alice, bob or staff. The report finds everything that the
     * current user should look at, whether they are named themselves or through a group. It must go through the whole
     * tree, but the collection that is asked is not a member of itself, although it has the property as well.
     *
     * The last report asks for the owner. All files belong to whoever runs the tests, who is not alice, so there must
     * be no match.
     */
    @Test
    fun `9_3 principal-match with a property finds members at any depth`() = aclTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        send("PUT", "/c/b", "x")
        fun link(url: String) = "<propertyupdate xmlns='DAV:'><set><prop><reviewer xmlns='urn:e'>" +
            "<href xmlns='DAV:'>$url</href></reviewer></prop></set></propertyupdate>"
        for ((path, url) in mapOf("/c/d/a" to ALICE, "/c/b" to BOB, "/c/d" to STAFF, "/c" to ALICE)) {
            proppatch(path, link(url))
        }
        val reviewer = "<principal-property><reviewer xmlns='urn:e'/></principal-property>"
        assertEquals(listOf("/c/d/", "/c/d/a"), report("/c", "principal-match", reviewer).hrefs.sorted())
        val forBob = report("/c", "principal-match", "$reviewer$name<x/>", "X-User" to "bob")
        assertEquals(listOf("/c/b", "/c/d/"), forBob.hrefs.sorted())
        // Whoever runs the tests owns all of it.
        val owner = "<principal-property><owner/></principal-property>"
        assertEquals(emptyList(), report("/c", "principal-match", owner).hrefs)
    }

    /**
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.4):
     *
     * > In cases where the implementation of DAV:principal-property-search is not constrained by the semantics of an
     * > underlying user management repository, preferred default semantics are caseless substring matches.
     *
     * The parts are from the beginning and the middle of a name, in small letters and capitals. An empty text matches
     * every name. Where there are no principals, none may be found. At the end the test asks for properties, and a
     * missing one must be reported with 404 as in PROPFIND.
     */
    @Test
    fun `9_4 principal-property-search finds parts of names in any case`() = aclTest {
        for ((path, text, expected) in listOf(
            Triple(users, "ali", listOf(ALICE)),
            Triple(users, "B", listOf(BOB)),
            Triple(users, "", listOf(ALICE, BOB)),
            Triple(users, "staff", emptyList()),
            Triple(groups, "TAF", listOf(STAFF)),
            Triple("/", "alice", emptyList()),
        )) {
            assertEquals(expected, report(path, "principal-property-search", search(text)).hrefs, "$path $text")
        }
        val result = report(users, "principal-property-search", search("bob") + "<prop><displayname/><x/></prop>")
        assertEquals("bob", result.value(BOB, "displayname"))
        assertEquals(setOf(davName("x")), result.properties(BOB, 404).keys)
    }

    /**
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.4):
     *
     * > If DAV:apply-to-principal-collection-set is specified in the request body, the request is applied instead to
     * > each collection identified by the DAV:principal-collection-set property of the resource identified by the
     * > Request-URI.
     *
     * So a client can search from wherever it is: from the root, from a file, or from the collection of users. The
     * answer must always have the user alice and the group with the same name.
     */
    @Test
    fun `9_4 principal-property-search can apply to all principal collections`() = aclTest {
        send("PUT", "/a", "x")
        val everywhere = "<apply-to-principal-collection-set/>"
        for (path in listOf("/", "/a", users)) {
            val result = report(path, "principal-property-search", search("alice") + name + everywhere)
            assertEquals(listOf(ALICE, "${groups}61001"), result.hrefs)
        }
    }

    /**
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.4):
     *
     * > Multiple property-search elements or multiple elements within a DAV:prop element will be interpreted with a
     * > logical AND.
     *
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.4):
     *
     * > A search requesting properties that are not searchable for a particular principal will not match that
     * > principal.
     *
     * Only alice has both an `a` and an `e`, and nobody has both an `a` and a `b`. In the second half a property that
     * cannot be searched is asked for, alone, in a second search, and next to the name. Because of the "and", nobody
     * may be found in any of these.
     */
    @Test
    fun `9_4 every search must match and other properties match nothing`() = aclTest {
        assertEquals(listOf(ALICE), report(users, "principal-property-search", search("a") + search("e")).hrefs)
        assertEquals(emptyList(), report(users, "principal-property-search", search("a") + search("b")).hrefs)
        for (content in listOf(
            search("alice", "resourcetype"),
            search("alice") + search("alice", "creationdate"),
            "<property-search><prop><displayname/><x/></prop><match>alice</match></property-search>",
        )) {
            assertEquals(emptyList(), report(users, "principal-property-search", content).hrefs, content)
        }
    }

    /**
     * [Section 9.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.5):
     *
     * > Servers MUST support the DAV:principal-search-property-set REPORT on all collections identified in the value of
     * > a DAV:principal-collection-set property.
     *
     * [Section 9.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.5):
     *
     * > Each DAV:principal-search-property XML element contains exactly one searchable property, and a description of
     * > the property.
     *
     * In kdav that is the name only. The description is for people, so it must have a text and a language. The report
     * works on the root too, which is an addition.
     */
    @Test
    fun `9_5 principal-search-property-set describes what can be searched`() = aclTest {
        for (path in hrefs("/", "principal-collection-set") + "/") {
            val response = send("REPORT", path, "<principal-search-property-set xmlns='DAV:'/>")
            assertEquals(200, response.status.value)
            val root = parseXml(response.bodyAsBytes())
            assertEquals(davName("principal-search-property-set"), root.qName)
            val property = root.childElements.single()
            assertEquals(davName("principal-search-property"), property.qName)
            assertEquals(davName("displayname"), property.child(davName("prop"))!!.childElements.single().qName)
            val description = property.child(davName("description"))!!
            assertTrue(description.textContent.isNotBlank())
            assertEquals("en", description.getAttributeNS("http://www.w3.org/XML/1998/namespace", "lang"))
        }
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.2):
     *
     * > This report is only defined when the Depth header has value "0"; other values result in a 400 (Bad Request)
     * > error response. Note that \[RFC3253\], Section 3.6, states that if the Depth header is not present, it defaults
     * > to a value of "0".
     *
     * All four sections have this sentence. It is easy to get wrong, because three of the reports search at any depth
     * although the header says 0.
     */
    @Test
    fun `9 the reports are defined only for depth 0`() = aclTest {
        val reports = mapOf(
            "acl-principal-prop-set" to name,
            "principal-match" to "<self/>",
            "principal-property-search" to search("a"),
            "principal-search-property-set" to "",
        )
        for ((report, content) in reports) {
            val body = "<$report xmlns='DAV:'>$content</$report>"
            for (depth in listOf("1", "infinity")) {
                assertEquals(400, status("REPORT", users, "Depth" to depth, body = body), "$report $depth")
            }
            val expected = if (report == "principal-search-property-set") 200 else 207
            for (headers in listOf(emptyArray(), arrayOf("Depth" to "0"))) {
                assertEquals(expected, status("REPORT", users, *headers, body = body), report)
            }
        }
    }

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.3):
     *
     * > `<!ELEMENT principal-match ((principal-property | self), prop?)>`
     *
     * [Section 9.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.4):
     *
     * > `<!ELEMENT principal-property-search ((property-search+), prop?, apply-to-principal-collection-set?) >` ...
     * > `<!ELEMENT property-search (prop, match) >`
     *
     * A `principal-match` has neither of its two forms, or both, or no name of a property. A search has nothing to look
     * for, or lacks the property or the text.
     */
    @Test
    fun `9 reports that make no sense are bad requests`() = aclTest {
        for (body in listOf(
            "<principal-match xmlns='DAV:'/>",
            "<principal-match xmlns='DAV:'><self/><principal-property><owner/></principal-property></principal-match>",
            "<principal-match xmlns='DAV:'><principal-property/></principal-match>",
            "<principal-property-search xmlns='DAV:'/>",
            "<principal-property-search xmlns='DAV:'><property-search><match>a</match></property-search>" +
                "</principal-property-search>",
            "<principal-property-search xmlns='DAV:'><property-search>$name</property-search>" +
                "</principal-property-search>",
        )) {
            assertEquals(400, status("REPORT", users, body = body), body)
        }
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc3744.html#section-3):
     *
     * > A principal with no privileges to a resource MUST be denied any HTTP access to that resource
     *
     * Whom a user can see in kdav depends on who they are, and somebody who has not logged in must not be able to
     * collect the names of all users. The reports themselves work and are empty. This is a choice of kdav.
     */
    @Test
    fun `9 visitors who are not logged in find nobody`() = pretendUsersTest {
        for (path in listOf(users, groups)) {
            assertEquals(emptyList(), report(path, "principal-property-search", search("")).hrefs)
            assertEquals(emptyList(), report(path, "principal-match", "<self/>").hrefs)
        }
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-9.1):
     *
     * > A server that supports the WebDAV Access Control Protocol MUST support the DAV:expand-property report (defined
     * > in Section 3.8 of \[RFC3253\]).
     *
     * The other four are "REQUIRED" in the last sentence of their sections. All must be in `supported-report-set`
     * ([RFC 3253 section 3.1.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.5)), where clients look for
     * them.
     */
    @Test
    fun `9_1 every REQUIRED report is supported`() = aclTest {
        val reports = send("PROPFIND", "/", "<propfind xmlns='DAV:'><prop><supported-report-set/></prop></propfind>")
        val names = parseXml(reports.bodyAsBytes()).getElementsByTagNameNS("DAV:", "report")
            .let { list -> (0 until list.length).map { list.item(it).firstChild.localName } }
        for (name in listOf(
            "expand-property", "acl-principal-prop-set", "principal-match", "principal-property-search",
            "principal-search-property-set",
        )) assertContains(names, name)
    }
}
