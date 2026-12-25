package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * MKCOL, which creates a collection (RFC 4918 [section 9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3)).
 *
 * RFC 5689 lets a client set properties in the same request. That is tested in `standards/rfc5689`.
 */
class MkcolTest {
    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3):
     *
     * > During MKCOL processing, a server MUST make the Request-URI an internal member of its parent collection, unless
     * > the Request-URI is "/".
     *
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3):
     *
     * > When MKCOL is invoked without a request body, the newly created collection SHOULD have no members.
     *
     * [Section 9.3.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3.1):
     *
     * > 201 (Created) - The collection was created.
     *
     * A PROPFIND with `Depth: infinity` must find only the new collection itself, so it is empty. One of the parent
     * with `Depth: 1` must list it, so clients that show the parent will see it.
     */
    @Test
    fun `9_3 MKCOL creates an empty collection in its parent`() = webDavTest {
        assertEquals(HttpStatusCode.Created, send("MKCOL", "/c/").status)
        assertEquals(listOf("/c/"), propfind("/c/", "infinity").hrefs)
        assertContains(propfind("/", "1").hrefs, "/c/")
    }

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3):
     *
     * > If the Request-URI is already mapped to a resource, then the MKCOL MUST fail.
     *
     * [Section 9.3.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3.1):
     *
     * > 405 (Method Not Allowed) - MKCOL can only be executed on an unmapped URL.
     *
     * It makes no difference what is there: the root, a collection with or without the slash at the end, or a file.
     * Many clients, like PhotoSync, rely on this status. They send MKCOL without asking first whether the folder
     * exists, and take 405 to mean that it does.
     */
    @Test
    fun `9_3_1 MKCOL on a mapped URL fails with 405`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/a", "x")
        for (path in listOf("/", "/c", "/c/", "/a")) {
            assertEquals(HttpStatusCode.MethodNotAllowed, send("MKCOL", path).status, path)
        }
    }

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3):
     *
     * > When the MKCOL operation creates a new collection resource, all ancestors MUST already exist, or the method
     * > MUST fail with a 409 (Conflict) status code.
     *
     * [Section 9.3.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3.1):
     *
     * > The server MUST NOT create those intermediate collections automatically.
     *
     * Neither `/a/` nor `/a/b/` exists. The request must fail, and `/a/` must still be missing after it. The 409 tells
     * a client that it has to create the collections one by one, starting at the top.
     */
    @Test
    fun `9_3_1 MKCOL without its ancestors fails with 409 and does not create them`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, send("MKCOL", "/a/b/").status)
        assertEquals(HttpStatusCode.NotFound, send("PROPFIND", "/a/").status)
    }

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3):
     *
     * > If the server receives a MKCOL request entity type it does not support or understand, it MUST respond with a
     * > 415 (Unsupported Media Type) status code.
     *
     * A body could ask for anything, so a server that ignored one it does not understand would claim to have done
     * something that it has not. The collection must not be created either. The only body that kdav understands is the
     * one from RFC 5689.
     */
    @Test
    fun `9_3 MKCOL with an unsupported body fails with 415`() = webDavTest {
        assertEquals(HttpStatusCode.UnsupportedMediaType, send("MKCOL", "/c", "what is this").status)
        assertEquals(HttpStatusCode.NotFound, send("PROPFIND", "/c").status)
    }
}
