package io.bouckaert.kdav.fuse.standards.rfc9110

import io.bouckaert.kdav.fuse.Options
import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.ResourceUrls
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.withHttpsServer
import java.io.IOException
import java.net.URI
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** That the client speaks with the right server, and tells nobody else about the login (RFC 9110 section 4). */
class HttpsTest {
    private fun find(port: Int): Attributes {
        val login = Login("alice", "secret", isSecure = true)
        return WebDavClient(URI("https://localhost:$port"), login).use { it.find("/") }
    }

    /**
     * [Section 4.2.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-4.2.4):
     *
     * > A sender MUST NOT generate the userinfo subcomponent (and its "@" delimiter) when an "http" or "https" URI
     * > reference is generated within a message as a target URI or field value.
     *
     * The URL from the command line is the start of all others, also of those in headers. If it could have a name and a
     * password in it, they would be there too, and in the list of processes that everybody on this computer can see.
     */
    @Test
    fun `4_2_4 there is no login in a URL`() {
        for (login in listOf("alice:secret@", "alice@", "@")) {
            val arguments = listOf("https://${login}example.com/", "/mnt")
            assertFailsWith<IllegalArgumentException>(login) { Options.parse(arguments) }
        }
    }

    /**
     * [Section 4.2.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-4.2.4):
     *
     * > Before making use of an "http" or "https" URI reference received from an untrusted source, a recipient SHOULD
     * > parse for userinfo and treat its presence as an error; it is likely being used to obscure the authority for the
     * > sake of phishing attacks.
     *
     * The server only sends URLs of links. One like this must never be taken for one of ours, although its first part
     * looks like that. So the link leads nowhere.
     */
    @Test
    fun `4_2_4 a URL with a login in it is not one of ours`() {
        val urls = ResourceUrls(URI("https://example.com/dav"))
        for (href in listOf("https://example.com@evil.example/dav/a", "https://alice@example.com/dav/a")) {
            assertEquals(href, urls.linkTarget("/link", href))
        }
    }

    /**
     * [Section 4.3.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-4.3.4):
     *
     * > To establish a secured connection to dereference a URI, a client MUST verify that the service's identity is an
     * > acceptable match for the URI's origin server. ... This process requires that a client be configured with a set
     * > of trust anchors.
     *
     * A server with the right certificate works. One with a certificate that nobody has signed, or that is for another
     * host, must not get a single request, because the first one could already have a login in it.
     */
    @Test
    fun `4_3_4 the certificate has to be trusted and for this host`() {
        withHttpsServer { assertTrue(find(it.port).isFolder) }
        withHttpsServer(isTrusted = false) {
            assertFailsWith<IOException> { find(it.port) }
            assertEquals(emptyList(), it.requests)
        }
        withHttpsServer(name = "example.com") {
            assertFailsWith<IOException> { find(it.port) }
            assertEquals(emptyList(), it.requests)
        }
    }

    /**
     * [Section 4.3.4](https://www.rfc-editor.org/rfc/rfc9110.html#section-4.3.4):
     *
     * > A reference identity of type CN-ID MUST NOT be used by clients.
     *
     * This certificate has the name of the host only in the old field, the common name.
     */
    @Ignore(
        "Java still looks at the common name if a certificate has no other name of a host, and has no option for " +
            "that. To change it, kdav-fuse would need its own check of certificates, where a mistake would do far " +
            "more harm. Somebody still has to trust the certificate, and public authorities have not signed any " +
            "without the new field for years, so this only concerns those that people make themselves.",
    )
    @Test
    fun `4_3_4 the common name does not count`() = withHttpsServer(name = null) {
        assertFailsWith<IOException> { find(it.port) }
    }
}
