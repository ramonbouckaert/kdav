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

class SyncTokenTest {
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

    @Test
    fun `4 the property is defined where the report is supported`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/a", "x")
        assertNotNull(syncToken("/"))
        assertNotNull(syncToken("/c/"))
        assertNull(syncToken("/a"))
    }

    @Test
    fun `4 the property is protected`() = webDavTest {
        val body = "<propertyupdate xmlns='DAV:'><set><prop><sync-token>x</sync-token></prop></set></propertyupdate>"
        assertEquals(davName("cannot-modify-protected-property"), proppatch("/", body).condition("/", 403))
    }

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

    @Test
    fun `4 allprop leaves the property out`() = webDavTest {
        assertFalse(davName("sync-token") in propfind("/").properties("/"))
    }

    @Test
    fun `5_1 PUT only if nothing in the collection has changed`() = webDavTest {
        send("MKCOL", "/c")
        val token = sync("/c/").token
        assertEquals(201, status("PUT", "/c/new", "If" to "</c/> (<$token>)", body = "x"))
        assertEquals(412, status("PUT", "/c/new", "If" to "</c/> (<$token>)", body = "y"))
        assertEquals("x", text("/c/new"))
        assertEquals(204, status("PUT", "/c/new", "If" to "</c/> (<${sync("/c/", token).token}>)", body = "z"))
    }

    @Test
    fun `5_2 MKCOL only if nothing in the collection has changed`() = webDavTest {
        send("MKCOL", "/c")
        val token = sync("/c/").token
        send("PUT", "/c/a", "x")
        assertEquals(412, status("MKCOL", "/c/child/", "If" to "</c/> (<$token>)"))
        assertEquals(201, status("MKCOL", "/c/child/", "If" to "</c/> (<${syncToken("/c/")}>)"))
    }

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
