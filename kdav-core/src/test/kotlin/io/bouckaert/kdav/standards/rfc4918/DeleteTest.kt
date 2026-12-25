package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.MultiStatus
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * DELETE (RFC 4918 [section 9.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6)), and what happens when part
 * of a collection cannot be deleted.
 *
 * Locks that prevent a DELETE are in [WriteLockTest], and those that end with it in [UnlockTest].
 */
class DeleteTest {
    /**
     * [Section 9.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6):
     *
     * > after a successful DELETE operation (and in the absence of other actions), a subsequent GET/HEAD/PROPFIND
     * > request to the target Request-URI MUST return 404 (Not Found).
     *
     * All three methods that the RFC names are tried after the DELETE. A server that kept something about the file in
     * memory could answer one of them differently.
     */
    @Test
    fun `9_6 DELETE removes the mapping`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(HttpStatusCode.NoContent, send("DELETE", "/a").status)
        for (method in listOf("GET", "HEAD", "PROPFIND")) {
            assertEquals(HttpStatusCode.NotFound, send(method, "/a").status, method)
        }
    }

    /**
     * [RFC 9110 section 15.5.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.5):
     *
     * > The 404 (Not Found) status code indicates that the origin server did not find a current representation for the
     * > target resource or is not willing to disclose that one exists.
     *
     * The end result would be the same, but the client should know that there was nothing to delete: it may have the
     * wrong URL.
     */
    @Test
    fun `9_6 DELETE of an unmapped URL fails with 404`() = webDavTest {
        assertEquals(HttpStatusCode.NotFound, send("DELETE", "/a").status)
    }

    /**
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > DELETE instructs that the collection specified in the Request-URI and all resources identified by its internal
     * > member URLs are to be deleted.
     *
     * The collection has another one in it, which has a file. Each of the three URLs must give 404 after one request.
     */
    @Test
    fun `9_6_1 DELETE of a collection removes everything in it`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        assertEquals(HttpStatusCode.NoContent, send("DELETE", "/c/").status)
        for (path in listOf("/c/", "/c/d/", "/c/d/a")) {
            assertEquals(HttpStatusCode.NotFound, send("PROPFIND", path).status, path)
        }
    }

    /**
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > The DELETE method on a collection MUST act as if a "Depth: infinity" header was used on it. A client MUST NOT
     * > submit a Depth header with a DELETE on a collection with any value but infinity.
     *
     * The RFC says what clients must not do, and leaves the answer to the server. kdav refuses a depth of 0 or 1 with
     * 400 and deletes nothing. A client that sends one may believe that the members will stay, and deleting them anyway
     * could not be undone. The header with the only valid value has to work.
     */
    @Test
    fun `9_6_1 DELETE of a collection accepts only Depth infinity`() = webDavTest {
        send("MKCOL", "/c")
        for (depth in listOf("0", "1")) {
            assertEquals(HttpStatusCode.BadRequest, send("DELETE", "/c/") { headers["Depth"] = depth }.status)
        }
        assertEquals(HttpStatusCode.NoContent, send("DELETE", "/c/") { headers["Depth"] = "infinity" }.status)
    }

    /**
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > If any resource identified by a member URL cannot be deleted, then all of the member's ancestors MUST NOT be
     * > deleted, so as to maintain URL namespace consistency.
     *
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > Multi-Status is used here to indicate which internal resources could NOT be deleted, including an error code
     *
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > 424 (Failed Dependency) status codes SHOULD NOT be in the 207 (Multi-Status) response for DELETE. ...
     * > Additionally, 204 (No Content) errors SHOULD NOT be returned in the 207 (Multi-Status).
     *
     * The directory `/c/d` is read-only, so Linux does not let `/c/d/stuck` be removed from it. The answer must have
     * that one file, with the reason. It must not have `/c/d/` and `/c/`, which only stay because of it, nor `/c/free`,
     * which is gone as requested.
     */
    @Test
    fun `9_6_1 a member that cannot be deleted is reported and keeps its ancestors`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/free", "x")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/stuck", "x")
        directory.resolve("c/d").toFile().setWritable(false)

        val response = send("DELETE", "/c/")
        assertEquals(HttpStatusCode.MultiStatus, response.status)
        val result = MultiStatus(parseXml(response.bodyAsText().toByteArray()))
        // Only the cause: no 424 for the ancestors and no 204 for what was deleted.
        assertEquals(listOf("/c/d/stuck"), result.hrefs)
        assertEquals("HTTP/1.1 403 Forbidden", result.status("/c/d/stuck"))
        assertEquals("x", send("GET", "/c/d/stuck").bodyAsText())
        assertEquals(HttpStatusCode.NotFound, send("GET", "/c/free").status)
    }
}
