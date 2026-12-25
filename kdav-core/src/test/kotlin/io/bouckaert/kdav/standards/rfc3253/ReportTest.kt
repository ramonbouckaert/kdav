package io.bouckaert.kdav.standards.rfc3253

import io.bouckaert.kdav.ALICE
import io.bouckaert.kdav.BOB
import io.bouckaert.kdav.STAFF
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.neededPrivileges
import io.bouckaert.kdav.property
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.setAcl
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class ReportTest {
    private suspend fun WebDavTestScope.expand(path: String, content: String, vararg headers: Pair<String, String>) =
        multiStatus(
            send("REPORT", path, "<expand-property xmlns='DAV:'>$content</expand-property>") {
                headers.forEach { (name, value) -> this.headers[name] = value }
            },
        )

    private fun Element.childNamed(name: String): Element = childElements.single { it.qName == davName(name) }

    /** The properties with [status] in a `DAV:response` that replaced a URL. */
    private fun properties(response: Element, status: Int = 200): Map<String, Element> {
        assertEquals(davName("response"), response.qName)
        return response.childElements.filter { it.qName == davName("propstat") }
            .filter { " $status " in it.childNamed("status").textContent }
            .flatMap { it.childNamed("prop").childElements }.associateBy { it.localName }
    }

    private fun href(response: Element) = response.childNamed("href").textContent

    @Test
    fun `3_1_5 supported-report-set lists the reports that work`() = aclTest {
        send("PUT", "/a", "x")
        for (path in listOf("/", "/a", ALICE, "/.kdav-principals/groups/")) {
            val reports = property(path, "supported-report-set").childElements.map {
                assertEquals(davName("supported-report"), it.qName)
                it.childNamed("report").childElements.single().localName
            }
            assertContains(reports, "expand-property")
            for (name in reports) {
                // Some need more in the body, but none is unknown.
                val response = send("REPORT", path, "<$name xmlns='DAV:'/>")
                assertContains(listOf(200, 207, 400), response.status.value, "$path $name")
            }
            assertEquals(path.endsWith("/"), "principal-match" in reports, path)
        }
    }

    @Test
    fun `3_6 a report that is not supported`() = aclTest {
        send("PUT", "/a", "x")
        for ((path, name) in listOf("/" to "version-tree", "/a" to "principal-match", ALICE to "nope")) {
            val response = send("REPORT", path, "<$name xmlns='DAV:'/>")
            assertEquals(403, response.status.value)
            assertEquals("supported-report", error(response).first)
        }
        assertEquals(400, status("REPORT", "/a"))
        assertEquals(400, status("REPORT", "/a", body = "<expand-property"))
        assertEquals(400, status("REPORT", "/a", "Depth" to "2", body = "<expand-property xmlns='DAV:'/>"))
        assertEquals(404, status("REPORT", "/missing", body = "<expand-property xmlns='DAV:'/>"))
    }

    @Test
    fun `3_6 a report applies to members within the depth`() = aclTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/b", "x")
        val type = "<property name='resourcetype'/>"
        assertEquals(listOf("/c/"), expand("/c/", type).hrefs)
        assertEquals(listOf("/c/"), expand("/c/", type, "Depth" to "0").hrefs)
        assertEquals(setOf("/c/", "/c/a", "/c/d/"), expand("/c/", type, "Depth" to "1").hrefs.toSet())
        val all = expand("/c/", type, "Depth" to "infinity")
        assertEquals(setOf("/c/", "/c/a", "/c/d/", "/c/d/b"), all.hrefs.toSet())
        assertEquals("collection", all.properties("/c/d/").values.single().childElements.single().localName)
    }

    @Test
    fun `3_8 properties are reported without expanding them`() = aclTest {
        send("PUT", "/a", "x")
        proppatch(
            "/a",
            "<propertyupdate xmlns='DAV:'><set><prop><p xmlns='urn:e' y='z'>v</p></prop></set></propertyupdate>",
        )
        val wanted = "<property name='getcontentlength'/><property name='current-user-principal'/>" +
            "<property name='p' namespace='urn:e'/><property name='nope'/><property name='none' namespace='urn:e'/>"
        val result = expand("/a", wanted)
        val found = result.properties("/a")
        assertEquals("1", found.getValue(davName("getcontentlength")).textContent)
        assertEquals(ALICE, found.getValue(davName("current-user-principal")).childNamed("href").textContent)
        val dead = found.values.single { it.namespaceURI == "urn:e" }
        assertEquals("v" to "z", dead.textContent to dead.getAttribute("y"))
        assertEquals(listOf("nope", "none"), result.properties("/a", 404).keys.map { it.localPart })
    }

    @Test
    fun `3_8 every href is replaced by the properties of the resource`() = aclTest {
        val groupNames = "<property name='displayname'/><property name='nope'/>"
        val wanted = "<property name='current-user-principal'><property name='displayname'/>" +
            "<property name='group-membership'>$groupNames</property></property>"
        val user = expand("/", wanted).properties("/").values.single().childElements.single()
        assertEquals(ALICE, href(user))
        assertEquals("alice", properties(user).getValue("displayname").textContent)
        val groups = properties(user).getValue("group-membership").childElements
        assertEquals(listOf("/.kdav-principals/groups/1001", STAFF), groups.map { href(it) })
        assertEquals(listOf("alice", "staff"), groups.map { properties(it).getValue("displayname").textContent })
        for (group in groups) assertEquals(setOf("nope"), properties(group, 404).keys)
    }

    @Test
    fun `3_8 hrefs at any depth in a property are replaced`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read"))
        val acl = expand("/a", "<property name='acl'><property name='displayname'/></property>")
            .properties("/a").values.single()
        val ace = acl.childElements.single { ace -> ace.childNamed("principal").child(davName("response")) != null }
        val response = ace.childNamed("principal").childElements.single()
        assertEquals(BOB, href(response))
        assertEquals("bob", properties(response).getValue("displayname").textContent)
        assertEquals("read", ace.childNamed("grant").childNamed("privilege").childElements.single().localName)
    }

    @Test
    fun `3_8 hrefs that lead nowhere or to something unreadable have a status`() = aclTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "x")
        setAcl("/b", grant("owner", "write"))
        val links = listOf("/missing", "/b", "http://other.test/", "mailto:a@example.com")
        proppatch(
            "/a",
            "<propertyupdate xmlns='DAV:'><set><prop><links xmlns='urn:e'>" +
                links.joinToString("") { "<href xmlns='DAV:'>$it</href>" } +
                "</links></prop></set></propertyupdate>",
        )
        val nested = "<property name='links' namespace='urn:e'><property name='displayname'/></property>"
        val responses = expand("/a", nested).properties("/a").values.single().childElements
        assertEquals(links, responses.map { href(it) })
        val statuses = responses.map { it.childNamed("status").textContent.split(' ')[1] }
        assertEquals(listOf("404", "403", "404", "404"), statuses)
        assertEquals(listOf("/b" to "read"), neededPrivileges(responses[1].childNamed("error")))
    }

    @Test
    fun `3_8 names that are not XML names are bad requests`() = aclTest {
        for (attributes in listOf("", "name=''", "name='a b'", "name='a:b'", "name='&lt;x/>'", "name='1'")) {
            val body = "<expand-property xmlns='DAV:'><property $attributes/></expand-property>"
            assertEquals(400, status("REPORT", "/", body = body), attributes)
        }
    }
}
