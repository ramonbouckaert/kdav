package io.bouckaert.kdav.fuse.client

import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourceUrlsTest {
    private val urls = ResourceUrls(URI("https://example.org/dav/my%20files/"))

    @Test
    fun `everything special in a name is escaped`() {
        assertEquals("https://example.org/dav/my%20files/", urls.of("/", isFolder = true).toString())
        assertEquals("https://example.org/dav/my%20files/a-._~Z9/b", urls.of("/a-._~Z9/b").toString())
        assertEquals("https://example.org/dav/my%20files/a/", urls.of("/a", isFolder = true).toString())
        assertEquals("/dav/my%20files/%25%3F%23%2B%3A%0A%C3%A9%F0%9F%98%80", urls.of("/%?#+:\né\uD83D\uDE00").rawPath)
        assertEquals("http://example.org:81/a", ResourceUrls(URI("http://example.org:81")).of("/a").toString())
    }

    @Test
    fun `a name comes from a whole URL or only its path`() {
        assertEquals("b c+", urls.nameIn("/a", "/dav/my%20files/a/b%20c+"))
        assertEquals("b", urls.nameIn("/a", "https://other.example/dav/my%20files/a/b/"))
        assertEquals("é", urls.nameIn("/", "/dav/my%20files/%c3%a9"))
        assertEquals("100%", urls.nameIn("/", "/dav/my%20files/100%"))
        assertNull(urls.nameIn("/a", "/dav/my%20files/a/"), "the folder itself")
        // The server can find a folder by another spelling of its name.
        assertEquals("b", urls.nameIn("/a", "/dav/my%20files/A/b"))
    }

    @Test
    fun `a folder is in its own list`() {
        for (href in listOf("/dav/my%20files/a/", "https://other.example/dav/my%20files/a", "/dav/my%20files/A/")) {
            assertTrue(urls.isAt("/a", href), href)
        }
        assertTrue(urls.isAt("/", "/dav/my%20files/"))
        assertFalse(urls.isAt("/a", "/dav/my%20files/a/b"))
        assertFalse(urls.isAt("/a", "/dav/my%20files/"))
    }

    @Test
    fun `a server cannot lead out of a folder`() {
        for (name in listOf("..", ".", "%2e%2e", "%2Fetc", "a%2Fb", "a%00b", "a".repeat(256), "%C3%A9".repeat(128))) {
            assertNull(urls.nameIn("/a", "/dav/my%20files/a/$name"), name)
        }
        assertNull(urls.nameIn("/a", "/dav/my%20files/a/b/c"))
        assertEquals("a".repeat(255), urls.nameIn("/", "/dav/my%20files/${"a".repeat(255)}"))
    }

    @Test
    fun `a link leads to the same place as on the server`() {
        assertEquals("../a b", urls.linkTarget("/x/y", "../a%20b"))
        assertEquals("../../a b/c", urls.linkTarget("/x/y/link", "/dav/my%20files/a%20b/c"))
        assertEquals("a", urls.linkTarget("/link", "https://example.org/dav/my%20files/a"))
        assertEquals("..", urls.linkTarget("/x/link", "/dav/my%20files/").removeSuffix("/"))
        assertEquals(".", urls.linkTarget("/link", "/dav/my%20files"))
    }

    @Test
    fun `a link to somewhere else stays what it is`() {
        val others = listOf("https://other.example/dav/my%20files/a", "https://example.org.evil/dav/my%20files/a")
        for (href in others + "/other/a") {
            assertEquals(href, urls.linkTarget("/link", href))
        }
    }

    @Test
    fun `only links to paths from there can be made`() {
        assertEquals("../a%20b%3A", urls.linkReference("../a b:"))
        assertNull(urls.linkReference("/etc/passwd"))
    }
}
