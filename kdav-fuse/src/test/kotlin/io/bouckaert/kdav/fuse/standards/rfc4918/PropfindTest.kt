package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import java.time.Instant
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the client asks with PROPFIND, and how it understands the answers (RFC 4918, mostly section 9.1).
 *
 * What counts for all XML, whatever it says, is in [XmlTest].
 */
class PropfindTest {
    /** The names in the folder `/a`, if the server answers with these [responses]. */
    private fun names(vararg responses: String): List<String> =
        FakeServer.always(FakeServer.multiStatus(*responses)).use { server ->
            buildList { WebDavClient(server.url).list("/a") { name, _ -> add(name) } }
        }

    /**
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-5.2):
     *
     * > In general, clients SHOULD use the trailing slash form of collection names.
     *
     * These requests are only for folders. Their URLs must end with a slash, and so must the one that a folder is moved
     * to.
     */
    @Test
    fun `5_2 the URL of a folder ends with a slash`() = FakeServer.agreeing().use {
        val client = WebDavClient(it.url)
        client.list("/a") { _, _ -> }
        client.createFolder("/a")
        client.move("/a", "/b", isFolder = true)
        client.deleteFolder("/b", modified = Instant.EPOCH)
        assertEquals(listOf("PROPFIND /a/", "MKCOL /a/", "MOVE /a/", "DELETE /b/"), it.requests.map { "$it" })
        assertEquals("/b/", it.requests[2]["Destination"])
    }

    /**
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-5.2):
     *
     * > If clients do not use the trailing slash form the client needs to be prepared to see a redirect response.
     *
     * A server that does this says that `/a` is at `/a/`. The client would have to ask there, and find a folder.
     */
    @Ignore(
        "When a program looks at a name for the first time, nobody knows yet whether it is a folder, so kdav-fuse " +
            "has to ask without a slash. The RFC lets a server answer nevertheless, and kdav, the only server that " +
            "kdav-fuse is for, always does. With one that sends a redirect instead, folders would be errors. To " +
            "follow it would mean to decide for each method, and for each place that it leads to, whether that is " +
            "safe, and none of this would ever be used.",
    )
    @Test
    fun `5_2 a redirect to the form with a slash is followed`() = FakeServer.answering {
        if (it.target == "/a") FakeServer.empty(301, "Location: /a/")
        else FakeServer.found("/a/", FakeServer.COLLECTION)
    }.use {
        assertTrue(WebDavClient(it.url).find("/a").isFolder)
    }

    /**
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-5.2):
     *
     * > Clients MUST be able to support the case where WebDAV resources are contained inside non-WebDAV resources.
     *
     * Only what is in `/servlet/dav/` is WebDAV on this server, and everything else is an error. The client must find
     * what it needs there, and never look anywhere else.
     */
    @Test
    fun `5_2 a server can have more than WebDAV`() = FakeServer.answering {
        when {
            !it.target.startsWith("/servlet/dav/") -> FakeServer.empty(405)
            it.method == "OPTIONS" -> FakeServer.empty(200, "DAV: 1, sabredav-partialupdate")
            it["Depth"] == "0" -> FakeServer.found(it.target, "${FakeServer.COLLECTION}$QUOTA")
            else -> FakeServer.multiStatus(FakeServer.resource(it.target), FakeServer.resource("${it.target}b"))
        }
    }.use {
        val client = WebDavClient(it.url.resolve("/servlet/dav"))
        assertTrue(client.learnFeatures())
        assertTrue(client.find("/").isFolder)
        assertEquals(5, client.quota()?.available)
        assertEquals(listOf("", "b"), buildList { client.list("/") { name, _ -> add(name) } })
        assertEquals(setOf("/servlet/dav/"), it.requests.map { request -> request.target }.toSet())
    }

