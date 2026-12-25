package io.bouckaert.kdav.client.libreoffice

import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.dav
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * LibreOffice, which opens documents on a server without mounting it. Recorded from LibreOffice 26.2.7.3 in December
 * 2026. It repeats many of its requests, which is left out here.
 */
class LibreOfficeTest {
    private fun session(test: ClientTestScope.() -> Unit) = clientTest(
        "User-Agent: LibreOffice 26.2.7.3 denylistedbackend/8.18.0 OpenSSL/3.5.5", "Accept: */*", test = test,
    )

    private val document = "/doc%20%c3%a9.odt"

    /** The first is the path in the request, the second is how kdav writes it. */
    private val href = "/doc%20%C3%A9.odt"

    private fun ClientTestScope.propfind(status: Int, path: String, content: String) = expect(
        status, "PROPFIND $path", "Content-Type: application/xml", "Depth: 0",
        body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<propfind xmlns=\"DAV:\">$content</propfind>",
    )

    private fun office(name: String) = "<$name xmlns=\"http://ucb.openoffice.org/dav/props/\"/>"

    /** Whether it can be written and locked. */
    private fun ClientTestScope.state(path: String) = propfind(
        207, path, "<prop><resourcetype xmlns=\"DAV:\"/>${office("IsReadOnly")}<getcontenttype xmlns=\"DAV:\"/>" +
            "<supportedlock xmlns=\"DAV:\"/></prop>",
    ).multiStatus

    private fun ClientTestScope.modified() =
        propfind(207, document, "<prop><getlastmodified xmlns=\"DAV:\"/></prop>").multiStatus
            .value(href, "getlastmodified")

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

    private fun ClientTestScope.save(content: String, token: String) {
        state("/")
        propfind(207, "/", "<prop>${office("CreatableContentsInfo")}</prop>")
        // It asks for the folder too, but doesn't need it.
        expect(405, "HEAD /")
        expect(405, "GET /", "Range: bytes=0-0")
        expect(204, "PUT $document", "If: (<$token>)", body = content)
        expect(200, "OPTIONS $document")
        propfind(207, document, "<propname/>")
        assertEquals(expect(200, "HEAD $document")["Last-Modified"], modified())
    }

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
