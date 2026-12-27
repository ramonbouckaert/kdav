package io.bouckaert.kdav.standards.rfc3986

import io.bouckaert.kdav.webDavTest
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the characters in a URL mean (RFC 3986), which decides the name of every file. How a relative URL is put
 * together with another is tested with the redirect references of RFC 4437, because only those have relative ones.
 */
class UrlTest {
    /**
     * [Section 2.1](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.1):
     *
     * > If two URIs differ only in the case of hexadecimal digits used in percent-encoded octets, they are equivalent.
     * > For consistency, URI producers and normalizers should use uppercase hexadecimal digits for all
     * > percent-encodings.
     *
     * [Section 6.2.2.2](https://www.rfc-editor.org/rfc/rfc3986.html#section-6.2.2.2):
     *
     * > some URI producers percent-encode octets that do not require percent-encoding, resulting in URIs that are
     * > equivalent to their non-encoded counterparts.
     *
     * The file has an `ü`, and characters that never need encoding. It must be found under each of the URLs, and there
     * must be only one. In answers, its URL is always in the first form.
     */
    @Test
    fun `2_1 and 6_2_2_2 a file has one name however its URL is encoded`() = webDavTest {
        val urls = listOf("/a-z_0.9~%C3%BC", "/a-z_0.9~%c3%bc", "/%61%2dz%5F0%2e9%7E%C3%bC")
        for (url in urls) {
            send("PUT", url, url)
            for (other in urls) assertEquals(url, text(other), other)
        }
        assertEquals(listOf("a-z_0.9~ü"), directory.listDirectoryEntries().map { it.name })
        assertEquals(listOf("/", urls.first()), propfind("/", "1").hrefs)
    }

    /**
     * [Section 2.4](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.4):
     *
     * > the components and subcomponents significant to the scheme-specific dereferencing process (if any) must be
     * > parsed and separated before the percent-encoded octets within those components can be safely decoded, as
     * > otherwise the data may be mistaken for component delimiters.
     *
     * So `%2F` is not the `/` between two names. As no file can have a `/` in its name, the only right answer is an
     * error. A `?` and a `#` can be in a name, and must not begin a query or a fragment if they are encoded.
     */
    @Test
    fun `2_4 a URL is divided before it is decoded`() = webDavTest {
        send("MKCOL", "/c")
        for (url in listOf("/c%2Fa", "/c%2fa", "/c/..%2Fa")) assertEquals(400, status("PUT", url, body = "x"), url)
        assertEquals(emptyList(), directory.resolve("c").listDirectoryEntries())
        send("PUT", "/c/a%3Fb%23d?query", "x")
        assertEquals(listOf("a?b#d"), directory.resolve("c").listDirectoryEntries().map { it.name })
    }

    /**
     * [Section 2.4](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.4):
     *
     * > Implementations must not percent-encode or decode the same string more than once, as decoding an already
     * > decoded string might lead to misinterpreting a percent data octet as the beginning of a percent-encoding
     *
     * The first file is really called `%41`, which is not `A`. The URL that PROPFIND returns for it must lead back to
     * it. The second name would be another way to write `..` for a server that decodes twice.
     */
    @Test
    fun `2_4 a URL is decoded only once`() = webDavTest {
        send("PUT", "/%2541", "x")
        send("PUT", "/%252e%252e", "y")
        assertEquals(setOf("%41", "%2e%2e"), directory.listDirectoryEntries().map { it.name }.toSet())
        assertEquals(setOf("/", "/%2541", "/%252e%252e"), propfind("/", "1").hrefs.toSet())
        assertEquals(404, status("GET", "/A"))
    }

    /**
     * [Section 2.5](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.5):
     *
     * > the data should first be encoded as octets according to the UTF-8 character encoding \[STD63\]; then only those
     * > octets that do not correspond to characters in the unreserved set should be percent-encoded. For example, the
     * > character A would be represented as "A", the character LATIN CAPITAL LETTER A WITH GRAVE would be represented
     * > as "%C3%80", and the character KATAKANA LETTER A would be represented as "%E3%82%A2".
     *
     * These are the three names from the RFC, and one with a character that takes four bytes. The files must have them,
     * and PROPFIND must return just these URLs.
     */
    @Test
    fun `2_5 names are encoded in UTF-8`() = webDavTest {
        val names = mapOf("/A" to "A", "/%C3%80" to "À", "/%E3%82%A2" to "ア", "/%F0%9F%93%81" to "\uD83D\uDCC1")
        for ((url, name) in names) {
            send("PUT", url, url)
            assertEquals(url, directory.resolve(name).readText())
        }
        assertEquals(names.keys + "/", propfind("/", "1").hrefs.toSet())
    }

