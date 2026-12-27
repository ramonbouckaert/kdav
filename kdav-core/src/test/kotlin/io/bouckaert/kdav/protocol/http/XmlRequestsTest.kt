package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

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

    /**
     * The check for an external entity runs over the whole body once the parser has rejected it. A body that is most
     * of a DOCTYPE declaration, over and over, is the worst case for it, so it must still be refused without taking
     * time that grows with the square of the length.
     */
    @Test
    fun `a body that is almost all unfinished declarations is refused quickly`() = webDavTest {
        val body = "<!DOCTYPE ".repeat((MAX_XML_BODY / 10).toInt())
        lateinit var status: HttpStatusCode
        val time = measureTime { status = send("PROPFIND", "/", body).status }
        assertEquals(HttpStatusCode.BadRequest, status)
        assertTrue(time.inWholeSeconds < 10, "took $time")
    }
}
