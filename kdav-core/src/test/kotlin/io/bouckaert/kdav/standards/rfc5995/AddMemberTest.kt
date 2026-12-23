package io.bouckaert.kdav.standards.rfc5995

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLPart
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private val ADD_MEMBER = davName("add-member")
private val SUPPORTED = davName("supported-live-property-set")

class AddMemberTest {
    private suspend fun WebDavTestScope.properties(path: String, content: String) =
        propfind(path, body = "<propfind xmlns='DAV:'>$content</propfind>")

    /** The URL that a collection says to POST to. */
    private suspend fun WebDavTestScope.addMemberUrl(collection: String): String {
        val property = properties(collection, "<prop><add-member/></prop>").properties(collection)[ADD_MEMBER]!!
        val href = property.childElements.single()
        assertEquals(davName("href"), href.qName)
        return href.textContent
    }

    private suspend fun WebDavTestScope.post(
        collection: String,
        body: String,
        vararg headers: Pair<String, String>,
    ): HttpResponse = send("POST", addMemberUrl(collection), body) {
        for ((name, value) in headers) this.headers[name] = value
    }

    @Test
    fun `3_1 POST to the Add-Member URI stores the body as a new member`() = webDavTest {
        for (collection in listOf("/", "/c/", "/c/d%20%C3%A9/")) {
            if (collection != "/") send("MKCOL", collection)
            val before = propfind(collection, "1").hrefs
            val response = post(collection, "Sample text.", "Content-Type" to "image/x-test")
            assertEquals(HttpStatusCode.Created, response.status)
            val location = response.headers["Location"]!!
            assertEquals(listOf(location), propfind(collection, "1").hrefs - before.toSet())
            val member = send("GET", location)
            assertEquals("Sample text.", member.bodyAsText())
            assertEquals("image/x-test", member.headers["Content-Type"])
            assertEquals(member.headers["ETag"], response.headers["ETag"])
        }
    }

    @Test
    fun `3_1 the Add-Member URI is on the same server`() = webDavTest {
        send("MKCOL", "/c")
        assertTrue(Regex("/([^/].*)?").matches(addMemberUrl("/c/")))
    }

    @Test
    fun `3_1 POST never replaces a member`() = webDavTest {
        val locations = (1..3).map { post("/", "$it", "Slug" to "a.txt").headers["Location"]!! }
        assertEquals(listOf("1", "2", "3"), locations.map { text(it) })
    }

    @Test
    fun `3_1 POST has the same preconditions as PUT, with the same response`() = webDavTest {
        send("MKCOL", "/c")
        lock("/c/", "Depth" to "0")
        send("MKCOL", "/d")
        val refusals = mapOf(
            ("/c/" to emptyArray<Pair<String, String>>()) to HttpStatusCode.Locked,
            ("/c/" to arrayOf("If" to "(<urn:uuid:other>)")) to HttpStatusCode.PreconditionFailed,
            ("/d/" to arrayOf("Content-Range" to "bytes 0-0/2")) to HttpStatusCode.BadRequest,
            ("/d/" to arrayOf("Content-Language" to "not a language")) to HttpStatusCode.BadRequest,
        )
        for ((request, status) in refusals) {
            val (collection, headers) = request
            val put = send("PUT", "${collection}a", "x") { for ((name, value) in headers) this.headers[name] = value }
            val post = post(collection, "x", *headers)
            assertEquals(status, put.status)
            assertEquals(status, post.status)
            assertEquals(put.bodyAsText(), post.bodyAsText())
            assertEquals(listOf(collection), propfind(collection, "1").hrefs)
        }
    }

    @Test
    fun `3_1 POST can add to a locked collection with its token`() = webDavTest {
        send("MKCOL", "/c")
        val token = lockToken("/c/")
        val response = post("/c/", "x", "If" to "(<$token>)")
        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals(listOf(token), activeLocks(response.headers["Location"]!!).map { it.token })
    }

    @Test
    fun `3_2_1 add-member is a protected property of collections`() = webDavTest {
        send("PUT", "/a", "x")
        val file = properties("/a", "<prop><add-member/></prop>")
        assertEquals(setOf(ADD_MEMBER), file.properties("/a", 404).keys)
        for (instruction in listOf("set", "remove")) {
            val prop = "<prop><add-member><href>http://example.org/</href></add-member></prop>"
            val body = "<propertyupdate xmlns='DAV:'><$instruction>$prop</$instruction></propertyupdate>"
            val result = proppatch("/", body)
            assertEquals(setOf(ADD_MEMBER), result.properties("/", 403).keys)
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/", 403))
        }
    }

    @Test
    fun `3_2_1 allprop leaves add-member out`() = webDavTest {
        assertTrue(ADD_MEMBER !in properties("/", "<allprop/>").properties("/"))
        assertContains(properties("/", "<propname/>").properties("/"), ADD_MEMBER)
    }

    /** RFC 3253 section 3.1.4 defines the property. */
    @Test
    fun `3_2_1 supported-live-property-set lists every live property`() = webDavTest {
        suspend fun supported(path: String): Set<QName> {
            val result = properties(path, "<prop><supported-live-property-set/></prop>").properties(path)
            return result[SUPPORTED]!!.childElements.map {
                assertEquals(davName("supported-live-property"), it.qName)
                it.child(davName("prop"))!!.childElements.single().qName
            }.toSet()
        }
        send("PUT", "/a", "x") { headers["Content-Language"] = "en" }
        val dead = "<propertyupdate xmlns='DAV:'><set><prop><dead xmlns='urn:x'/></prop></set></propertyupdate>"
        for (path in listOf("/", "/a")) {
            proppatch(path, dead)
            val live = properties(path, "<propname/>").properties(path).keys - QName("urn:x", "dead")
            assertEquals(live, supported(path))
        }
        assertContains(supported("/"), ADD_MEMBER)
        assertTrue(ADD_MEMBER !in supported("/a"))
        assertTrue(SUPPORTED !in propfind("/").properties("/")) // RFC 3253 section 3.11
    }

    @Test
    fun `3_3 Slug suggests a name`() = webDavTest {
        val location = post("/", "x", "Slug" to "The Beach at S%C3%A8te").headers["Location"]!!
        assertEquals("/The Beach at S\u00e8te", location.decodeURLPart())
        assertEquals("x", text(location))
        assertNotEquals(location, post("/", "y").headers["Location"])
    }
}
