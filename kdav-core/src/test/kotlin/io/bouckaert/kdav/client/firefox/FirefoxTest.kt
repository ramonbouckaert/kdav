package io.bouckaert.kdav.client.firefox

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.DigestClient
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.client.clientTest
import kotlin.io.path.createDirectory
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * [Firefox](https://www.firefox.com/), for looking through folders without a WebDAV client.
 *
 * Recorded from Firefox 149 in December 2026. It knows nothing of WebDAV, but the page for a folder has a script that
 * does, `listing.js`. What the page must contain is in `ListingTest`.
 */
class FirefoxTest {
    private val browser = "User-Agent: Mozilla/5.0 (X11; Linux x86_64; rv:149.0) Gecko/20100101 Firefox/149.0"

    private val headers = arrayOf(
        browser,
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

    /** What it sends for the script on a page. */
    private val scriptHeaders = arrayOf(
        browser,
        "Accept: */*",
        "Accept-Language: en-US,en;q=0.9",
        "Accept-Encoding: gzip, deflate, br, zstd",
        "Connection: keep-alive",
        "Sec-Fetch-Dest: empty",
        "Sec-Fetch-Mode: cors",
        "Sec-Fetch-Site: same-origin",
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
        assertEquals("zstd", page["Content-Encoding"])
        val file = "/c%20d/%C3%A9%20%231%3F.txt"
        assertContains(page.text, """<a href="%C3%A9%20%231%3F.txt">é #1?.txt</a>""")

        val authorization = alice.authorization(challenge, "GET", file, count = 2)
        assertEquals("hello", expect(200, "GET $file", "Authorization: $authorization").text)
    }

    /**
     * Somebody drops files onto the page of a folder.
     *
     * Browsers send a whole file before they look at the answer. So the script first asks with HEAD whether there is
     * something with that name. If not, `If-None-Match` makes sure that a file that somebody else creates in the
     * meantime is not lost. If there is a file, the script asks its user, and then sends PUT without a condition.
     *
     * A folder cannot be replaced by a file. The script recognises one by the `Content-Location`, which ends with a
     * slash. The files must get the time that they have on the user's computer.
     */
    @Test
    fun `drop files on a folder`() = clientTest(*scriptHeaders) {
        directory.resolve("c d").createDirectory().resolve("folder").createDirectory()
        val page = arrayOf("Origin: $server", "Referer: $server/c%20d/?C=N&O=A")
        val file = "/c%20d/%C3%A9%20%231%3F.txt"
        expect(404, "HEAD $file", *page)
        expect(201, "PUT $file", "X-OC-Mtime: 1700000000", "If-None-Match: *", *page, body = "hello")
        val stored = directory.resolve("c d/é #1?.txt")
        assertEquals("hello", stored.readText())
        assertEquals(1_700_000_000, stored.getLastModifiedTime().toInstant().epochSecond)

        assertNull(expect(200, "HEAD $file", *page)["Content-Location"])
        expect(412, "PUT $file", "X-OC-Mtime: 1700000000", "If-None-Match: *", *page, body = "x")
        expect(204, "PUT $file", "X-OC-Mtime: 1650000000", *page, body = "new")
        assertEquals("new", stored.readText())

        assertEquals("/c%20d/folder/", expect(200, "HEAD /c%20d/folder", *page)["Content-Location"])
    }

    /**
     * Somebody uses the buttons of the page: for a new folder, to rename something, and to delete it.
     *
     * MKCOL is also what the script sends for a folder that was dropped. If that exists already, 405 says so, and the
     * script goes on with the files in it.
     *
     * `Destination` is only a path, without the server. RFC 4918 section 10.3 allows this, and it still works if a
     * proxy in front of kdav has another name. `Overwrite: F` makes sure that renaming never replaces anything.
     */
    @Test
    fun `create, rename and delete a folder`() = clientTest(*scriptHeaders) {
        val page = arrayOf("Origin: $server", "Referer: $server/")
        expect(201, "MKCOL /new%20%26%20%3Cb%3E/", *page)
        expect(405, "MKCOL /new%20%26%20%3Cb%3E/", *page)
        expect(201, "MKCOL /other/", *page)
        expect(412, "MOVE /other/", "Destination: /new%20%26%20%3Cb%3E/", "Overwrite: F", *page)
        expect(201, "MOVE /other/", "Destination: /d%C3%AFr/", "Overwrite: F", *page)
        directory.resolve("dïr/a").writeText("x")
        expect(204, "DELETE /d%C3%AFr/", *page)
        assertEquals(listOf("new & <b>"), directory.listDirectoryEntries().map { it.name })
    }
}
