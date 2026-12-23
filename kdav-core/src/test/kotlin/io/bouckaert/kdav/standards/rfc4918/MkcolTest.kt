package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class MkcolTest {
    @Test
    fun `9_3 MKCOL creates an empty collection in its parent`() = webDavTest {
        assertEquals(HttpStatusCode.Created, send("MKCOL", "/c/").status)
        assertEquals(listOf("/c/"), propfind("/c/", "infinity").hrefs)
        assertContains(propfind("/", "1").hrefs, "/c/")
    }

    @Test
    fun `9_3_1 MKCOL on a mapped URL fails with 405`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/a", "x")
        for (path in listOf("/", "/c", "/c/", "/a")) {
            assertEquals(HttpStatusCode.MethodNotAllowed, send("MKCOL", path).status, path)
        }
    }

    @Test
    fun `9_3_1 MKCOL without its ancestors fails with 409 and does not create them`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, send("MKCOL", "/a/b/").status)
        assertEquals(HttpStatusCode.NotFound, send("PROPFIND", "/a/").status)
    }

    @Test
    fun `9_3 MKCOL with an unsupported body fails with 415`() = webDavTest {
        assertEquals(HttpStatusCode.UnsupportedMediaType, send("MKCOL", "/c", "what is this").status)
        assertEquals(HttpStatusCode.NotFound, send("PROPFIND", "/c").status)
    }
}
