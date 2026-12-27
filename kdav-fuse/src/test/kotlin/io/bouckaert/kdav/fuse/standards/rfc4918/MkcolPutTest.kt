package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.TestServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import io.bouckaert.kdav.fuse.file.RemoteFiles
import kotlin.io.path.createFile
import kotlin.io.path.isDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** How files and folders are created (RFC 4918 sections 9.3 and 9.7). */
class MkcolPutTest {
    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3):
     *
     * > When MKCOL is invoked without a request body, the newly created collection SHOULD have no members. ... The
     * > precise behavior of a MKCOL request when the body is present is undefined
     *
     * A program that creates a folder expects an empty one, so the client must not send a body, nor say that it has a
     * type.
     */
    @Test
    fun `9_3 a folder is created without a body`() = FakeServer.agreeing().use {
        WebDavClient(it.url).createFolder("/a")
        val request = it.requests.single()
        assertEquals("MKCOL /a/", "$request")
        assertEquals("", request.body)
        assertNull(request["Content-Type"])
    }

    /**
     * [Section 9.3.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.3.1):
     *
     * > 405 (Method Not Allowed) - MKCOL can only be executed on an unmapped URL.
     *
     * > 409 (Conflict) - A collection cannot be made at the Request-URI until one or more intermediate collections have
     * > been created.
     *
     * Programs know both cases from local disks, where `mkdir` says "File exists" and "No such file or directory".
     */
    @Test
    fun `9_3_1 a program hears why there cannot be a folder`() = TestServer().use {
        val files = RemoteFiles(it.client())
        it.directory.resolve("a").createFile()
        assertFails(Failure.Exists) { files.createFolder("/a") }
        assertFails(Failure.NotFound) { files.createFolder("/b/c") }
        files.createFolder("/b")
        files.createFolder("/b/c")
        assertTrue(it.directory.resolve("b/c").isDirectory())
    }

    /**
     * [Section 9.7.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7.1):
     *
     * > Thus, a client SHOULD provide a Content-Type for a new resource if any is known. If the client does not provide
     * > a Content-Type for a new resource, the server MAY create a resource with no Content-Type assigned, or it MAY
     * > attempt to assign a Content-Type.
     *
     * A program does not say of what type a file is that it creates, and there is nothing in it yet. So none is known,
     * and the client must not claim one, which would keep the server from finding a better one by the name.
     */
    @Test
    fun `9_7_1 a new file has no type yet`() = FakeServer.agreeing().use {
        WebDavClient(it.url).create("/a.txt")
        val request = it.requests.single()
        assertEquals("PUT /a.txt", "$request")
        assertNull(request["Content-Type"])
    }
}
