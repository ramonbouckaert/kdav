package io.bouckaert.kdav.client.libreoffice

import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.dav
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * [LibreOffice](https://www.libreoffice.org/), which opens documents on a server without mounting it.
 *
 * Recorded from LibreOffice 26.2.7.3 in December 2026. It repeats many of its requests, which is left out here. It
 * locks a document as long as it is open, and asks for several properties that only its own software knows. Those must
 * simply be reported as missing.
 */
class LibreOfficeTest {
    /** A [test] with the headers that LibreOffice sends every time. */
    private fun session(test: ClientTestScope.() -> Unit) = clientTest(
        "User-Agent: LibreOffice 26.2.7.3 denylistedbackend/8.18.0 OpenSSL/3.5.5", "Accept: */*", test = test,
    )

    /** The path in the requests. The name has a space and an accent, which LibreOffice escapes in small letters. */
    private val document = "/doc%20%c3%a9.odt"

    /** The same path as kdav writes it in its answers. */
    private val href = "/doc%20%C3%A9.odt"

    /** A PROPFIND with this [content], which is `prop` or `propname`. */
    private fun ClientTestScope.propfind(status: Int, path: String, content: String) = expect(
        status, "PROPFIND $path", "Content-Type: application/xml", "Depth: 0",
        body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<propfind xmlns=\"DAV:\">$content</propfind>",
    )

    /** A property with this [name] in the namespace of LibreOffice, which still has the name of OpenOffice. */
    private fun office(name: String) = "<$name xmlns=\"http://ucb.openoffice.org/dav/props/\"/>"

    /** Whether it can be written and locked. */
    private fun ClientTestScope.state(path: String) = propfind(
        207, path, "<prop><resourcetype xmlns=\"DAV:\"/>${office("IsReadOnly")}<getcontenttype xmlns=\"DAV:\"/>" +
            "<supportedlock xmlns=\"DAV:\"/></prop>",
    ).multiStatus

    /** The modification time of the document, as PROPFIND reports it. */
    private fun ClientTestScope.modified() =
        propfind(207, document, "<prop><getlastmodified xmlns=\"DAV:\"/></prop>").multiStatus
            .value(href, "getlastmodified")

    /**
     * Locks the document for three minutes and returns the token. The [status] is 201 if this creates the document.
     * There is no name after the dash in the owner, since none was set in LibreOffice. The space at the end must come
     * back too.
     */
    private fun ClientTestScope.lock(status: Int): String {
        val answer = expect(
            status, "LOCK $document", "Content-Type: application/xml", "Depth: 0", "Timeout: Second-180",
            body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<lockinfo xmlns=\"DAV:\"><lockscope><exclusive/>" +
                "</lockscope><locktype><write/></locktype><owner>LibreOffice - </owner></lockinfo>",
        )
        assertEquals("LibreOffice - ", answer.lock.owner?.textContent)
        assertEquals(180, answer.lock.seconds)
        return answer.lockToken
    }

    /**
     * Everything that LibreOffice does when somebody saves the document, with the [token] of its lock.
     *
     * HEAD on the folder says that it exists. GET has 405, because kdav has no page to show for a collection, and
     * LibreOffice goes on all the same. At the end, the time in the header `Last-Modified` must be the same as in the
     * property.
     */
    private fun ClientTestScope.save(content: String, token: String) {
        state("/")
        propfind(207, "/", "<prop>${office("CreatableContentsInfo")}</prop>")
        // It asks for the folder too, but doesn't need it.
        expect(200, "HEAD /")
        expect(405, "GET /", "Range: bytes=0-0")
        expect(204, "PUT $document", "If: (<$token>)", body = content)
        expect(200, "OPTIONS $document")
        propfind(207, document, "<propname/>")
        assertEquals(expect(200, "HEAD $document")["Last-Modified"], modified())
    }

    /**
     * "Save As", with the address of a document that does not exist yet.
     *
     * LOCK creates it as an empty file, and the content follows with PUT. `OPTIONS` must list LOCK in `Allow` before
     * the document exists.
     */
    @Test
    fun `save a new document`() = session {
        assertContains(expect(200, "OPTIONS $document").list("Allow"), "LOCK")
        propfind(404, document, "<prop><supportedlock xmlns=\"DAV:\"/></prop>")
        val token = lock(201)
        assertContains(state(document).properties(href).keys, dav("supportedlock"))
        propfind(207, document, "<prop>${office("ObjectId")}</prop>")
        save("new", token)
        expect(204, "UNLOCK $document", "Lock-Token: <$token>")
        assertEquals("new", directory.resolve("doc é.odt").readText())
    }

    /**
     * An existing document is opened, saved with other content, and closed.
     *
     * LibreOffice remembers the modification time and compares it before it saves. So taking out a lock must not change
     * the time. kdav stores a lock in an attribute of the file, and ZFS changes only the `ctime` for this.
     */
    @Test
    fun `open, change and close a document`() = session {
        expect(201, "PUT $document", body = "old")
        expect(200, "OPTIONS $document")
        state(document)
        propfind(
            207, document,
            "<prop><resourcetype xmlns=\"DAV:\"/>${office("TargetURL")}${office("BaseURI")}</prop>",
        )
        expect(200, "HEAD $document")
        assertEquals("old", expect(200, "GET $document").text)
        val before = modified()
        val token = lock(200)
        assertEquals(before, modified()) // otherwise it says that somebody else has changed the document
        save("changed", token)
        expect(204, "UNLOCK $document", "Lock-Token: <$token>")
        assertEquals("changed", directory.resolve("doc é.odt").readText())
    }
}
