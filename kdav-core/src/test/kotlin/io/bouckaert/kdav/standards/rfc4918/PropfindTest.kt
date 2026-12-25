package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import javax.xml.namespace.QName
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PropfindTest {
    private val tree = listOf("/", "/a", "/c/", "/c/b", "/c/d/", "/c/d/e")

    private suspend fun WebDavTestScope.createTree() =
        tree.drop(1).forEach { if (it.endsWith("/")) send("MKCOL", it) else send("PUT", it, "x") }

    @Test
    fun `9_1 Depth 0 covers only the resource`() = webDavTest {
        createTree()
        assertEquals(listOf("/"), propfind("/", "0").hrefs)
    }

    @Test
    fun `9_1 Depth 1 covers the resource and its members`() = webDavTest {
        createTree()
        assertEquals(setOf("/", "/a", "/c/"), propfind("/", "1").hrefs.toSet())
    }

    @Test
    fun `9_1 Depth infinity covers everything and is the default`() = webDavTest {
        createTree()
        for (depth in listOf("infinity", "Infinity", null)) {
            assertEquals(tree, propfind("/", depth).hrefs.sorted())
        }
    }

    @Test
    fun `10_2 an invalid Depth is a bad request`() = webDavTest {
        assertEquals(HttpStatusCode.BadRequest, send("PROPFIND", "/") { headers["Depth"] = "2" }.status)
    }

    @Test
    fun `9_1 an unmapped URL is 404`() = webDavTest {
        assertEquals(HttpStatusCode.NotFound, send("PROPFIND", "/missing").status)
    }

    @Test
    fun `9_1 prop returns named properties and reports missing ones as 404`() = webDavTest {
        send("PUT", "/a", "hello")
        val body = """<propfind xmlns="DAV:"><prop><getcontentlength/><x:nope xmlns:x="urn:x"/><none xmlns=""/></prop></propfind>"""
        val result = propfind("/a", body = body)
        assertEquals(setOf(davName("getcontentlength")), result.properties("/a").keys)
        assertEquals("5", result.value("/a", "getcontentlength"))
        assertEquals(
            setOf(QName("urn:x", "nope"), QName("none")),
            result.properties("/a", 404).keys,
        )
    }

    @Test
    fun `9_1 an empty body is treated as allprop`() = webDavTest {
        send("PUT", "/a", "x")
        val allprop = propfind("/a", body = """<D:propfind xmlns:D="DAV:"><D:allprop/></D:propfind>""")
        assertEquals(allprop.properties("/a").keys, propfind("/a").properties("/a").keys)
        assertContains(allprop.properties("/a").keys, davName("getetag"))
        assertEquals(emptyMap(), allprop.properties("/a", 404))
    }

    @Test
    fun `9_1 include adds to allprop`() = webDavTest {
        val body = """<D:propfind xmlns:D="DAV:"><D:allprop/><D:include><D:nope/></D:include></D:propfind>"""
        val result = propfind("/", body = body)
        assertContains(result.properties("/").keys, davName("resourcetype"))
        assertEquals(setOf(davName("nope")), result.properties("/", 404).keys)
    }

    @Test
    fun `9_1 propname returns names without values`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/a", body = """<D:propfind xmlns:D="DAV:"><D:propname/></D:propfind>""")
        // Other RFCs keep these out of allprop.
        val expected = propfind("/a").properties("/a").keys +
            listOf(
                "supported-live-property-set", "supported-method-set", "supported-report-set", "current-user-principal",
                "resource-id", "owner", "group", "supported-privilege-set", "current-user-privilege-set", "acl",
                "acl-restrictions", "inherited-acl-set", "principal-collection-set",
                "supported-query-grammar-set",
            ).map { davName(it) }
        assertEquals(expected, result.properties("/a").keys)
        assertTrue(result.properties("/a").values.all { !it.hasChildNodes() })
    }

    @Test
    fun `8_2 a malformed or invalid body is a bad request`() = webDavTest {
        val bodies = listOf(
            "<D:propfind xmlns:D='DAV:'>",
            "<D:propfind/>", // undeclared prefix
            "<D:other xmlns:D='DAV:'/>",
            "<D:propfind xmlns:D='DAV:'/>",
            "<D:propfind xmlns:D='DAV:'><D:propname/><D:allprop/></D:propfind>",
        )
        for (body in bodies) assertEquals(HttpStatusCode.BadRequest, send("PROPFIND", "/", body).status, body)
    }

    @Test
    fun `17 unexpected elements and attributes are ignored`() = webDavTest {
        val body = """<D:propfind xmlns:D="DAV:" x="y"><E:extra xmlns:E="urn:e"><D:propname/></E:extra><D:prop><D:resourcetype/></D:prop></D:propfind>"""
        assertEquals(setOf(davName("resourcetype")), propfind("/", body = body).properties("/").keys)
    }

    @Test
    fun `20_6 external entities are refused with no-external-entities`() = webDavTest {
        val body = """<!DOCTYPE p [<!ENTITY e SYSTEM "file:///etc/passwd">]><D:propfind xmlns:D="DAV:"><D:prop>&e;</D:prop></D:propfind>"""
        val response = send("PROPFIND", "/", body)
        assertEquals(HttpStatusCode.Forbidden, response.status)
        val error = parseXml(response.bodyAsText().toByteArray())
        assertEquals("error", error.localName)
        assertEquals("no-external-entities", error.firstChild.localName)
    }

    @Test
    fun `5_2 a collection URL without its slash works and returns Content-Location`() = webDavTest {
        send("MKCOL", "/c")
        assertEquals("/c/", send("PROPFIND", "/c") { headers["Depth"] = "0" }.headers["Content-Location"])
        assertEquals(listOf("/c/"), propfind("/c").hrefs)
    }

    @Test
    fun `8_3 hrefs are percent-encoded and usable as request URLs`() = webDavTest {
        val names = listOf("a b", "ü", "50%", "x&y<z>", "q?r#s", "a+b;c")
        for (name in names) directory.resolve(name).writeText(name)
        val hrefs = propfind("/", "1").hrefs - "/"
        assertEquals(names.size, hrefs.size)
        assertEquals(names.toSet(), hrefs.map { send("GET", it).bodyAsText() }.toSet())
    }
}