    /**
     * [Section 2.5](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.5), as above:
     *
     * > the data should first be encoded as octets according to the UTF-8 character encoding \[STD63\]
     *
     * The first two are `é` and `è` in an old encoding, as from a client that has not been set up well. Many programs
     * put the same replacement character for each byte that is not UTF-8. With those, both URLs would be the same file,
     * and the second upload would destroy the first. The others are half of a character, a character that UTF-8 leaves
     * out, and a longer way to write `..`, which has been used to get out of a folder.
     *
     * None of these may create anything, whether they are in the first line, in the `Destination`, or in the body of a
     * BIND. But a file may have the replacement character itself in its name.
     */
    @Test
    fun `2_5 what is not UTF-8 is refused`() = webDavTest {
        for (name in listOf("%E9", "%E8", "%C3", "%ED%A0%80", "%C0%AE%C0%AE", "a%FFb")) {
            assertEquals(400, status("PUT", "/$name", body = name), name)
            assertEquals(400, status("MKCOL", "/$name/b"), name)
            assertEquals(400, status("COPY", "/", "Destination" to "/$name"), name)
            assertEquals(403, changeBinding("BIND", "/", name, "/").status.value, name)
        }
        assertEquals(emptyList(), directory.listDirectoryEntries())
        for (url in listOf("/%EF%BF%BD", "/%ef%bf%bd")) send("PUT", url, url)
        assertEquals("/%ef%bf%bd", directory.listDirectoryEntries().single().readText())
        assertEquals(listOf("\uFFFD"), directory.listDirectoryEntries().map { it.name })
    }

    /**
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc3986.html#section-3.3):
     *
     * > Aside from dot-segments in hierarchical paths, a path segment is considered opaque by the generic syntax. URI
     * > producing applications often use the reserved characters allowed in a segment to delimit scheme-specific or
     * > dereference-handler-specific subcomponents.
     *
     * Some servers cut off what follows a `;`, or take a `+` for a space. In kdav these characters are just part of the
     * name, encoded or not. The names are the examples of the RFC, and one with the others that a segment can have.
     */
    @Test
    fun `3_3 all characters of a segment belong to the name`() = webDavTest {
        val names = listOf("name;v=1.1", "name,1.1", "a:b@c!$&'()*+,;=")
        for (name in names) {
            val encoded = name.map { if (it in 'a'..'z' || it in "1.") "$it" else "%%%02X".format(it.code) }
            send("PUT", "/$name", name)
            assertEquals(name, text("/${encoded.joinToString("")}"), name)
        }
        assertEquals(names.toSet(), directory.listDirectoryEntries().map { it.name }.toSet())
        assertEquals(404, status("GET", "/name"))
    }

    /**
     * [Section 6.2.2.3](https://www.rfc-editor.org/rfc/rfc3986.html#section-6.2.2.3):
     *
     * > The complete path segments "." and ".." are intended only for use within relative references (Section 4.1) and
     * > are removed as part of the reference resolution process (Section 5.2). However, some deployed implementations
     * > incorrectly assume that reference resolution is not necessary when the reference is already a URI and thus fail
     * > to remove dot-segments when they occur in non-relative paths.
     *
     * Clients have to do this before they send a URL. kdav refuses what is left of them. It never follows them, which
     * could lead out of the folder that it serves, and there cannot be a file with such a name either.
     */
    @Test
    fun `6_2_2_3 dots lead nowhere`() = webDavTest(root = { it.resolve("root").toFile().apply { mkdir() }.toPath() }) {
        send("MKCOL", "/c")
        for (dots in listOf("..", "%2e%2E", ".%2e", ".", "%2E")) {
            assertEquals(400, status("PUT", "/c/$dots/x", body = "x"), dots)
            assertEquals(400, status("GET", "/c/$dots/$dots"), dots)
            assertEquals(400, status("COPY", "/c", "Destination" to "/c/$dots/x"), dots)
        }
        assertEquals(listOf("root"), directory.listDirectoryEntries().map { it.name })
        assertEquals(listOf("/", "/c/"), propfind("/", "infinity").hrefs)
    }

    /**
     * [Section 6.2.2.1](https://www.rfc-editor.org/rfc/rfc3986.html#section-6.2.2.1):
     *
     * > the scheme and host are case-insensitive and therefore should be normalized to lowercase. For example, the URI
     * > <HTTP://www.EXAMPLE.com/> is equivalent to <http://www.example.com/>. The other generic syntax components are
     * > assumed to be case-sensitive
     *
     * [Section 6.2.3](https://www.rfc-editor.org/rfc/rfc3986.html#section-6.2.3):
     *
     * > In general, a URI that uses the generic syntax for authority with an empty path should be normalized to a path
     * > of "/". Likewise, an explicit ":port", for which the port is empty or the default for the scheme, is equivalent
     * > to one where the port and its ":" delimiter are elided
     *
     * The server has to recognize itself in the `Destination`, or it would refuse the COPY because it is for another
     * one. The name of the file is not the same in capitals.
     */
    @Test
    fun `6_2_2_1 and 6_2_3 the server knows its own URL in every form`() = webDavTest {
        send("PUT", "/a", "x")
        for (server in listOf("http://localhost", "HTTP://LocalHost", "http://localhost:80", "http://localhost:")) {
            assertEquals(201, status("COPY", "/a", "Destination" to "$server/B"), server)
            assertEquals(404, status("GET", "/b"), server)
            assertEquals(204, status("DELETE", "/B"), server)
        }
        assertEquals(502, status("COPY", "/a", "Destination" to "http://localhost:81/B"))
    }
}
