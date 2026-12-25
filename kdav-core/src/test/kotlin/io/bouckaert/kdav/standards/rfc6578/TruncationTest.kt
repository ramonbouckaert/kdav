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

/**
 * Reports that don't have all changes at once (RFC 6578
 * [section 3.6](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.6) and
 * [section 3.7](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.7)).
 *
 * A client can limit the size of a report, and then ask for the rest with the token that it got. kdav sets no limit by
 * itself.
 */
class TruncationTest {
    /** Creates three files, and a collection with two more. */
    private suspend fun WebDavTestScope.createMembers() {
        send("MKCOL", "/c")
        for (path in listOf("/a", "/b", "/c/d", "/c/e", "/f")) send("PUT", path, "x")
    }

    /** Every report from [token] to the present state, with at most [limit] members in each. */
    private suspend fun WebDavTestScope.pages(token: String, limit: Int): List<SyncReport> {
        val pages = mutableListOf(sync("/", token, "infinite", limit))
        while (pages.last().isTruncated) pages += sync("/", pages.last().token, "infinite", limit)
        return pages
    }

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.6):
     *
     * > If the result set is truncated, the response MUST use status code 207 (Multi-Status), return a DAV:multistatus
     * > response body, and indicate a status of 507 (Insufficient Storage) for the request-URI. That DAV:response
     * > element SHOULD include a DAV:error element with the DAV:number-of-matches-within-limits precondition
     *
     * Despite its name, 507 is not an error here. It is how the client finds out that it has to ask again.
     */
    @Test
    fun `3_6 a truncated result has status 507 for the request-URI`() = webDavTest {
        createMembers()
        val report = sync("/", limit = 1)
        assertEquals(listOf("/a"), report.changed)
        assertEquals("HTTP/1.1 507 Insufficient Storage", report.result.status("/"))
        assertEquals(davName("number-of-matches-within-limits"), report.result.error("/"))
    }

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.6):
     *
     * > That allows the client to use the returned DAV:sync-token to fetch the next set of changes. In this way, the
     * > client can effectively "page" through the entire set of changes in a consistent manner.
     *
     * First the client gets all six members in three pages. Then there are changes and deletions, which come in two
     * pages. Every change must be there exactly once, and nothing must be left at the end.
     */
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

    /**
     * [Section 3.6](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.6):
     *
     * > When truncation occurs, the DAV:sync-token value returned in the response MUST represent the correct state for
     * > the partial set of changes returned.
     *
     * The client has the first page when files change that were on it, files that were not, and a new one is added
     * whose name comes before all others. The next pages must have all of this, and with the present entity tags. A
     * server that simply went on in the list of names would leave out the changes in the first part.
     */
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

    /**
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.7):
     *
     * > A client can limit the number of results returned by the server through use of the DAV:limit element
     * > (\[RFC5323\], Section 5.17) in the request body.
     *
     * There are four members. A limit of exactly four must not have 507, because nothing is missing. A number that is
     * larger than any integer type is a limit as well.
     */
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

    /**
     * [Section 3.7](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.7):
     *
     * > If a server is unable to truncate the result at or below the requested number, then it MUST fail the request
     * > with a DAV:number-of-matches-within-limits postcondition error.
     *
     * With a limit of 0, a client would ask again and again and never get any further. So kdav refuses it, with the
     * status from the example in [section 3.12](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.12).
     */
    @Test
    fun `3_7 a limit that no result can be within`() = webDavTest {
        createMembers()
        val response = requestSync("/", limit = 0)
        assertEquals(HttpStatusCode.InsufficientStorage, response.status)
        assertEquals("number-of-matches-within-limits", error(response).first)
    }
}
