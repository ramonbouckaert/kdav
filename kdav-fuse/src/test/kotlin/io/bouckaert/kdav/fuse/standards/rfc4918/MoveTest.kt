package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import io.bouckaert.kdav.fuse.file.RemoteFiles
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How files and folders are moved, and the headers that make sure that nothing is lost (RFC 4918 sections 9.9 and 10).
 */
class MoveTest {
    /** The request that moves `/a` to `/b c`. */
    private fun move(isFolder: Boolean = false, replaced: String? = null) = FakeServer.agreeing().use {
        WebDavClient(it.url).move("/a", "/b c", isFolder, replaced)
        it.requests.single()
    }

    /**
     * [Section 9.9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.2):
     *
     * > The MOVE method on a collection MUST act as if a "Depth: infinity" header was used on it. A client MUST NOT
     * > submit a Depth header on a MOVE on a collection with any value but "infinity".
     *
     * To send none means the same.
     */
    @Test
    fun `9_9_2 a folder is moved without a depth`() = assertNull(move(isFolder = true)["Depth"])

    /**
     * [Section 9.9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.4):
     *
     * > 409 (Conflict) - A resource cannot be created at the destination until one or more intermediate collections
     * > have been created.
     *
     * > 502 (Bad Gateway) - ... This could also occur when the destination is on another sub-section of the same server
     * > namespace.
     *
     * Programs know both from local disks. For the second one, `mv` copies the file instead, but only if it hears that
     * the destination is on another file system.
     */
    @Test
    fun `9_9_4 a program hears why something cannot be moved`() {
        for ((status, failure) in listOf(409 to Failure.NotFound, 502 to Failure.OtherFileSystem)) {
            FakeServer.always(FakeServer.empty(status)).use {
                assertFails(failure) { WebDavClient(it.url).move("/a", "/b", isFolder = false) }
            }
        }
    }

    /**
     * [Section 10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.3) about the destination, and [section
     * 8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.3) about URLs in general:
     *
     * > Destination = "Destination" ":" Simple-ref
     *
     * > Simple-ref = absolute-URI | ( path-absolute \[ "?" query \] )
     *
     * The client sends the second form. The first one has the host, which the server compares with that of the request.
     * If a proxy has changed that, everything would seem to go to another server. `mv` would then copy each file, and
     * programs that save by renaming could not save anything.
     */
    @Test
    fun `10_3 the destination is only a path`() {
        assertEquals("/b%20c", move()["Destination"])
        assertEquals("/b%20c/", move(isFolder = true)["Destination"])
    }

    /**
     * [Section 10.4.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.2):
     *
     * > Untagged lists apply to the resource identified by the Request-URI, while tagged lists apply to the resource
     * > identified by the preceding Resource-Tag.
     *
     * A move that replaces a file depends on the version of that one, and not of the file that is moved. So the header
     * has to have the URL of the destination, and exactly the form of the RFC, without spaces inside the brackets.
     */
    @Test
    fun `10_4_2 the condition for a move is about the file that it replaces`() {
        val request = move(replaced = "\"e\"")
        assertEquals("</b%20c> ([\"e\"])", request["If"])
    }

    /**
     * [Section 10.4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.3):
     *
     * > If the header evaluates to false, the server MUST reject the request with a 412 (Precondition Failed) status.
     *
     * This is the reason for the condition: another computer changes the file after the program has decided to replace
     * it, and just before the server gets the request. The new content must not disappear unseen. The client looks at
     * the file again, and as the program wants to replace whatever is there, it then does so.
     */
    @Test
    fun `10_4_3 a file is only replaced in the state that is known`() = TestServer().use {
        val (a, b) = listOf("a", "b").map(it.directory::resolve)
        a.writeText("new")
        b.writeText("old")
        it.client().use { client ->
            val known = client.find("/b").etag
            b.writeText("changed by another computer")
            assertFails(Failure.Stale) { client.move("/a", "/b", isFolder = false, replaced = known) }
            assertEquals("changed by another computer", b.readText())
            assertTrue(a.exists())
            RemoteFiles(client).move("/a", "/b")
            assertEquals("new", b.readText())
        }
    }

    /**
     * [Section 10.4.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.5):
     *
     * > When communicating with HTTP/1.1 proxies, the client MUST use the "Cache-Control: no-cache" request header so
     * > as to prevent the proxy from improperly trying to service the request from its cache.
     *
     * That is for all requests with an `If` header, which a proxy may not know.
     */
    @Test
    fun `10_4_5 no proxy answers a request with an If header by itself`() =
        assertEquals("no-cache", move(replaced = "\"e\"")["Cache-Control"])

    /**
     * [Section 10.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.6):
     *
     * > If the overwrite header is not included in a COPY or MOVE request, then the resource MUST treat the request as
     * > if it has an overwrite header of value "T".
     *
     * If the client believes that nothing is at the destination, it has to say so. Otherwise a file that another
     * computer creates there in the meantime would be lost.
     */
    @Test
    fun `10_6 nothing is replaced by accident`() {
        assertEquals("F", move()["Overwrite"])
        TestServer().use {
            val (a, b) = listOf("a", "b").map(it.directory::resolve)
            a.writeText("new")
            b.writeText("created by another computer")
            it.client().use { client -> assertFails(Failure.Stale) { client.move("/a", "/b", isFolder = false) } }
            assertEquals("created by another computer", b.readText())
        }
    }
}
