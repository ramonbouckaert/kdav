package io.bouckaert.kdav.client.firefox

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.DigestClient
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.client.clientTest
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * [Firefox](https://www.firefox.com/), for looking through folders without a WebDAV client.
 *
 * Recorded from Firefox 149 in December 2026. It knows nothing of WebDAV, and sends only GET. What the page for a
 * folder must contain is in `ListingTest`.
 */
class FirefoxTest {
    private val headers = arrayOf(
        "User-Agent: Mozilla/5.0 (X11; Linux x86_64; rv:149.0) Gecko/20100101 Firefox/149.0",
        "Accept: text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language: en-US,en;q=0.9",
        "Accept-Encoding: gzip, deflate, br, zstd",
        "Connection: keep-alive",
        "Upgrade-Insecure-Requests: 1",
        "Sec-Fetch-Dest: document",
        "Sec-Fetch-Mode: navigate",
        "Sec-Fetch-Site: none",
        "Priority: u=0, i",
    )

    /**
     * Somebody opens a folder that is sorted by name, logs in, and opens a file in it.
     *
     * Firefox shows the page only if its type is `text/html`. The names have a space, an accent and characters with a
     * meaning in URLs, so the link must have them all escaped.
     *
     * The server offers Digest with SHA-256 and with MD5, and Firefox takes SHA-256. What it signs includes the query
     * of the URL, which is how the page is told to sort by name. A server that compared only the path would never let
     * anybody in who sorts a folder.
     *
     * The recording is of two separate visits, one for each address, and both began with 401. That Firefox goes on with
     * the nonce from the first visit when somebody follows a link is a guess.
     */
    @Test
    fun `log in, and open a folder and a file`() = clientTest(
        *headers,
        authentication = Authentication(listOf(Account(User("alice"), PasswordHash.of("alice", "secret")))),
    ) {
        directory.resolve("c d").createDirectory().resolve("é #1?.txt").writeText("hello")
        val alice = DigestClient("alice", "secret")
        val folder = "/c%20d/?C=N&O=A"
        val challenge = alice.challenge(expect(401, "GET $folder").all("WWW-Authenticate"))

        val page = expect(200, "GET $folder", "Authorization: ${alice.authorization(challenge, "GET", folder)}")
        assertEquals("text/html; charset=UTF-8", page["Content-Type"])
        val file = "/c%20d/%C3%A9%20%231%3F.txt"
        assertContains(page.text, """<a href="$file" title="é #1?.txt">é #1?.txt</a>""")

        val authorization = alice.authorization(challenge, "GET", file, count = 2)
        assertEquals("hello", expect(200, "GET $file", "Authorization: $authorization").text)
    }
}
