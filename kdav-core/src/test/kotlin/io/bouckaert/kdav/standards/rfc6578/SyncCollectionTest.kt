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

class SyncCollectionTest {
    private suspend fun WebDavTestScope.hasReport(path: String) =
        property(path, "supported-report-set").childElements.any {
            it.childElements.single().childElements.single().qName == davName("sync-collection")
        }

    @Test
    fun `3_2 the report is listed on collections that support it`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertTrue(hasReport("/"))
        assertTrue(hasReport("/c/"))
        assertTrue(!hasReport("/c/a"))
    }

    @Test
    fun `3_2 the request-URI must identify a collection`() = webDavTest {
        send("PUT", "/a", "x")
        val response = requestSync("/a")
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("supported-report", error(response).first)
        assertEquals(404, requestSync("/missing/").status.value)
    }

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

    @Test
    fun `3_2 the only Depth is 0, which is the default`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(listOf("/a"), sync("/").changed)
        assertEquals(listOf("/a"), sync("/", headers = arrayOf("Depth" to "0")).changed)
        for (depth in listOf("1", "infinity")) {
            assertEquals(HttpStatusCode.BadRequest, requestSync("/", headers = arrayOf("Depth" to depth)).status)
        }
    }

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

    @Test
    fun `3_2 the properties that were asked for`() = webDavTest {
        send("PUT", "/a", "x")
        val result = sync("/", properties = "<getetag/><getcontentlength/><missing/>").result
        assertEquals(setOf(davName("getetag"), davName("getcontentlength")), result.properties("/a").keys)
        assertEquals(setOf(davName("missing")), result.properties("/a", 404).keys)
        assertNull(sync("/", properties = "").result.status("/a"))
    }

    @Test
    fun `3_2 the token is a URI`() = webDavTest {
        send("PUT", "/a%20%C3%A9%26%3F", "x")
        send("PUT", "/b", "x")
        for (token in listOf(sync("/").token, sync("/", limit = 1).token)) {
            assertTrue(URI(token).isAbsolute, token)
            assertNull(URI(token).fragment, token)
        }
    }

    @Test
    fun `3_2 a token must have been given out for this collection`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/d")
        val token = sync("/c/").token
        val invalid = listOf(
            "http://example.com/ns/sync/1234",
            "x",
            token.dropLast(1),
            token.replace("/2", "/1"), // from another century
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

    @Test
    fun `3_2 a token that is too old`() = webDavTest {
        val token = sync("/").token
        destroySnapshots(directory)
        val response = requestSync("/", token)
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("valid-sync-token", error(response).first)
        assertNotEquals(token, sync("/").token)
    }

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
