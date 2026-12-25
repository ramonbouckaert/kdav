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

class AclReportTest {
    private val users = "/.kdav-principals/users/"
    private val groups = "/.kdav-principals/groups/"
    private val name = "<prop><displayname/></prop>"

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

    private fun search(text: String, property: String = "displayname") =
        "<property-search><prop><$property/></prop><match>$text</match></property-search>"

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

    @Test
    fun `9_4 principal-property-search can apply to all principal collections`() = aclTest {
        send("PUT", "/a", "x")
        val everywhere = "<apply-to-principal-collection-set/>"
        for (path in listOf("/", "/a", users)) {
            val result = report(path, "principal-property-search", search("alice") + name + everywhere)
            assertEquals(listOf(ALICE, "${groups}1001"), result.hrefs)
        }
    }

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

    @Test
    fun `9 visitors who are not logged in find nobody`() = pretendUsersTest {
        for (path in listOf(users, groups)) {
            assertEquals(emptyList(), report(path, "principal-property-search", search("")).hrefs)
            assertEquals(emptyList(), report(path, "principal-match", "<self/>").hrefs)
        }
    }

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
