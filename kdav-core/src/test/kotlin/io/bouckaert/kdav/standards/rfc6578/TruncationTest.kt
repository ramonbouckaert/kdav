package io.bouckaert.kdav.standards.rfc6578

import io.bouckaert.kdav.SyncReport
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.requestSync
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.syncBody
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TruncationTest {
    private suspend fun WebDavTestScope.createMembers() {
        send("MKCOL", "/c")
        for (path in listOf("/a", "/b", "/c/d", "/c/e", "/f")) send("PUT", path, "x")
    }

    private suspend fun WebDavTestScope.pages(token: String, limit: Int): List<SyncReport> {
        val pages = mutableListOf(sync("/", token, "infinite", limit))
        while (pages.last().isTruncated) pages += sync("/", pages.last().token, "infinite", limit)
        return pages
    }

    @Test
    fun `3_6 a truncated result has status 507 for the request-URI`() = webDavTest {
        createMembers()
        val report = sync("/", limit = 1)
        assertEquals(listOf("/a"), report.changed)
        assertEquals("HTTP/1.1 507 Insufficient Storage", report.result.status("/"))
        assertEquals(davName("number-of-matches-within-limits"), report.result.error("/"))
    }

    @Test
    fun `3_6 the tokens lead through all changes`() = webDavTest {
        createMembers()
        val first = pages("", 2)
        val all = listOf("/a", "/b", "/c/", "/c/d", "/c/e", "/f")
        assertEquals(all.chunked(2), first.map { it.changed })

        send("PUT", "/a", "longer")
        send("DELETE", "/b")
        send("DELETE", "/c")
        send("PUT", "/g", "x")
        send("PUT", "/h", "x")
        val next = pages(first.last().token, 3)
        assertEquals(listOf(listOf("/a", "/b", "/c/"), listOf("/g", "/h")), next.map { it.hrefs })
        assertEquals(listOf("/b", "/c/"), next.first().removed)
        assertEquals(emptyList(), sync("/", next.last().token, "infinite").hrefs)
    }

    @Test
    fun `3_6 changes made between two pages are not missed`() = webDavTest {
        createMembers()
        val first = sync("/", level = "infinite", limit = 3)
        assertEquals(listOf("/a", "/b", "/c/"), first.changed)
        send("PUT", "/a", "longer") // the client already has the old one
        send("DELETE", "/b")
        send("PUT", "/c/e", "longer")
        send("PUT", "/0", "x")

        val pages = pages(first.token, 3)
        val reported = pages.flatMap { it.hrefs }.toSet()
        assertEquals(setOf("/0", "/a", "/b", "/c/d", "/c/e", "/f"), reported)
        assertEquals(listOf("/b"), pages.flatMap { it.removed })
        for (page in pages) {
            val etag = page.result.takeIf { "/a" in page.hrefs }?.value("/a", "getetag") ?: continue
            assertEquals(send("HEAD", "/a").headers["ETag"], etag)
        }
        assertEquals(emptyList(), sync("/", pages.last().token, "infinite").hrefs)
    }

    @Test
    fun `3_7 a limit that is not reached`() = webDavTest {
        createMembers()
        for (limit in listOf(4, 5, Int.MAX_VALUE)) {
            val report = sync("/", limit = limit)
            assertEquals(4, report.hrefs.size)
            assertFalse(report.isTruncated)
        }
        assertEquals(207, status("REPORT", "/", body = syncBody("", "1", limit = "99999999999999999999")))
        assertTrue(sync("/", limit = 3).isTruncated)
    }

    @Test
    fun `3_7 a limit that no result can be within`() = webDavTest {
        createMembers()
        val response = requestSync("/", limit = 0)
        assertEquals(HttpStatusCode.InsufficientStorage, response.status)
        assertEquals("number-of-matches-within-limits", error(response).first)
    }
}
