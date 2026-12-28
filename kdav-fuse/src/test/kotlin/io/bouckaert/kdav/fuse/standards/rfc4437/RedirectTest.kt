package io.bouckaert.kdav.fuse.standards.rfc4437

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import io.bouckaert.kdav.fuse.readText
import java.nio.ByteBuffer
import java.time.Instant
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Redirect references (RFC 4437), which are symbolic links for the programs of this computer. */
class RedirectTest {
    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4437.html#section-5) and [section
     * 12.2](https://www.rfc-editor.org/rfc/rfc4437.html#section-12.2):
     *
     * > a server that receives any request made via a redirect reference resource MUST return a 3xx range (Redirection)
     * > status code, unless the request includes an Apply-To-Redirect-Ref header specifying "T".
     *
     * > The optional Apply-To-Redirect-Ref header can be used on any request to a redirect reference resource.
     *
     * Linux follows links itself, and expects that everything else is about the link: to delete one must not touch the
     * file that it leads to. Before the first answer, the client cannot know what is a link, so the header has to be in
     * every request.
     */
    @Test
    fun `5 and 12_2 every request is about the link itself`() = FakeServer.agreeing().use {
        val client = WebDavClient(it.url)
        client.learnFeatures()
        client.find("/a")
        client.list("/") { _, _ -> }
        client.quota()
        client.readText("/a", size = 5)
        client.create("/a")
        client.write("/a", Place.End, ByteBuffer.allocate(1), null)
        client.clear("/a")
        client.shorten("/a", size = 5, etag = "\"e\"")
        client.setModified("/a", Instant.EPOCH)
        client.createFolder("/b")
        client.createLink("/c", "a")
        client.move("/c", "/d", isFolder = false)
        client.delete("/d")
        client.deleteFolder("/b", modified = Instant.EPOCH)
        val methods = setOf(
            "OPTIONS", "PROPFIND", "GET", "PUT", "PATCH", "PROPPATCH", "MKCOL", "MKREDIRECTREF", "MOVE", "DELETE",
        )
        assertEquals(methods, it.requests.map { request -> request.method }.toSet())
        for (request in it.requests) assertEquals("T", request["Apply-To-Redirect-Ref"], "$request")
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc4437.html#section-5):
     *
     * > As redirect references do not have bodies, GET and PUT requests with "Apply-To-Redirect-Ref: T" MUST fail with
     * > status 403 (forbidden).
     *
     * A program has a file open, and another computer puts a link in its place. The program must get an error, and
     * neither read nor change the file that the link leads to.
     */
    @Test
    fun `5 a link cannot be read or written like a file`() = TestServer().use {
        val target = it.directory.resolve("target").apply { writeText("content") }
        it.client().use { client ->
            client.createLink("/a", "target")
            assertFails(Failure.AccessDenied) { client.readText("/a") }
            assertFails(Failure.AccessDenied) { client.clear("/a") }
            assertEquals("content", client.readText("/target"))
        }
        assertEquals(7, target.toFile().length())
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > The request body MUST be a DAV:mkredirectref XML element. ... The DAV:href element is defined in \[RFC2518\]
     * > (Section 12.3) and MUST contain either a URI or a relative-ref (see \[RFC3986\], Sections 3 and 4.2).
     *
     * A target like this is not a valid reference as it is, because of the space and the question mark. After a real
     * server has stored it, it still has to be the same for programs.
     */
    @Test
    fun `6 a new link has a valid reference in it`() {
        FakeServer.agreeing().use {
            assertTrue(WebDavClient(it.url).createLink("/x/link", "../a b?/ü"))
            val request = it.requests.single()
            assertEquals("MKREDIRECTREF /x/link", "$request")
            assertEquals(
                "<mkredirectref xmlns=\"DAV:\"><reftarget><href>../a%20b%3F/%C3%BC</href></reftarget></mkredirectref>",
                request.body,
            )
        }
        TestServer().use {
            it.client().use { client ->
                client.createLink("/link", "../a b?/ü")
                assertEquals("../a b?/ü", client.find("/link").target)
            }
        }
    }

    /**
     * [Section 10](https://www.rfc-editor.org/rfc/rfc4437.html#section-10):
     *
     * > When DAV:reftarget appears in the context of a Multi-Status response, it is in a DAV:response element that
     * > contains a single DAV:href element. The value of this DAV:href element serves as the base URI for resolving a
     * > relative reference in DAV:reftarget.
     *
     * The folder `/a` has several links in it. A relative target counts from the link, not from the folder that was
     * asked for, which is also what Linux does with it. A target that starts at the root of the server, or is a whole
     * URL, leads to the same file only if it is made relative to the link, because on this computer the folder is
     * mounted somewhere else.
     */
    @Test
    fun `10 a target counts from the link`() = FakeServer.answering { request ->
        val targets = listOf("b", "../c", "/a/d/e", "http://${request["Host"]}/f")
        FakeServer.multiStatus(
            *targets.mapIndexed { number, target ->
                FakeServer.resource("/a/$number", "<reftarget><href>$target</href></reftarget>")
            }.toTypedArray(),
        )
    }.use {
        val targets = buildList { WebDavClient(it.url).list("/a") { _, link -> add(link.target) } }
        assertEquals(listOf<String?>("b", "../c", "../a/d/e", "../f"), targets)
    }
}
