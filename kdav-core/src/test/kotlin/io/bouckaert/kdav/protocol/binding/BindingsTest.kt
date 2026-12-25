package io.bouckaert.kdav.protocol.binding

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** kdav's own choices in bindings. RFC conformance is tested in `standards`. */
class BindingsTest {
    @Test
    fun `parent-set is not supported`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/a", body = "<propfind xmlns='DAV:'><prop><parent-set/></prop></propfind>")
        assertEquals(setOf(davName("parent-set")), result.properties("/a", 404).keys)
    }

    @Test
    fun `REBIND does not replace the collection that the source is in`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertEquals(HttpStatusCode.Forbidden, changeBinding("REBIND", "/", "c", "/c/a").status)
        assertEquals("x", text("/c/a"))
        // BIND can, because the file is not in only one place.
        assertEquals(HttpStatusCode.NoContent, changeBinding("BIND", "/", "c", "/c/a").status)
        assertEquals("x", text("/c"))
    }
}
