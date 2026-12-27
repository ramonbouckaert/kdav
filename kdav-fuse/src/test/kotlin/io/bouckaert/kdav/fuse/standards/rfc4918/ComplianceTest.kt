package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.client.WebDavClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The `DAV` header, by which a server says what it can do (RFC 4918 section 10.1). */
class ComplianceTest {
    /**
     * [Section 10.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.1):
     *
     * > The value is a comma-separated list of all compliance class identifiers that the resource supports. Class
     * > identifiers may be Coded-URLs or tokens (as defined by \[RFC2616\]). Identifiers can appear in any order.
     *
     * Before it mounts anything, the client looks for the one that lets it change parts of files. That has to be found
     * wherever it is in the list, and also if there are several headers, which mean the same as one. A name that only
     * has the same start is another one.
     */
    @Test
    fun `10_1 the classes of the server can be in any order`() {
        for ((headers, isThere) in listOf(
            listOf("DAV: 1, 3, sabredav-partialupdate") to true,
            listOf("DAV: sabredav-partialupdate,<http://example.com/a>,1") to true,
            listOf("DAV: 1", "dav: 3 , sabredav-partialupdate , 2") to true,
            listOf("DAV: 1, sabredav-partialupdate-2, <sabredav-partialupdate>") to false,
            listOf<String>() to false,
        )) {
            FakeServer.always(FakeServer.empty(200, *headers.toTypedArray())).use {
                assertEquals(isThere, WebDavClient(it.url).canChangeParts(), "$headers")
            }
        }
    }

    /**
     * [Section 10.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.1):
     *
     * > As a request header, this header allows the client to advertise compliance with named features when the server
     * > needs that information. Clients SHOULD NOT send this header unless a standards track specification requires it.
     *
     * No RFC that the client uses does.
     */
    @Test
    fun `10_1 the client does not send the header itself`() = FakeServer.agreeing().use {
        val client = WebDavClient(it.url)
        client.canChangeParts()
        client.find("/a")
        client.delete("/a")
        for (request in it.requests) assertNull(request["DAV"], "$request")
    }
}
