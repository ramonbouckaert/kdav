package io.bouckaert.kdav.protocol.url

import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
