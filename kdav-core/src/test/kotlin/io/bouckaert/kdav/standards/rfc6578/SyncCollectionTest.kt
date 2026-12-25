package io.bouckaert.kdav.standards.rfc6578

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.destroySnapshot
import io.bouckaert.kdav.destroySnapshots
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.property
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.requestSync
import io.bouckaert.kdav.snapshotsFor
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.syncBody
import io.bouckaert.kdav.syncToken
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The report `sync-collection` (RFC 6578 [section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2)), with
 * which a client asks what has changed in a collection since last time.
 *
 * The client sends the token from its last report, and gets the changes and a new token. In kdav a token stands for a
 * ZFS snapshot, and the changes are the differences between two of them. Which changes count is in
 * [ReportedChangeTest], how deep the report goes in [SyncLevelTest], and what happens with very long ones in
 * [TruncationTest].
 */
class SyncCollectionTest {
    /** Whether the property `supported-report-set` of [path] lists the report. */
    private suspend fun WebDavTestScope.hasReport(path: String) =
        property(path, "supported-report-set").childElements.any {
            it.childElements.single().childElements.single().qName == davName("sync-collection")
        }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > If the DAV:sync-collection report is implemented by a WebDAV server, then the server MUST list the report in
     * > the "DAV:supported-report-set" property on any collection that supports synchronization.
     *
     * This is how clients find out that they can use it, and don't have to list everything each time. A file must not
     * have it.
     */
    @Test
    fun `3_2 the report is listed on collections that support it`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertTrue(hasReport("/"))
        assertTrue(hasReport("/c/"))
        assertTrue(!hasReport("/c/a"))
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > The request-URI MUST identify a collection.
     *
     * A file gets 403 with the condition code for a report that is not supported (RFC 3253), and a URL without anything
     * gets 404.
     */
    @Test
    fun `3_2 the request-URI must identify a collection`() = webDavTest {
        send("PUT", "/a", "x")
        val response = requestSync("/a")
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("supported-report", error(response).first)
        assertEquals(404, requestSync("/missing/").status.value)
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > The request body MUST be a DAV:sync-collection XML element (see Section 6.1), which MUST contain one
     * > DAV:sync-token XML element, one DAV:sync-level element, and one DAV:prop XML element, and MAY contain a
     * > DAV:limit XML element.
     *
     * Each of the three is missing once and there twice once. The level 2 does not exist, and the last three have a
     * limit that is no number, negative or empty. All get 400.
     */
    @Test
    fun `3_2 the body must have one sync-token, one sync-level and one prop`() = webDavTest {
        val incomplete = listOf(
            syncBody(token = null, level = "1"),
            syncBody(token = "", level = null),
            syncBody(token = "", level = "2"),
            syncBody(token = "", level = "1", properties = null),
            syncBody(token = "", level = "1").replace("<sync-token>", "<sync-token/><sync-token>"),
            syncBody(token = "", level = "1").replace("<sync-level>", "<sync-level>1</sync-level><sync-level>"),
            syncBody(token = "", level = "1").replace("<prop>", "<prop/><prop>"),
            syncBody(token = "", level = "1", limit = "many"),
            syncBody(token = "", level = "1", limit = "-1"),
            syncBody(token = "", level = "1").replace("<prop>", "<limit/><prop>"),
        )
        for (body in incomplete) assertEquals(400, status("REPORT", "/", body = body), body)
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > This report is only defined when the Depth header has value "0"; other values result in a 400 (Bad Request)
     * > error response. Note that \[RFC3253\], Section 3.6, states that if the Depth header is not present, it defaults
     * > to a value of "0".
     *
     * How deep the report goes is in the body, as `sync-level`.
     */
    @Test
    fun `3_2 the only Depth is 0, which is the default`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(listOf("/a"), sync("/").changed)
        assertEquals(listOf("/a"), sync("/", headers = arrayOf("Depth" to "0")).changed)
        for (depth in listOf("1", "infinity")) {
            assertEquals(HttpStatusCode.BadRequest, requestSync("/", headers = arrayOf("Depth" to depth)).status)
        }
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > The response body for a successful request MUST be a DAV:multistatus XML element, which MUST contain one
     * > DAV:sync-token element in addition to one DAV:response element for each member URL that was added, has had its
     * > mapped resource changed, or was deleted since the last synchronization operation
     *
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > For members that have changed (i.e., are new or have had their mapped resource modified), the DAV:response MUST
     * > contain at least one DAV:propstat element and MUST NOT contain any DAV:status element. For members that have
     * > been removed, the DAV:response MUST contain one DAV:status with a value set to '404 Not Found' and MUST NOT
     * > contain any DAV:propstat element.
     *
     * After the first report, one file is changed, one is added, one is deleted, and one stays the same. The second
     * report must have the first three and not the last. Clients tell the kinds of changes apart by where the status
     * is, so this is checked for each. The token is at the end, as in the DTD of
     * [section 6.4](https://www.rfc-editor.org/rfc/rfc6578.html#section-6.4).
     */
    @Test
    fun `3_2 the response has one sync-token and a response for each member that changed`() = webDavTest {
        for (name in listOf("same", "changed", "removed")) send("PUT", "/$name", "x")
        val token = sync("/").token
        send("PUT", "/changed", "longer")
        send("PUT", "/added", "x")
        send("DELETE", "/removed")

        val root = parseXml(requestSync("/", token).bodyAsBytes())
        assertEquals(davName("multistatus"), root.qName)
        assertEquals("sync-token", root.childElements.last().localName) // section 6.4 puts it at the end
        assertEquals(4, root.childElements.size)

        val report = sync("/", token)
        assertEquals(setOf("/added", "/changed", "/removed"), report.hrefs.toSet())
        for (href in listOf("/added", "/changed")) {
            assertEquals(send("HEAD", href).headers["ETag"], report.result.value(href, "getetag"))
            assertNull(report.result.status(href)) // must not have a status of its own
        }
        assertEquals("HTTP/1.1 404 Not Found", report.result.status("/removed"))
        assertTrue(report.result.properties("/removed").isEmpty())
        assertTrue(report.result.properties("/removed", 404).isEmpty())
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > In the case where multiple member URLs of the request-URI are mapped to the same resource, if the resource is
     * > changed, each member URL MUST be returned in the response.
     *
     * One file has three names in two collections, and is changed by one of them. This is the reason why kdav compares
     * snapshots itself. The command `zfs diff` reports only one of the names.
     */
    @Test
    fun `3_2 a member URL for each binding of a resource that changed`() = webDavTest {
        for (name in listOf("c", "d")) send("MKCOL", "/$name")
        send("PUT", "/c/a", "x")
        bind("/c", "b", "/c/a")
        bind("/d", "e", "/c/a")
        val token = sync("/", level = "infinite").token
        send("PUT", "/d/e", "longer")
        assertEquals(listOf("/c/a", "/c/b", "/d/e"), sync("/", token, "infinite").changed)
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > For members that have changed (i.e., are new or have had their mapped resource modified), the DAV:response MUST
     * > contain at least one DAV:propstat element
     *
     * A property that does not exist must be reported with 404, as in a PROPFIND. If the client asks for no properties,
     * there must still be a `propstat` and no status, because the member would otherwise look as if it had been
     * removed.
     */
    @Test
    fun `3_2 the properties that were asked for`() = webDavTest {
        send("PUT", "/a", "x")
        val result = sync("/", properties = "<getetag/><getcontentlength/><missing/>").result
        assertEquals(setOf(davName("getetag"), davName("getcontentlength")), result.properties("/a").keys)
        assertEquals(setOf(davName("missing")), result.properties("/a", 404).keys)
        assertNull(sync("/", properties = "").result.status("/a"))
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > However, the token MUST be a valid URI to allow its use in an If precondition request header (see Section 5).
     *
     * The token of a truncated report also says how far the report got, so it contains the name of a file. Here the
     * name has a space, an accent, `&` and `?`, which must all be escaped. There can be no fragment, since an `If`
     * header does not allow it.
     */
    @Test
    fun `3_2 the token is a URI`() = webDavTest {
        send("PUT", "/a%20%C3%A9%26%3F", "x")
        send("PUT", "/b", "x")
        for (token in listOf(sync("/").token, sync("/", limit = 1).token)) {
            assertTrue(URI(token).isAbsolute, token)
            assertNull(URI(token).fragment, token)
        }
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > (DAV:valid-sync-token): The DAV:sync-token element value MUST be a valid token previously returned by the
     * > server for the collection targeted by the request-URI.
     *
     * The wrong tokens are the example from the RFC, something that is no URI, a token without its last character, one
     * with another time, one with a broken addition, and good ones for two other collections. Each must be refused with
     * the condition code, and not treated as "nothing has changed". The right one must still work.
     */
    @Test
    fun `3_2 a token must have been given out for this collection`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/d")
        val token = sync("/c/").token
        val invalid = listOf(
            "http://example.com/ns/sync/1234",
            "x",
            token.dropLast(1),
            token.replaceFirst("/2", "/1"), // from another century
            "$token?after=%zz",
            sync("/d/").token,
            sync("/").token,
        )
        for (other in invalid) {
            assertNotEquals(token, other)
            val response = requestSync("/c/", other)
            assertEquals(HttpStatusCode.Forbidden, response.status, other)
            assertEquals("valid-sync-token", error(response).first)
        }
        assertEquals(emptyList(), sync("/c/", token).hrefs)
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.1):
     *
     * > In some cases, a server might only wish to maintain a limited amount of history about changes to a collection.
     * > In that situation, it will return an error to the client when the client presents a token that is "out of
     * > date". At that point, the client has to fall back to synchronizing the entire collection by re-running the
     * > report request using an empty token value.
     *
     * The test destroys the snapshot, as kdav does itself after 7 days. The old token must be refused, and an empty one
     * must work and get another token.
     */
    @Test
    fun `3_2 a token that is too old`() = webDavTest {
        val token = sync("/").token
        destroySnapshots(directory)
        val response = requestSync("/", token)
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("valid-sync-token", error(response).first)
        assertNotEquals(token, sync("/").token)
    }

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.6):
     *
     * > When truncation occurs, the DAV:sync-token value returned in the response MUST represent the correct state for
     * > the partial set of changes returned.
     *
     * The client has read the first page of a report when the snapshot that it started from is destroyed. The second
     * page would have a deletion that only a comparison with that snapshot can show. So the token must be refused. If
     * kdav simply sent what is there now, the client would keep the deleted file forever.
     */
    @Test
    fun `3_2 a token for the next page of a report that is too old`() = webDavTest {
        for (name in listOf("a", "b", "c")) send("PUT", "/$name", "x")
        val first = sync("/").token
        for (name in listOf("a", "c")) send("DELETE", "/$name")
        val page = sync("/", first, limit = 1)
        assertEquals(listOf("/a"), page.removed)
        assertTrue(page.isTruncated)
        // Without what the client had, nothing can tell it that the other file is gone too.
        destroySnapshot(snapshotsFor(directory).first())
        val response = requestSync("/", page.token)
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("valid-sync-token", error(response).first)
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.2):
     *
     * > Even so, servers MUST limit themselves to invalidating tokens only when absolutely necessary.
     *
     * Several devices can have different tokens for the same collection. The test makes four, with one change between
     * each of them. All are used at the end, and each must have only the changes after it.
     */
    @Test
    fun `3_2 tokens stay valid`() = webDavTest {
        val tokens = mutableListOf(sync("/").token)
        for (name in listOf("a", "b", "c")) {
            send("PUT", "/$name", "x")
            tokens += checkNotNull(syncToken("/"))
        }
        assertEquals(tokens.size, tokens.toSet().size)
        val expected = listOf(listOf("/a", "/b", "/c"), listOf("/b", "/c"), listOf("/c"), emptyList())
        assertEquals(expected, tokens.map { sync("/", it).changed })
    }
}