    /**
     * [Section 8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.3):
     *
     * > The sender has a choice between two approaches: using a relative reference, which is resolved against the
     * > Request-URI, or a full URI. ... WebDAV only uses one form of relative reference in its extensions, the absolute
     * > path.
     *
     * One file has a full URL here, and the other only a path.
     */
    @Test
    fun `8_3 a server can answer with whole URLs or with paths`() = assertEquals(
        listOf("b c", "d"),
        names(FakeServer.resource("http://www.example.com/a/b%20c"), FakeServer.resource("/a/d")),
    )

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > A client MUST submit a Depth header with a value of "0", "1", or "infinity" with a PROPFIND request.
     *
     * The client has three questions: what something is, what is in a folder, and how much room there is.
     */
    @Test
    fun `9_1 every request says how deep it goes`() = FakeServer.agreeing().use {
        val client = WebDavClient(it.url)
        client.find("/a")
        client.list("/") { _, _ -> }
        client.quota()
        assertEquals(listOf<String?>("0", "1", "0"), it.requests.map { request -> request["Depth"] })
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > Instead, WebDAV clients can use propname requests to discover what live properties exist, and request named
     * > properties when retrieving values.
     *
     * An `allprop` would let the server decide, and it does not have to send all live properties then. So each request
     * has to be a `prop` with the names of properties.
     */
    @Test
    fun `9_1 properties are asked for by their names`() = FakeServer.answering {
        if (it.method == "OPTIONS") FakeServer.empty(200, "DAV: <https://bouckaert.io/kdav/modified>")
        else FakeServer.found(it.target)
    }.use {
        val client = WebDavClient(it.url)
        client.find("/a")
        client.learnFeatures() // from now on, it asks for more
        client.find("/a")
        client.list("/") { _, _ -> }
        client.quota()
        val requests = it.requests.filter { request -> request.method == "PROPFIND" }
        assertEquals(4, requests.size)
        for (request in requests) {
            assertContains(request.body, Regex("<propfind [^>]*><prop><.*/></prop></propfind>"))
            assertFalse("allprop" in request.body)
        }
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > All servers MUST support returning a response of content type text/xml or application/xml that contains a
     * > multistatus XML element that describes the results of the attempts to retrieve the various properties.
     *
     * The server decides which one it is, so the same answer has to be understood with both.
     */
    @Test
    fun `9_1 XML can have either of its types`() {
        val answer = "<multistatus xmlns=\"DAV:\">${FakeServer.resource("/a", SIZE)}</multistatus>"
        for (type in listOf("text/xml", "application/xml", "application/xml; charset=\"utf-8\"")) {
            FakeServer.always(FakeServer.xml(answer, type)).use {
                assertEquals(5, WebDavClient(it.url).find("/a").size, type)
            }
        }
    }

    /**
     * [Section 9.1.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1.2):
     *
     * > The list below summarizes the most common status codes used inside 'propstat'; however, clients should be
     * > prepared to handle other 2/3/4/5xx series status codes as well.
     *
     * A server can say something of a property although it does not let the client have it. Only what comes with a
     * success may count, whichever one that is, and wherever it is between the others.
     */
    @Test
    fun `9_1_2 only properties with a success count`() {
        fun propstat(properties: String, status: String) =
            "<propstat><prop>$properties</prop><status>HTTP/1.1 $status</status></propstat>"
        for (status in listOf("302 Found", "401 Unauthorized", "403 Forbidden", "404 Not Found", "599 Unknown")) {
            for (success in listOf("200 OK", "299 Unknown")) {
                val parts = listOf(propstat("<getetag>\"e\"</getetag>", status), propstat(SIZE, success))
                for (order in listOf(parts, parts.reversed())) {
                    val answer = "<response><href>/a</href>${order.joinToString("")}</response>"
                    FakeServer.always(FakeServer.multiStatus(answer)).use {
                        val attributes = WebDavClient(it.url).find("/a")
                        assertEquals(5, attributes.size, answer)
                        assertNull(attributes.etag, answer)
                    }
                }
            }
        }
    }

    /**
     * [Section 13](https://www.rfc-editor.org/rfc/rfc4918.html#section-13):
     *
     * > The 'multistatus' root element holds zero or more 'response' elements in any order, each with information about
     * > an individual resource.
     *
     * So the folder itself does not have to come first, and must never be shown as something that is in it. It gets an
     * empty name. If there is no element at all, a folder is empty, and a file does not exist.
     */
    @Test
    fun `13 the folder itself can be anywhere in the answer`() {
        val folder = FakeServer.resource("/a/", FakeServer.COLLECTION)
        val files = listOf("b", "c").map { FakeServer.resource("/a/$it") }
        assertEquals(listOf("", "b", "c"), names(folder, files[0], files[1]))
        assertEquals(listOf("b", "", "c"), names(files[0], folder, files[1]))
        assertEquals(listOf("c", "b", ""), names(files[1], files[0], folder))
        assertEquals(emptyList(), names())
        FakeServer.always(FakeServer.multiStatus()).use {
            assertFails(Failure.NotFound) { WebDavClient(it.url).find("/a") }
        }
    }

    /**
     * [Section 15.9](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.9):
     *
     * > If the element contains the 'collection' child element plus additional unrecognized elements, it should
     * > generally be treated as a collection. If the element contains no recognized child elements, it should be
     * > treated as a non-collection resource.
     *
     * The first type here is the example of the RFC.
     */
    @Test
    fun `15_9 what else a folder is does not matter`() {
        val search = "<f:search-results xmlns:f=\"http://www.example.com/ns\"/>"
        for ((types, isFolder) in listOf("<collection/>$search" to true, search to false, "" to false)) {
            FakeServer.always(FakeServer.found("/a", "<resourcetype>$types</resourcetype>")).use {
                val attributes = WebDavClient(it.url).find("/a")
                assertEquals(isFolder, attributes.isFolder, types)
                assertEquals(!isFolder, attributes.isFile, types)
            }
        }
    }

    private companion object {
        const val SIZE = "<getcontentlength>5</getcontentlength>"
        const val QUOTA = "<quota-available-bytes>5</quota-available-bytes>"
    }
}
