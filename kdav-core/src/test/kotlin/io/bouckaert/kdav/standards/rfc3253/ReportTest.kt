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

/**
 * The method REPORT ([section 3.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.6)) and the report
 * `expand-property` ([section 3.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.8)) of RFC 3253.
 *
 * kdav does not support this RFC, and has no versions. But RFC 3744 requires both of these for access control, so the
 * tests use principals and ACLs as examples of properties with URLs. What else kdav has from this RFC is in
 * [SupportedPropertyTest].
 */
class ReportTest {
    /** An `expand-property` report on [path] with this [content], which must succeed. */
    private suspend fun WebDavTestScope.expand(path: String, content: String, vararg headers: Pair<String, String>) =
        multiStatus(
            send("REPORT", path, "<expand-property xmlns='DAV:'>$content</expand-property>") {
                headers.forEach { (name, value) -> this.headers[name] = value }
            },
        )

    /** The only child with this [name] in the namespace `DAV:`. */
    private fun Element.childNamed(name: String): Element = childElements.single { it.qName == davName(name) }

    /** The properties with [status] in a `DAV:response` that replaced a URL, by their names. */
    private fun properties(response: Element, status: Int = 200): Map<String, Element> {
        assertEquals(davName("response"), response.qName)
        return response.childElements.filter { it.qName == davName("propstat") }
            .filter { " $status " in it.childNamed("status").textContent }
            .flatMap { it.childNamed("prop").childElements }.associateBy { it.localName }
    }

    /** The URL that the [response] has replaced. */
    private fun href(response: Element) = response.childNamed("href").textContent

    /**
     * [Section 3.1.5](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.1.5):
     *
     * > This property identifies the reports that are supported by the resource.
     *
     * For four kinds of resources, every report in the list is requested. Most need more in the body than they get
     * here, so 400 is a good answer too. 403 is not, because it would mean that the report is not supported. Reports
     * that search in a collection must be listed only for collections.
     */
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

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.6):
     *
     * > (DAV:supported-report): The specified report MUST be supported by the resource identified by the request-URL.
     *
     * Two reports exist but not for files, and the third is the one about versions, which kdav does not have. All three
     * are refused with the condition code. No body, broken XML and a depth that does not exist are bad requests, and
     * where nothing exists the answer is 404.
     */
    @Test
    fun `3_6 a report that is not supported`() = aclTest {
        send("PUT", "/a", "x")
        for ((path, name) in listOf("/a" to "sync-collection", "/a" to "principal-match", "/a" to "version-tree")) {
            val response = send("REPORT", path, "<$name xmlns='DAV:'/>")
            assertEquals(403, response.status.value)
            assertEquals("supported-report", error(response).first)
        }
        assertEquals(400, status("REPORT", "/a"))
        assertEquals(400, status("REPORT", "/a", body = "<expand-property"))
        assertEquals(400, status("REPORT", "/a", "Depth" to "2", body = "<expand-property xmlns='DAV:'/>"))
        assertEquals(404, status("REPORT", "/missing", body = "<expand-property xmlns='DAV:'/>"))
    }

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.6):
     *
     * > The request MAY include a Depth header. If no Depth header is included, Depth:0 is assumed.
     *
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.6):
     *
     * > The request MUST be applied separately to the collection itself and to all members of the collection that
     * > satisfy the Depth value. The DAV:prop element of a DAV:response for a given resource MUST contain the requested
     * > report for that resource.
     *
     * The default is 0, and not `infinity` as for PROPFIND. The collection has two levels, so every depth has a
     * different result.
     */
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

    /**
     * [Section 3.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.8):
     *
     * > The properties reported in the DAV:prop elements of the DAV:multistatus element MUST be those identified by the
     * > DAV:property elements in the DAV:expand-property element.
     *
     * Without anything nested, the report is like a PROPFIND. The test asks for a live property, for one with a URL,
     * which must stay a URL, and for a dead one in another namespace that has an attribute. Two that do not exist are
     * reported with 404.
     */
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

    /**
     * [Section 3.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.8):
     *
     * > The nested DAV:property elements can in turn contain DAV:property elements, so that multiple levels of DAV:href
     * > expansion can be requested.
     *
     * One request asks for the current user, for the user's name and groups, and for the names of the groups. Without
     * the report this would take four. A property that does not exist must be reported with 404 on the inner level as
     * well.
     */
    @Test
    fun `3_8 every href is replaced by the properties of the resource`() = aclTest {
        val groupNames = "<property name='displayname'/><property name='nope'/>"
        val wanted = "<property name='current-user-principal'><property name='displayname'/>" +
            "<property name='group-membership'>$groupNames</property></property>"
        val user = expand("/", wanted).properties("/").values.single().childElements.single()
        assertEquals(ALICE, href(user))
        assertEquals("alice", properties(user).getValue("displayname").textContent)
        val groups = properties(user).getValue("group-membership").childElements
        assertEquals(listOf("/.kdav-principals/groups/61001", STAFF), groups.map { href(it) })
        assertEquals(listOf("alice", "staff"), groups.map { properties(it).getValue("displayname").textContent })
        for (group in groups) assertEquals(setOf("nope"), properties(group, 404).keys)
    }

    /**
     * [Section 3.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.8):
     *
     * > every DAV:href in the value of the corresponding property is replaced by a DAV:response element
     *
     * In an ACL, the URL of a principal is not directly in the property but three elements further in. It must be
     * replaced there, and everything around it must stay, like the privileges in the same ACE.
     */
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

    /**
     * [Section 3.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.8):
     *
     * > retrieving in one request the properties from the resources identified by those DAV:href elements.
     *
     * A dead property has four URLs: of nothing, of a file that the user may not read, on another server, and one that
     * is not http. The RFC does not say what to do with them. kdav gives each a `response` with a status, as in a
     * PROPFIND, and leaves none out. The file that cannot be read has the missing privilege, too.
     *
     * kdav must never send a request to the other server. Otherwise a client could use it to reach servers that only
     * kdav can reach.
     */
    @Test
    fun `3_8 hrefs that lead nowhere or to something unreadable have a status`() = aclTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "x")
        setAcl("/b", grant("owner", "write"))
        val links = listOf("/missing", "/b", "http://other.test/", "mailto:a@example.com", "/" + "x".repeat(256))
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
        assertEquals(listOf("404", "403", "404", "404", "414"), statuses)
        assertEquals(listOf("/b" to "read"), neededPrivileges(responses[1].childNamed("error")))
    }

    /**
     * [Section 3.8](https://www.rfc-editor.org/rfc/rfc3253.html#section-3.8):
     *
     * > `<!ATTLIST property name NMTOKEN #REQUIRED>`
     *
     * The name goes into the answer as the name of an element. So it must be one that is possible there: not missing or
     * empty, and without spaces, colons, or anything that would change the XML.
     */
    @Test
    fun `3_8 names that are not XML names are bad requests`() = aclTest {
        for (attributes in listOf("", "name=''", "name='a b'", "name='a:b'", "name='&lt;x/>'", "name='1'")) {
            val body = "<expand-property xmlns='DAV:'><property $attributes/></expand-property>"
            assertEquals(400, status("REPORT", "/", body = body), attributes)
        }
    }
}
