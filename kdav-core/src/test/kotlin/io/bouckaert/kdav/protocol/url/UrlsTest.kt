package io.bouckaert.kdav.protocol.url

import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class UrlsTest {
    @Test
    fun `hrefs include the mount path`() = webDavTest("/dav/files") {
        send("PUT", "/dav/files/a", "x")
        assertEquals(listOf("/dav/files/", "/dav/files/a"), propfind("/dav/files", "1").hrefs)
    }

    @Test
    fun `lock roots include the mount path`() = webDavTest("/dav/files") {
        lockToken("/dav/files/a b")
        assertEquals("/dav/files/a%20b", activeLocks("/dav/files/a%20b").single().root)
    }

    @Test
    fun `only a Simple-ref is resolved`() {
        val urls = Urls("http", "localhost", "/dav")
        for (reference in listOf(
            "", "a", "mailto:a", "http:/dav/a", "//localhost/dav/a", "/dav/a#b", "/dav/é", "/dav/%zz",
            "/dav/a%2Fb", "/dav/%2E%2E/a",
        )) {
            assertFailsWith<DavException>(reference) { urls.resolve(reference) }
            assertNull(urls.resolveIfValid(reference), reference)
        }
        for (reference in listOf("/dav/a", "http://localhost/dav/a", "HTTPS://localhost/dav/a")) {
            assertEquals(listOf("a"), urls.resolve(reference)?.path?.segments, reference)
        }
        for (elsewhere in listOf(
            "/other/a", "http://example.com/dav/a", "ftp://localhost/dav/a", "file://localhost/dav/a",
        )) {
            assertNull(urls.resolve(elsewhere), elsewhere)
        }
    }
}
