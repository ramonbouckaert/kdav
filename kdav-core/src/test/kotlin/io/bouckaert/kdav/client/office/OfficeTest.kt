package io.bouckaert.kdav.client.office

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Microsoft Office, with a document on a network drive.
 *
 * The drive does most of the work, so the requests come from two programs. Not recorded from Office, but put together
 * from what others have published:
 *
 * - opening: [nextcloud/server](https://github.com/nextcloud/server/pull/16739) and
 *   [nextcloud/files_lock](https://github.com/nextcloud/files_lock/issues/1343), which also shows how the lock is kept
 * - how Word saves:
 *   [Microsoft KB 211632](https://web.archive.org/web/20190913132251/https://support.microsoft.com/en-us/help/211632),
 *   which is only in the Internet Archive now. Nobody seems to have published the requests for this, so they are a
 *   guess
 * - Office for Mac: [sabre/dav](https://sabre.io/dav/clients/msoffice/)
 *
 * What the drive does without Office is in [ExplorerTest][io.bouckaert.kdav.client.windows.ExplorerTest].
 */
class OfficeTest {
    /** The headers of the network drive. Office's own requests have others. */
    private val drive = arrayOf(
        "Connection: Keep-Alive", "User-Agent: Microsoft-WebDAV-MiniRedir/10.0.17763", "translate: f",
    )

    /** The body of a LOCK from the network drive. */
    private val lockInfo = "<?xml version=\"1.0\" encoding=\"utf-8\" ?><D:lockinfo xmlns:D=\"DAV:\"><D:lockscope>" +
        "<D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype><D:owner><D:href>alice</D:href></D:owner>" +
        "</D:lockinfo>"

    /** Locks a file for an hour. The [status] is 200, or 423 if somebody else has it. */
    private fun ClientTestScope.lock(status: Int, path: String) = expect(
        status, "LOCK $path", *drive, "Content-Type: text/xml; charset=\"utf-8\"", "Timeout: Second-3600",
        body = lockInfo,
    )

    /** Creates a file with this [content] through the drive, and returns the token of its lock, which stays. */
    private fun ClientTestScope.create(path: String, content: String): String {
        expect(404, "PROPFIND $path", *drive, "Depth: 0", "Content-Length: 0")
        expect(201, "PUT $path", *drive, "Content-Length: 0")
        val token = lock(200, path).lockToken
        expect(200, "HEAD $path", *drive)
        expect(204, "PUT $path", *drive, "If: (<$token>)", body = content)
        return token
    }

    /** Removes the lock with this [token]. */
    private fun ClientTestScope.unlock(path: String, token: String) =
        expect(204, "UNLOCK $path", *drive, "Lock-Token: <$token>")

    /**
     * Word opens a document, saves it once and closes it.
     *
     * 1. Word asks by itself what the server can do, and the drive locks and reads the document. Word is said to look
     *    for the folder with HEAD too, but no published log shows that, so this request is a guess.
     * 2. Word creates a small hidden file, whose name begins with `~$`. It tells others who has the document open.
     * 3. Somebody else tries to lock or change the document, and must get 423.
     * 4. Word saves. It writes a new file, deletes the document, and gives the new file its name. The requests for this
     *    are a guess.
     * 5. Everything is unlocked, and the hidden file is deleted.
     *
     * Step 4 is the difficult one. The lock belongs to the document and is gone when that is deleted, so the MOVE must
     * work without a token.
     */
    @Test
    fun `open, save and close a document`() = clientTest {
        val folder = directory.resolve("Documents").createDirectory()
        folder.resolve("Test.docx").writeText("old")
        val document = "/Documents/Test.docx"

        val word = "User-Agent: Microsoft Office Word 2014"
        assertContains(expect(200, "OPTIONS /Documents/", word).list("Allow"), "LOCK")
        expect(200, "HEAD /Documents/", word)
        expect(200, "HEAD $document", word)
        val token = lock(200, document).lockToken
        assertEquals("old", expect(200, "GET $document", *drive).text)
        expect(200, "HEAD $document", "User-Agent: Microsoft Office Existence Discovery")

        // The file that tells others who has the document open.
        val owner = "/Documents/~%24Test.docx"
        val ownerToken = create(owner, "alice")
        assertEquals("alice", folder.resolve("~\$Test.docx").readText())
        // Somebody else can't have the document now.
        lock(423, document)
        expect(423, "PUT $document", *drive, body = "x")

        // Word writes a new file, and gives it the name of the old one.
        val new = "/Documents/~WRD0001.tmp"
        unlock(new, create(new, "new"))
        expect(204, "DELETE $document", *drive, "If: (<$token>)")
        expect(201, "MOVE $new", *drive, "Destination: $server$document", "Overwrite: F")
        val newToken = lock(200, document).lockToken
        assertEquals("new", folder.resolve("Test.docx").readText())

        unlock(owner, ownerToken)
        expect(207, "PROPFIND $owner", *drive, "Depth: 0", "Content-Length: 0")
        expect(204, "DELETE $owner", *drive)
        unlock(document, newToken)
        assertFalse(folder.resolve("~\$Test.docx").exists())
    }

    /**
     * The lock lasts an hour, and is refreshed every half hour while the document is open.
     *
     * A refresh is a LOCK without a body and with the token in `If` (RFC 4918 section 9.10.2). It must return the same
     * token with the full time again. Otherwise Word would lose the document to somebody else after an hour, or could
     * not save it.
     */
    @Test
    fun `leave a document open`() = clientTest {
        directory.resolve("Test.docx").writeText("old")
        val token = lock(200, "/Test.docx").lockToken
        repeat(3) {
            val refreshed = expect(
                200, "LOCK /Test.docx", *drive, "Timeout: Second-3600", "If: (<$token>)", "Content-Length: 0",
            )
            assertEquals(listOf(token, 3600L), listOf(refreshed.lock.token, refreshed.lock.seconds))
        }
        expect(204, "PUT /Test.docx", *drive, "If: (<$token>)", body = "new")
        unlock("/Test.docx", token)
    }

    /**
     * Before it opens a document, Office asks without a real token. It must be told how to log in.
     *
     * The header has a login method that kdav does not know, and nothing after it. This must be answered with 401 and
     * the methods that kdav has, not with 400. The two spellings differ in the space at the end.
     */
    @Test
    fun `an empty Bearer token`() = clientTest(
        authentication = Authentication(listOf(Account(User("alice"), PasswordHash.of("alice", "secret")))),
    ) {
        for (header in listOf("Authorization: Bearer", "Authorization: Bearer ")) {
            val answer = expect(401, "OPTIONS /", "User-Agent: Microsoft Office Word 2014", header)
            assertEquals(listOf("Digest", "Digest"), answer.all("WWW-Authenticate").map { it.substringBefore(' ') })
        }
    }

    /**
     * Office for Mac asks for the properties of a document before it opens it.
     *
     * It wants a property of Microsoft's, `getmodifiedby`, in the namespace `DAV:`. It must be reported with 404,
     * without disturbing the others.
     */
    @Test
    fun `Office for Mac opens a URL`() = clientTest {
        directory.resolve("Test.docx").writeText("old")
        val answer = expect(
            207, "PROPFIND /Test.docx", "User-Agent: Microsoft Office", "Accept: */*", "Accept-Language: en",
            "Translate: f", "Brief: t", "Depth: 0", "Content-Type: text/xml; charset=utf-8", "Connection: Keep-Alive",
            body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:propfind xmlns:D=\"DAV:\"><D:prop><D:resourcetype/>" +
                "<D:getetag/><D:getcontentlength/><D:getmodifiedby/><D:creationdate/><D:getlastmodified/>" +
                "<D:lockdiscovery/><D:supportedlock/></D:prop></D:propfind>",
        ).multiStatus
        assertEquals("3", answer.value("/Test.docx", "getcontentlength"))
        assertEquals(listOf("getmodifiedby"), answer.properties("/Test.docx", 404).keys.map { it.localPart })
    }
}
