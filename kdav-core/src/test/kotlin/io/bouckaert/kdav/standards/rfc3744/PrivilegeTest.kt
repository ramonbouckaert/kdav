package io.bouckaert.kdav.standards.rfc3744

import io.bouckaert.kdav.BOB
import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.neededPrivileges
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.setAcl
import io.bouckaert.kdav.userWithout
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * Which privilege each method needs, and what a client is told if it does not have it (RFC 3744
 * [section 3](https://www.rfc-editor.org/rfc/rfc3744.html#section-3),
 * [section 7.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-7.1.1) and
 * [appendix B](https://www.rfc-editor.org/rfc/rfc3744.html#appendix-B)).
 *
 * Each test takes away a permission through the ACL and then looks at the answers. Whoever runs the tests is the owner
 * of all files, so this shows real decisions by the file system. Access by other Linux users is tested in
 * `LinuxUsersTest` in `kdav-server`.
 */
class PrivilegeTest {
    /**
     * Sends a request, which must be refused, and returns the privileges that it says are missing.
     *
     * [Section 7.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-7.1.1):
     *
     * > the response body to the "403 Forbidden" error MUST contain the `<DAV:error>` element, which in turn contains
     * > the `<DAV:need-privileges>` element, which contains one or more `<DAV:resource>` elements indicating which
     * > resource had insufficient privileges, and what the lacking privileges were
     */
    private suspend fun WebDavTestScope.needs(
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String? = null,
    ): List<Pair<String, String>> =
        neededPrivileges(send(method, path, body) { headers.forEach { (name, value) -> this.headers[name] = value } })

    /** A PROPPATCH body that sets a dead property. */
    private val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"

    /**
     * [Section 7.2](https://www.rfc-editor.org/rfc/rfc3744.html#section-7.2):
     *
     * > If the server supports access control, it MUST return "access-control" as a field in the DAV response header
     * > from an OPTIONS request on any resource implemented by that server.
     *
     * This includes principals, although nobody can change their ACL. The method ACL is in `Allow` only for files and
     * collections, where it works.
     */
    @Test
    fun `7_2 OPTIONS advertises access control and the ACL method`() = aclTest {
        send("PUT", "/a", "x")
        for (path in listOf("/", "/a", BOB, "/.kdav-principals/users/")) {
            assertContains(send("OPTIONS", path).headers["DAV"]!!.split(", "), "access-control", path)
        }
        for (path in listOf("/", "/a")) assertContains(send("OPTIONS", path).headers["Allow"]!!.split(", "), "ACL")
    }

    /**
     * [Section 3.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.1):
     *
     * > Affected methods include GET and PROPFIND. ... Additionally, the read privilege MUST control the OPTIONS
     * > method.
     *
     * The owner of the file may write to it but not read it. GET, HEAD, OPTIONS, PROPFIND, REPORT and COPY must then be
     * refused with the privilege `read`, as the table in
     * [appendix B](https://www.rfc-editor.org/rfc/rfc3744.html#appendix-B) lists it. An answer to HEAD has no body, so
     * there the test can only look at the status.
     */
    @Test
    fun `7_1_1 and appendix B methods that read need read`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "write"))
        val read = listOf("/a" to "read")
        assertEquals(read, needs("GET", "/a"))
        assertEquals(403, status("HEAD", "/a"))
        assertEquals(read, needs("OPTIONS", "/a"))
        assertEquals(read, needs("PROPFIND", "/a"))
        assertEquals(read, needs("REPORT", "/a", body = "<expand-property xmlns='DAV:'/>"))
        assertEquals(read, needs("COPY", "/a", "Destination" to "/b"))
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.4):
     *
     * > The DAV:write-content privilege controls methods that modify the content of an existing resource, such as PUT.
     *
     * [Section 3.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.3):
     *
     * > The DAV:write-properties privilege controls methods that modify the dead properties of the resource, such as
     * > PROPPATCH.
     *
     * Linux has one permission for both, but the answer must name the privilege that the table in
     * [appendix B](https://www.rfc-editor.org/rfc/rfc3744.html#appendix-B) has for the method. COPY over a file changes
     * content and properties, so it must name both. The file must be unchanged at the end.
     */
    @Test
    fun `7_1_1 and appendix B methods that change a resource need part of write`() = aclTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "x")
        setAcl("/a", grant("owner", "read"))
        assertEquals(listOf("/a" to "write-content"), needs("PUT", "/a", body = "y"))
        assertEquals(listOf("/a" to "write-content"), needs("LOCK", "/a", body = lockInfo()))
        assertEquals(listOf("/a" to "write-properties"), needs("PROPPATCH", "/a", body = patch))
        val both = listOf("/a" to "write-content", "/a" to "write-properties")
        assertEquals(both, needs("COPY", "/b", "Destination" to "/a"))
        assertEquals("x", text("/a"))
    }

    /**
     * [Section 3.9](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.9):
     *
     * > The DAV:bind privilege allows a method to add a new member URL to the specified collection (for example via PUT
     * > or MKCOL).
     *
     * [Section 3.10](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.10):
     *
     * > The DAV:unbind privilege allows a method to remove a member URL from the specified collection (for example via
     * > DELETE or MOVE).
     *
     * The collection can be read but not changed. Everything that adds a name needs `bind`, and everything that removes
     * one needs `unbind`, on the collection and not on the file.
     *
     * At the end are requests that only change the file in it, which must still be possible. That is not a matter of
     * course: kdav normally writes a new file and renames it over the old one, and the directory does not allow that
     * here.
     */
    @Test
    fun `3_9 3_10 and appendix B methods that change a collection need bind or unbind`() = aclTest {
        send("PUT", "/a", "x")
        for (name in listOf("c", "d")) {
            send("MKCOL", "/$name")
            send("PUT", "/$name/a", "x")
        }
        for (name in listOf("c", "d")) setAcl("/$name", grant("owner", "read"))
        val (bind, unbind) = listOf("bind", "unbind").map { listOf("/c/" to it) }
        assertEquals(bind, needs("PUT", "/c/new", body = "x"))
        assertEquals(bind, needs("POST", "/c/", body = "x"))
        assertEquals(bind, needs("MKCOL", "/c/new"))
        assertEquals(bind, needs("LOCK", "/c/new", body = lockInfo()))
        assertEquals(bind, needs("COPY", "/a", "Destination" to "/c/new"))
        assertEquals(bind, needs("MOVE", "/a", "Destination" to "/c/new"))
        assertEquals(unbind, needs("DELETE", "/c/a"))
        assertEquals(unbind, needs("MOVE", "/c/a", "Destination" to "/new"))
        // These do not change the collection.
        assertEquals(204, status("PUT", "/c/a", body = "y"))
        assertEquals(204, transfer("COPY", "/a", "/c/a").status.value)
        assertEquals(200, lock("/c/a").status.value)
        assertEquals(204, send("PUT", "/d/a", "y").status.value)
    }

    /**
     * [Section 7.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-7.1.1):
     *
     * > All HTTP methods have an additional precondition called DAV:need-privileges.
     *
     * The file system allows everything here, but the configuration of kdav takes three privileges away from the user.
     * For the client there must be no difference: the same answer, with the resource and the privilege that is missing.
     */
    @Test
    fun `7_1_1 what is denied to the user is reported too`() {
        val denied = setOf(Privilege.Bind, Privilege.Unbind, Privilege.WriteContent)
        webDavTest(user = { userWithout("alice", denied) }) {
            directory.resolve("c").createDirectory()
            directory.resolve("c/a").writeText("x")
            assertEquals(listOf("/c/" to "bind"), needs("PUT", "/c/new", body = "x"))
            assertEquals(listOf("/c/" to "bind"), needs("MKCOL", "/c/new/"))
            assertEquals(listOf("/c/" to "bind"), needs("COPY", "/c/a", "Destination" to "/c/b"))
            assertEquals(listOf("/c/" to "unbind"), needs("DELETE", "/c/a"))
            assertEquals(listOf("/" to "unbind"), needs("DELETE", "/c/"))
            assertEquals(listOf("/c/a" to "write-content"), needs("PUT", "/c/a", body = "y"))
        }
    }

    /**
     * [Section 7.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-7.1.1):
     *
     * > indicating which resource had insufficient privileges, and what the lacking privileges were
     *
     * Linux demands permission to search every directory on the way to a file. If one is closed, the answer must name
     * that collection, and not the file, which may well allow access. This has to be the same for a file, a collection,
     * and something that does not exist, so that nobody can find out which names there are.
     *
     * A collection that can be written to or read can also be searched, which the first and last steps show.
     */
    @Test
    fun `7_1_1 a collection on the way that cannot be searched is what needs read`() = aclTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        setAcl("/c", grant("owner", "write"))
        // Permission to write includes permission to search.
        assertEquals("x", text("/c/d/a"))
        setAcl("/c")
        for (path in listOf("/c/d/a", "/c/d/", "/c/missing")) {
            assertEquals(listOf("/c/" to "read"), needs("GET", path), path)
            assertEquals(listOf("/c/" to "read"), needs("PROPFIND", path), path)
        }
        setAcl("/c", grant("owner", "read write"))
        assertEquals("x", text("/c/d/a"))
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc3744.html#section-3):
     *
     * > Servers MUST report a 403 "Forbidden" error if access is denied
     *
     * One of two files in the collection cannot be read. The listing must still work, and have a response for that file
     * with the status 403 and the missing privilege. If it were left out, a client that keeps a copy of the folder
     * would delete its own.
     */
    @Test
    fun `3_1 PROPFIND reports members that cannot be read`() = aclTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        send("PUT", "/c/b", "x")
        setAcl("/c/a", grant("owner", "write"))
        val response = send("PROPFIND", "/c") { headers["Depth"] = "1" }
        val result = parseXml(response.bodyAsBytes()).childElements
        val hidden = result.single { it.child(davName("href"))!!.textContent == "/c/a" }
        assertEquals("HTTP/1.1 403 Forbidden", hidden.child(davName("status"))!!.textContent)
        assertEquals(listOf("href", "status", "error").map { davName(it) }, hidden.childElements.map { it.qName })
        assertEquals(listOf("/c/a" to "read"), neededPrivileges(hidden.child(davName("error"))!!))
        assertEquals(3, result.size)
    }

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.5):
     *
     * > Principals other than the lock owner can remove a lock only if they have DAV:unlock privilege and they issue an
     * > UNLOCK with the correct lock token.
     *
     * bob knows the token of alice's lock, which anybody can find with PROPFIND. The answer must name the privilege
     * `unlock`. Nobody can get it in kdav. alice can remove the lock without it.
     */
    @Test
    fun `3_5 another user cannot remove a lock without the unlock privilege`() = webDavTest(
        user = { call -> User(call.request.headers["X-User"] ?: "alice") },
    ) {
        send("PUT", "/a", "x")
        val token = lockToken("/a")
        val response = send("UNLOCK", "/a") {
            headers["X-User"] = "bob"
            headers["Lock-Token"] = "<$token>"
        }
        assertEquals(listOf("/a" to "unlock"), neededPrivileges(response))
        assertEquals(204, unlock("/a", token).status.value)
    }
}
