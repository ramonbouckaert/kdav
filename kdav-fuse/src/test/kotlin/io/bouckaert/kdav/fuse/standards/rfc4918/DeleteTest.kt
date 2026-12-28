package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import java.time.Instant
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** How files and folders are deleted (RFC 4918 section 9.6). */
class DeleteTest {
    /**
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > The DELETE method on a collection MUST act as if a "Depth: infinity" header was used on it. A client MUST NOT
     * > submit a Depth header with a DELETE on a collection with any value but infinity.
     *
     * To send none means the same.
     */
    @Test
    fun `9_6_1 a folder is deleted without a depth`() = FakeServer.agreeing().use {
        WebDavClient(it.url).deleteFolder("/a", modified = Instant.EPOCH)
        assertEquals("DELETE /a/", "${it.requests.single()}")
        assertNull(it.requests.single()["Depth"])
    }

    /**
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > A client MUST NOT submit a Depth header with a DELETE on a collection with any value but infinity.
     *
     * A program that deletes a file cannot know whether another computer has just put a folder in its place. To be sure
     * not to break the rule, the client could never send another depth.
     */
    @Ignore(
        "When a program deletes a file, kdav-fuse sends \"Depth: 0\". For a file this means nothing. But if another " +
            "computer has just put a folder in its place, the same request without a depth would delete all that is " +
            "in it, and nobody would ever have asked for that. With this header, kdav refuses to do it with 400, so " +
            "that nothing is lost. DELETE has no other way to say that something must not be a collection. Folders " +
            "that are known to be folders are deleted as the RFC says.",
    )
    @Test
    fun `9_6_1 a file is deleted without a depth, because it could be a folder by now`() = FakeServer.agreeing().use {
        WebDavClient(it.url).delete("/a")
        assertNull(it.requests.single()["Depth"])
    }

    /**
     * [Section 9.6.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.2):
     *
     * > In this example, the attempt to delete http://www.example.com/container/resource3 failed because it is locked,
     * > and no lock token was submitted with the request. ... Thus, the client knows that the attempt to delete
     * > http://www.example.com/container/ must have also failed since the parent cannot be deleted unless its child has
     * > also been deleted.
     *
     * This is the answer of the example. The folder is not in it at all, and the status of the response is a success.
     * Nevertheless the program must not hear that the folder is gone.
     */
    @Test
    fun `9_6_2 a folder is not gone if something in it could not be deleted`() {
        val answer = """<?xml version="1.0" encoding="utf-8" ?>
            <d:multistatus xmlns:d="DAV:"><d:response><d:href>http://www.example.com/container/resource3</d:href>
            <d:status>HTTP/1.1 423 Locked</d:status><d:error><d:lock-token-submitted/></d:error>
            </d:response></d:multistatus>"""
        FakeServer.always(FakeServer.xml(answer)).use {
            assertFails(Failure.Busy) { WebDavClient(it.url).deleteFolder("/container", modified = Instant.EPOCH) }
        }
    }
}
