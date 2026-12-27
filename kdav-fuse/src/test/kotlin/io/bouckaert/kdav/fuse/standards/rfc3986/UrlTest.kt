package io.bouckaert.kdav.fuse.standards.rfc3986

import io.bouckaert.kdav.fuse.Options
import io.bouckaert.kdav.fuse.client.ResourceUrls
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** URLs (RFC 3986): how names of files become a part of one, and which ones mean the same. */
class UrlTest {
    private val urls = ResourceUrls(URI("http://example.com/dav"))

    /** The part of the URL that is made for a file with this [name]. */
    private fun encoded(name: String): String = urls.of("/$name").toString().removePrefix("http://example.com/dav/")

    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.1):
     *
     * > For consistency, URI producers and normalizers should use uppercase hexadecimal digits for all
     * > percent-encodings.
     *
     * > If two URIs differ only in the case of hexadecimal digits used in percent-encoded octets, they are equivalent.
     *
     * So the client sends only upper case, and understands both.
     */
    @Test
    fun `2_1 escapes are in upper case`() {
        assertEquals("%3F%5B%C3%BC%EF%BF%BD", encoded("?[\u00FC\uFFFD"))
        assertEquals("\u00FC", urls.nameIn("/", "/dav/%C3%BC"))
        assertEquals("\u00FC", urls.nameIn("/", "/dav/%c3%bc"))
    }

    /**
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.2):
     *
     * > If data for a URI component would conflict with a reserved character's purpose as a delimiter, then the
     * > conflicting data must be percent-encoded before the URI is formed.
     *
     * A file can have any of these in its name. Without the escapes, a `?` would end the path, for example. The slash
     * is the only one that stays, because no name can have it.
     */
    @Test
    fun `2_2 delimiters in names are escaped`() {
        val reserved = ":?#[]@!$&'()*+,;="
        assertEquals(reserved.map { "%%%02X".format(it.code) }.joinToString(""), encoded(reserved))
        assertEquals("a/b", encoded("a/b"))
        assertEquals(reserved, urls.nameIn("/", urls.of("/$reserved").toString()))
    }

    /**
     * [Section 2.3](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.3):
     *
     * > For consistency, percent-encoded octets in the ranges of ALPHA (%41-%5A and %61-%7A), DIGIT (%30-%39), hyphen
     * > (%2D), period (%2E), underscore (%5F), or tilde (%7E) should not be created by URI producers and, when found in
     * > a URI, should be decoded to their corresponding unreserved characters by URI normalizers.
     */
    @Test
    fun `2_3 ordinary characters are never escaped`() {
        val unreserved = (('A'..'Z') + ('a'..'z') + ('0'..'9') + "-._~".toList()).joinToString("")
        assertEquals(unreserved, encoded(unreserved))
        val escaped = unreserved.map { "%%%02X".format(it.code) }.joinToString("")
        assertEquals(unreserved, urls.nameIn("/", "/dav/$escaped"))
    }

    /**
     * [Section 2.4](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.4):
     *
     * > Implementations must not percent-encode or decode the same string more than once, as decoding an already
     * > decoded string might lead to misinterpreting a percent data octet as the beginning of a percent-encoding, or
     * > vice versa in the case of percent-encoding an already percent-encoded string.
     *
     * Files can really have such names, for example after a download. `%2F` must not become a slash in the end.
     */
    @Test
    fun `2_4 names that look escaped stay what they are`() {
        for ((name, url) in listOf("a%20b" to "a%2520b", "%2F" to "%252F", "%25" to "%2525", "100%" to "100%25")) {
            assertEquals(url, encoded(name))
            assertEquals(name, urls.nameIn("/", "/dav/$url"))
        }
    }

    /**
     * [Section 2.4](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.4):
     *
     * > When a URI is dereferenced, the components and subcomponents significant to the scheme-specific dereferencing
     * > process (if any) must be parsed and separated before the percent-encoded octets within those components can be
     * > safely decoded, as otherwise the data may be mistaken for component delimiters.
     *
     * This is one name with a slash in it, and not a file in another folder. Linux cannot have such a name, so the file
     * must not be shown at all.
     */
    @Test
    fun `2_4 a path is split before it is decoded`() {
        assertNull(urls.nameIn("/", "/dav/a%2Fb"))
        assertNull(urls.nameIn("/a", "/dav/a%2Fb"))
        assertNull(urls.nameIn("/a", "/dav/a/..%2Fb"))
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc3986.html#section-3.1):
     *
     * > An implementation should accept uppercase letters as equivalent to lowercase in scheme names (e.g., allow
     * > "HTTP" as well as "http") for the sake of robustness but should only produce lowercase scheme names for
     * > consistency.
     *
     * More than the look depends on this: only with `https` may the password be sent as it is.
     */
    @Test
    fun `3_1 a scheme can be in upper case`() {
        for ((typed, url) in listOf("HTTPS://example.com/A" to "https://example.com/A", "Http://b" to "http://b")) {
            assertEquals(url, Options.parse(listOf(typed, "/mnt")).url.toString())
        }
    }

    /**
     * [Section 4.2](https://www.rfc-editor.org/rfc/rfc3986.html#section-4.2):
     *
     * > A path segment that contains a colon character (e.g., "this:that") cannot be used as the first segment of a
     * > relative-path reference, as it would be mistaken for a scheme name.
     *
     * A link can lead to a file with such a name. The client escapes the colon, so that nobody can mistake it.
     */
    @Test
    fun `4_2 a link to a name with a colon has no scheme`() {
        val reference = urls.linkReference("this:that")!!
        assertFalse(':' in reference)
        assertNull(URI(reference).scheme)
        assertEquals("this:that", urls.linkTarget("/link", reference))
    }

    /**
     * [Section 4.2](https://www.rfc-editor.org/rfc/rfc3986.html#section-4.2):
     *
     * > A relative reference that begins with two slash characters is termed a network-path reference; such references
     * > are rarely used. A relative reference that begins with a single slash character is termed an absolute-path
     * > reference.
     *
     * What comes after two slashes is a server and not a folder. If it is ours, the link leads to one of our files. If
     * not, it must stay what it is, and not become a path on this computer.
     */
    @Test
    fun `4_2 two slashes are the start of a server`() {
        assertEquals("a", urls.linkTarget("/link", "//example.com/dav/a"))
        assertEquals("//example.org/dav/a", urls.linkTarget("/link", "//example.org/dav/a"))
        assertEquals("//dav/a", ResourceUrls(URI("http://example.com")).linkTarget("/link", "//dav/a"))
        assertEquals("a", urls.linkTarget("/link", "/dav/a"))
    }

    /**
     * [Section 6.2.2.1](https://www.rfc-editor.org/rfc/rfc3986.html#section-6.2.2.1) and [section
     * 6.2.2.2](https://www.rfc-editor.org/rfc/rfc3986.html#section-6.2.2.2):
     *
     * > When a URI uses components of the generic syntax, the component syntax equivalence rules always apply; namely,
     * > that the scheme and host are case-insensitive and therefore should be normalized to lowercase.
     *
     * > These URIs should be normalized by decoding any percent-encoded octet that corresponds to an unreserved
     * > character, as described in Section 2.3.
     *
     * The user has typed the address of the server in another way than the server writes it. A link still leads to the
     * same file. In the path, upper and lower case are different.
     */
    @Test
    fun `6_2_2 a server can be written in several ways`() {
        for (href in listOf("HTTP://Example.COM/dav/a", "http://example.com/%64av/a", "http://example.com/dav/%61")) {
            assertEquals("a", urls.linkTarget("/link", href))
        }
        assertEquals("http://example.com/DAV/a", urls.linkTarget("/link", "http://example.com/DAV/a"))
        assertEquals("a", ResourceUrls(URI("http://EXAMPLE.com/%64av")).linkTarget("/link", "http://example.com/dav/a"))
    }

    /**
     * [Section 6.2.3](https://www.rfc-editor.org/rfc/rfc3986.html#section-6.2.3):
     *
     * > Likewise, an explicit ":port", for which the port is empty or the default for the scheme, is equivalent to one
     * > where the port and its ":" delimiter are elided and thus should be removed by scheme-based normalization.
     *
     * Which one is the default depends on the scheme. Any other port is another server.
     */
    @Test
    fun `6_2_3 the usual port can be left out`() {
        val secure = ResourceUrls(URI("https://example.com:443/dav"))
        for (server in listOf("http://example.com:80", "http://example.com:", "//example.com:80")) {
            assertEquals("a", urls.linkTarget("/link", "$server/dav/a"), server)
        }
        for (server in listOf("https://example.com", "https://example.com:443", "//example.com")) {
            assertEquals("a", secure.linkTarget("/link", "$server/dav/a"), server)
        }
        for (server in listOf("http://example.com:443", "http://example.com:8080", "https://example.com:80")) {
            assertEquals("$server/dav/a", urls.linkTarget("/link", "$server/dav/a"))
            assertEquals("$server/dav/a", secure.linkTarget("/link", "$server/dav/a"))
        }
    }
}
