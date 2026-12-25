package io.bouckaert.kdav.standards.rfc6578

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.syncToken
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The property `sync-token` (RFC 6578 [section 4](https://www.rfc-editor.org/rfc/rfc6578.html#section-4)), and its use
 * in an `If` header ([section 5](https://www.rfc-editor.org/rfc/rfc6578.html#section-5)).
 */
class SyncTokenTest {
    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc6578.html#section-4):
     *
     * > It contains the value of the synchronization token as it would be returned by a DAV:sync-collection report on
     * > that resource at the same point in time.
     *
     * A client can list the collection with PROPFIND, get the token at the same time, and start with that. So the token
     * from the property must work in a report, and must be another one after a change.
     */
    @Test
    fun `4 the property has the token that a report would return`() = webDavTest {
        send("MKCOL", "/c")
        val token = syncToken("/c/")
        assertEquals(token, sync("/c/").token)
        send("PUT", "/c/a", "x")
        assertEquals(listOf("/c/a"), sync("/c/", assertNotNull(token)).changed)
        assertNotEquals(token, syncToken("/c/"))
        assertEquals(syncToken("/c/"), sync("/c/", token).token)
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc6578.html#section-4):
     *
     * > The DAV:sync-token property MUST be defined on all resources that support the DAV:sync-collection report.
     */
    @Test
    fun `4 the property is defined where the report is supported`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/a", "x")
        assertNotNull(syncToken("/"))
        assertNotNull(syncToken("/c/"))
        assertNull(syncToken("/a"))
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc6578.html#section-4):
     *
     * > MUST be protected because this value is created and controlled by the server.
     */
    @Test
    fun `4 the property is protected`() = webDavTest {
        val body = "<propertyupdate xmlns='DAV:'><set><prop><sync-token>x</sync-token></prop></set></propertyupdate>"
        assertEquals(davName("cannot-modify-protected-property"), proppatch("/", body).condition("/", 403))
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc6578.html#section-4):
     *
     * > This property value is dependent on the final state of the destination resource, not the value of the property
     * > on the source resource.
     *
     * Both the copy and the moved collection must have a token of their own, and it must work there.
     */
    @Test
    fun `4 COPY and MOVE do not take the value along`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val token = syncToken("/c/")
        assertEquals(201, transfer("COPY", "/c/", "/copy/").status.value)
        assertNotEquals(token, syncToken("/copy/"))
        assertEquals(201, transfer("MOVE", "/c/", "/moved/").status.value)
        assertNotEquals(token, syncToken("/moved/"))
        assertEquals(listOf("/moved/a"), sync("/moved/").changed)
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc6578.html#section-4):
     *
     * > It SHOULD NOT be returned by a PROPFIND DAV:allprop request
     *
     * kdav may have to make a snapshot to answer. That would be a waste if the client just asks for everything.
     */
    @Test
    fun `4 allprop leaves the property out`() = webDavTest {
        assertFalse(davName("sync-token") in propfind("/").properties("/"))
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc6578.html#section-5):
     *
     * > By using this, clients can ensure requests only complete when there have been no changes to the content of a
     * > collection, by virtue of an unchanged DAV:sync-token value. Servers MUST support use of DAV:sync-token values
     * > in If request headers.
     *
     * This is the example of [section 5.1](https://www.rfc-editor.org/rfc/rfc6578.html#section-5.1). The header names
     * the collection, although the request is for a file in it. The first PUT works and is itself a change, so the
     * second one with the same token gets 412 and must not change the file. With the new token it works.
     */
    @Test
    fun `5_1 PUT only if nothing in the collection has changed`() = webDavTest {
        send("MKCOL", "/c")
        val token = sync("/c/").token
        assertEquals(201, status("PUT", "/c/new", "If" to "</c/> (<$token>)", body = "x"))
        assertEquals(412, status("PUT", "/c/new", "If" to "</c/> (<$token>)", body = "y"))
        assertEquals("x", text("/c/new"))
        assertEquals(204, status("PUT", "/c/new", "If" to "</c/> (<${sync("/c/", token).token}>)", body = "z"))
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc6578.html#section-5):
     *
     * > clients can ensure requests only complete when there have been no changes to the content of a collection
     *
     * This is the example of [section 5.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-5.2): something else was
     * added to the collection in the meantime, so the answer is 412. Here the new token comes from the property and not
     * from a report.
     */
    @Test
    fun `5_2 MKCOL only if nothing in the collection has changed`() = webDavTest {
        send("MKCOL", "/c")
        val token = sync("/c/").token
        send("PUT", "/c/a", "x")
        assertEquals(412, status("MKCOL", "/c/child/", "If" to "</c/> (<$token>)"))
        assertEquals(201, status("MKCOL", "/c/child/", "If" to "</c/> (<${syncToken("/c/")}>)"))
    }

    /**
     * [RFC 4918 section 10.4.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.2):
     *
     * > Untagged lists apply to the resource identified by the Request-URI, while tagged lists apply to the resource
     * > identified by the preceding Resource-Tag.
     *
     * Without a URL before it, a token in the header is for the resource of the request. So the token of `/c/` is true
     * for `/c/`, but false for the collection above it and for a file. `Not` turns this around. For a resource that
     * does not exist, no token is true.
     */
    @Test
    fun `5 a token in an If header is for the resource that the header says`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/a", "x")
        val token = sync("/c/").token
        assertEquals(207, status("PROPFIND", "/c/", "Depth" to "0", "If" to "(<$token>)"))
        assertEquals(412, status("PROPFIND", "/", "Depth" to "0", "If" to "(<$token>)"))
        assertEquals(412, status("GET", "/a", "If" to "(<$token>)"))
        assertEquals(200, status("GET", "/a", "If" to "(Not <$token>)"))
        assertEquals(412, status("GET", "/a", "If" to "</c/> (Not <$token>)"))
        assertEquals(412, status("GET", "/a", "If" to "</missing/> (<$token>)"))
    }
}
