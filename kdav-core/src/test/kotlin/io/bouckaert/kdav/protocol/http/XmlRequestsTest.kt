package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** Bodies that could harm the server. */
class XmlRequestsTest {
    @Test
    fun `an oversized XML body gets 413`() = webDavTest {
        assertEquals(HttpStatusCode.PayloadTooLarge, send("PROPFIND", "/", " ".repeat(1024 * 1024 + 1)).status)
    }

    @Test
    fun `entity expansion is refused`() = webDavTest {
        val entities = """<!ENTITY a "aaaa"><!ENTITY b "&a;&a;">"""
        val body = "<!DOCTYPE p [$entities]><propfind xmlns='DAV:'><prop>&b;</prop></propfind>"
        assertEquals(HttpStatusCode.BadRequest, send("PROPFIND", "/", body).status)
    }
}
