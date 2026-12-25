package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The body of a PROPPATCH that sets a dead property. What it is does not matter. */
private const val SET = "<D:propertyupdate xmlns:D='DAV:'><D:set><D:prop><p/></D:prop></D:set></D:propertyupdate>"

/**
 * What a write lock protects (RFC 4918 [section 7](https://www.rfc-editor.org/rfc/rfc4918.html#section-7)), method by
 * method.
 *
 * The pattern is the same throughout: a request without the token must fail with 423, say which lock is in the way, and
 * change nothing. The same request with the token must succeed. The second half matters as much as the first, because a
 * server that refused everything would pass a test for the first.
 *
 * Everybody is the same user here. [LockCreatorTest] has the rules for several.
 */
class WriteLockTest {
    /** Creates files, and collections for the [paths] that end in a slash. */
    private suspend fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) if (path.endsWith("/")) send("MKCOL", path) else send("PUT", path, "x")
    }

    /**
     * Checks that a request fails because of the lock on [root].
     *
     * [Section 16](https://www.rfc-editor.org/rfc/rfc4918.html#section-16):
     *
     * > The request could not succeed because a lock token should have been submitted. This element, if present, MUST
     * > contain at least one URL of a locked resource that prevented the request.
     *
     * The condition code `lock-token-submitted` must be in the answer, with [root] as its only URL. So it is not enough
     * that some lock stops the request: it has to be the right one.
     */
    private suspend fun WebDavTestScope.assertLocked(
        root: String,
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String? = null,
    ) {
        val response = send(method, path, body) { headers.forEach { (name, value) -> this.headers[name] = value } }
        val request = "$method $path ${headers.toList()}"
        assertEquals(HttpStatusCode.Locked, response.status, request)
        assertEquals("lock-token-submitted" to listOf(root), error(response), request) // section 16
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc4918.html#section-7):
     *
     * > Clients MUST submit a lock-token they are authorized to use in any request that modifies a write-locked
     * > resource.
     *
     * [Section 7.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.5):
     *
     * > a lock token MUST be submitted by an authorized principal for all locked resources that a method may change or
     * > the method MUST fail.
     *
     * A file is locked, and six requests would each change it: its content, its properties, its existence, its name,
     * and twice by putting another file in its place. After all of them it must have its old content.
     *
     * With the token, the changes must be possible. For COPY the token has a tag with the URL of the destination,
     * because without one the condition would be about the source, which is not locked. This is the example of
     * [section 7.5.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.5.1).
     */
    @Test
    fun `7 changes to a locked resource need its token`() = webDavTest {
        create("/a", "/b")
        val token = lockToken("/a")
        assertLocked("/a", "PUT", "/a", body = "y")
        assertLocked("/a", "PROPPATCH", "/a", body = SET)
        assertLocked("/a", "DELETE", "/a")
        assertLocked("/a", "MOVE", "/a", "Destination" to "/c")
        assertLocked("/a", "MOVE", "/b", "Destination" to "/a")
        assertLocked("/a", "COPY", "/b", "Destination" to "/a")
        assertEquals("x", text("/a"))

        val submitted = "If" to "(<$token>)"
        val tagged = "If" to "</a> (<$token>)"
        assertEquals(204, status("PUT", "/a", submitted, body = "y"))
        assertEquals(207, status("PROPPATCH", "/a", submitted, body = SET))
        assertEquals(204, status("COPY", "/b", "Destination" to "/a", tagged)) // 7.5.1
        assertEquals(204, status("DELETE", "/a", submitted))
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc4918.html#section-7):
     *
     * > All other HTTP/WebDAV methods defined so far -- GET in particular -- function independently of a write lock.
     *
     * [Section 7.5.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.5.1):
     *
     * > the source resource is not modified by a COPY, and hence unaffected by the write lock.
     *
     * So other people can still open a file while somebody is working on it, and even make a copy.
     */
    @Test
    fun `7 reading a locked resource does not need its token`() = webDavTest {
        create("/a")
        lockToken("/a")
        for ((method, status) in mapOf("GET" to 200, "HEAD" to 200, "OPTIONS" to 200, "PROPFIND" to 207)) {
            assertEquals(status, status(method, "/a"), method)
        }
        assertEquals(201, status("COPY", "/a", "Destination" to "/b"))
    }

    /**
     * [Section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4):
     *
     * > A depth-0 write lock on a collection protects the collection properties plus the internal member URLs of that
     * > one collection
     *
     * [Section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4):
     *
     * > a write lock of either kind protects any request that would create a new resource in a write locked collection,
     * > any request that would remove an internal member URL of a write locked collection, and any request that would
     * > change the segment name of any internal member.
     *
     * These are all the actions from the list in
     * [section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4): deleting a member, moving one out, in, or
     * to another name, copying one in, and creating one with PUT or MKCOL. A LOCK of a new name creates a file too, so
     * it belongs here as well. Each must be refused with the collection as the root of the lock.
     *
     * With the token, tagged with the URL of the collection, they must work.
     */
    @Test
    fun `7_4 a Depth 0 lock protects the collection and the names in it`() = webDavTest {
        create("/c/", "/c/a", "/c/d/", "/b")
        val token = lockToken("/c", "Depth" to "0")
        assertLocked("/c/", "PROPPATCH", "/c/", body = SET)
        assertLocked("/c/", "DELETE", "/c/a")
        assertLocked("/c/", "MOVE", "/c/a", "Destination" to "/out")
        assertLocked("/c/", "MOVE", "/b", "Destination" to "/c/b")
        assertLocked("/c/", "MOVE", "/c/a", "Destination" to "/c/renamed")
        assertLocked("/c/", "COPY", "/b", "Destination" to "/c/b")
        assertLocked("/c/", "PUT", "/c/new", body = "x")
        assertLocked("/c/", "MKCOL", "/c/new")
        assertLocked("/c/", "LOCK", "/c/new", body = lockInfo())

        val submitted = "If" to "</c/> (<$token>)"
        assertEquals(201, status("PUT", "/c/new", submitted, body = "x"))
        assertEquals(201, status("MKCOL", "/c/new2", submitted))
        assertEquals(201, status("COPY", "/b", "Destination" to "/c/b", submitted))
        assertEquals(201, status("MOVE", "/c/a", "Destination" to "/c/renamed", submitted))
        assertEquals(204, status("DELETE", "/c/renamed", submitted))
    }

    /**
     * [Section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4):
     *
     * > while not protecting the content or properties of member resources
     *
     * The lock is on the collection alone. So a file in it can be overwritten, get a property, or be replaced by COPY,
     * because none of this changes which names are in the collection. A new file in a collection further down is no
     * concern of this lock either.
     */
    @Test
    fun `7_4 a Depth 0 lock does not protect the content of members`() = webDavTest {
        create("/c/", "/c/a", "/c/d/", "/b")
        lockToken("/c", "Depth" to "0")
        assertEquals(204, status("PUT", "/c/a", body = "y"))
        assertEquals(207, status("PROPPATCH", "/c/a", body = SET))
        assertEquals(204, status("COPY", "/b", "Destination" to "/c/a"))
        assertEquals(201, status("PUT", "/c/d/new", body = "x"))
    }

    /**
     * [Section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4):
     *
     * > a depth-infinity lock affects all write operations to all members of the locked collection.
     *
     * [Section 7.5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.5.2):
     *
     * > the client would need to submit the lock token with the request to make it succeed. To do that, various forms
     * > of the If header (see Section 10.4) could be used.
     *
     * A file directly in the collection and one two levels down are both covered, and so is a new name in the inner
     * collection. The refusal must name the outer collection, where the lock was taken out.
     *
     * Then the token is sent in three ways: without a tag, tagged with the collection, and tagged with the file. The
     * RFC gives them as equivalent in [section 7.5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.5.2), and
     * different clients use each of them.
     */
    @Test
    fun `7_4 a Depth infinity lock protects every descendant`() = webDavTest {
        create("/c/", "/c/a", "/c/d/", "/c/d/a")
        val token = lockToken("/c")
        for (path in listOf("/c/a", "/c/d/a")) {
            assertLocked("/c/", "PUT", path, body = "y")
            assertLocked("/c/", "PROPPATCH", path, body = SET)
            assertLocked("/c/", "DELETE", path) // 7.5.2
        }
        assertLocked("/c/", "PUT", "/c/d/new", body = "x")
        // Section 7.5.2 gives these forms as equivalent.
        for (condition in listOf("(<$token>)", "</c/> (<$token>)", "</c/d/a> (<$token>)")) {
            assertEquals(204, status("PUT", "/c/d/a", "If" to condition, body = "y"), condition)
        }
    }

    /**
     * [Section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4):
     *
     * > Any new resource added as a descendant of a depth-infinity locked collection becomes indirectly locked.
     *
     * [Section 7.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.6):
     *
     * > if the COPY copies the resource into a collection that is locked with a depth-infinity lock, then the resource
     * > will be added to the lock.
     *
     * Three new files come in by PUT, COPY and MOVE. Each must have the lock of the collection right away, in PROPFIND
     * and in effect.
     */
    @Test
    fun `7_4 a new member joins a Depth infinity lock`() = webDavTest {
        create("/c/", "/b")
        val token = lockToken("/c")
        val submitted = "If" to "</c/> (<$token>)"
        assertEquals(201, status("PUT", "/c/put", submitted, body = "x"))
        assertEquals(201, status("COPY", "/b", "Destination" to "/c/copied", submitted))
        assertEquals(201, status("MOVE", "/b", "Destination" to "/c/moved", submitted))
        for (path in listOf("/c/put", "/c/copied", "/c/moved")) {
            assertEquals(token, activeLocks(path).single().token)
            assertLocked("/c/", "PUT", path, body = "y")
        }
    }

    /**
     * [Section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4):
     *
     * > The collection's lock token is required in addition to the lock token on the internal member itself, if it is
     * > locked separately.
     *
     * To delete the file, both the file and the list of names in the collection are changed, and each has a lock of its
     * own. With only one of the tokens, the answer must name the lock whose token is missing. With both, the file can
     * be deleted.
     */
    @Test
    fun `7_4 the collection's token is needed as well as the member's own`() = webDavTest {
        create("/c/", "/c/a")
        val member = lockToken("/c/a")
        val collection = lockToken("/c", "Depth" to "0")
        assertLocked("/c/", "DELETE", "/c/a", "If" to "(<$member>)")
        assertLocked("/c/a", "DELETE", "/c/a", "If" to "</c/> (<$collection>)")
        assertEquals(204, status("DELETE", "/c/a", "If" to "</c/> (<$collection>) </c/a> (<$member>)"))
    }

    /**
     * [Section 6.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.2):
     *
     * > any principal that has both access privileges and a valid lock can use the locked resource.
     *
     * The file has two shared locks. A PUT without a token must fail, and with either of the two it must succeed. If
     * all tokens were required, nobody could use a shared lock, because each client only has its own.
     */
    @Test
    fun `6_2 any one of several shared locks is enough`() = webDavTest {
        create("/a")
        val tokens = List(2) { lockToken("/a", scope = "shared") }
        assertLocked("/a", "PUT", "/a", body = "y")
        for (token in tokens) assertEquals(204, status("PUT", "/a", "If" to "(<$token>)", body = "y"))
    }

    /**
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > the Multi-Status body could include a response with status 423 (Locked) if an internal resource was locked.
     *
     * [Section 9.6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.6.1):
     *
     * > If any resource identified by a member URL cannot be deleted, then all of the member's ancestors MUST NOT be
     * > deleted
     *
     * The collection is not locked, but one of the files in it is. The answer names only this file. It and its lock
     * must survive. With the token, the collection can be deleted together with the lock.
     */
    @Test
    fun `9_6_1 a locked member stops its collection being deleted`() = webDavTest {
        create("/c/", "/c/a", "/c/b")
        val token = lockToken("/c/a")
        val result = multiStatus(send("DELETE", "/c/"))
        assertEquals(listOf("/c/a"), result.hrefs)
        assertEquals("HTTP/1.1 423 Locked", result.status("/c/a"))
        assertEquals(token, activeLocks("/c/a").single().token)
        assertEquals(204, status("DELETE", "/c/", "If" to "</c/a> (<$token>)"))
    }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.1):
     *
     * > If a request causes the lock-root of any lock to become an unmapped URL, then the lock MUST also be deleted by
     * > that request.
     *
     * The file is deleted, and then another is moved away. After each, a new file at the same URL must not be locked.
     * If a lock belonged to the URL alone, it would come back with the new file, and nobody would know its token.
     */
    @Test
    fun `6_1 a lock ends when its root is deleted or moved away`() = webDavTest {
        for (method in listOf("DELETE", "MOVE")) {
            create("/a")
            val submitted = "If" to "(<${lockToken("/a")}>)"
            assertTrue(status(method, "/a", "Destination" to "/$method", submitted) in 201..204)
            assertEquals(201, status("PUT", "/a", body = "new"), method)
            assertEquals(emptyList(), activeLocks("/a"), method)
        }
    }

    /**
     * [Section 7.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.6):
     *
     * > A COPY method invocation MUST NOT duplicate any write locks active on the source.
     *
     * Both the collection and the file in it are locked. The copies of both must be free. kdav stores a lock in an
     * attribute of the file, so a copy that takes along every attribute would have it.
     */
    @Test
    fun `7_6 COPY does not copy locks`() = webDavTest {
        create("/c/", "/c/a")
        lockToken("/c/a")
        lockToken("/c", "Depth" to "0")
        assertEquals(201, status("COPY", "/c/", "Destination" to "/d/"))
        for (path in listOf("/d/", "/d/a")) assertEquals(emptyList(), activeLocks(path), path)
        assertEquals(204, status("PUT", "/d/a", body = "y"))
    }

    /**
     * [Section 7.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.6):
     *
     * > A successful MOVE request on a write locked resource MUST NOT move the write lock with the resource.
     *
     * On ZFS a file keeps its attributes when it is renamed, and with them the record of the lock. It must have no
     * effect at the new URL. Then the collection is moved back to where the locks were taken out. They must not come
     * back to life there, because [section 6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.1) says that the
     * first MOVE has deleted them.
     */
    @Test
    fun `7_6 MOVE does not move locks`() = webDavTest {
        create("/c/", "/c/a")
        val member = lockToken("/c/a")
        val collection = lockToken("/c", "Depth" to "0")
        val submitted = "If" to "(<$collection>) (<$member>)"
        assertEquals(201, status("MOVE", "/c/", "Destination" to "/d/", submitted))
        // Moving back must not revive them either.
        assertEquals(201, status("MOVE", "/d/", "Destination" to "/c/"))
        for (path in listOf("/c/", "/c/a")) assertEquals(emptyList(), activeLocks(path), path)
    }

    /**
     * [Section 7.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.5):
     *
     * > a lock token MUST be submitted by an authorized principal for all locked resources that a method may change or
     * > the method MUST fail.
     *
     * [Section 9.9.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.9.4):
     *
     * > if a source resource was locked and could not be moved, then the source resource URL appears with the 423
     * > (Locked) status.
     *
     * A collection is moved, which moves the locked file in it. Nothing may happen without its token: the file must
     * still be there, and the destination must not exist.
     */
    @Test
    fun `7_5 MOVE needs the token of a locked member`() = webDavTest {
        create("/c/", "/c/a")
        lockToken("/c/a")
        val result = multiStatus(send("MOVE", "/c/") { headers["Destination"] = "/d/" })
        assertEquals("HTTP/1.1 423 Locked", result.status("/c/a"))
        assertTrue(isMapped("/c/a"))
        assertFalse(isMapped("/d/"))
    }

    /**
     * [Section 7.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.6):
     *
     * > if a resource with a depth-infinity lock is moved to a destination that is within the scope of the same lock
     * > (e.g., within the URL namespace tree covered by the lock), the moved resource will again be added to the lock.
     *
     * The file moves to an inner collection and gets another name. It is covered by the same lock before and after, and
     * one token is enough for the request.
     */
    @Test
    fun `7_6 a resource moved within a Depth infinity lock stays locked`() = webDavTest {
        create("/c/", "/c/a", "/c/d/")
        val token = lockToken("/c")
        assertEquals(201, status("MOVE", "/c/a", "Destination" to "/c/d/b", "If" to "(<$token>)"))
        assertEquals(token, activeLocks("/c/d/b").single().token)
    }

    /**
     * [Section 7.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.6):
     *
     * > if there is an existing lock at the destination, the server MUST add the moved resource to the destination lock
     * > scope.
     *
     * The lock is on the file that will be replaced. The token is needed to replace it, and then the lock is on the new
     * file. A client needs this if it saves a file by writing the new version under another name and moving it over the
     * locked one: it can go on working with the same lock.
     */
    @Test
    fun `7_6 a lock on the destination covers what replaces it`() = webDavTest {
        for (method in listOf("COPY", "MOVE")) {
            create("/from", "/to")
            val token = lockToken("/to")
            assertLocked("/to", method, "/from", "Destination" to "/to")
            assertEquals(204, status(method, "/from", "Destination" to "/to", "If" to "</to> (<$token>)"), method)
            assertEquals(token, activeLocks("/to").single().token, method)
            assertLocked("/to", "PUT", "/to", body = "y")
            assertEquals(204, unlock("/to", token).status.value)
        }
    }

    /**
     * [Section 7.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.5):
     *
     * > if a resource is to be moved and both the source and destination are locked, then two lock tokens must be
     * > submitted in the If header, one for the source and the other for the destination.
     *
     * With only one of the tokens, the request must fail and name the other lock. With both it succeeds, and only the
     * lock of the destination is left.
     */
    @Test
    fun `7_5 MOVE needs the tokens of both the source and the destination`() = webDavTest {
        create("/from", "/to")
        val from = lockToken("/from")
        val to = lockToken("/to")
        assertLocked("/to", "MOVE", "/from", "Destination" to "/to", "If" to "(<$from>)")
        assertLocked("/from", "MOVE", "/from", "Destination" to "/to", "If" to "</to> (<$to>)")
        assertEquals(204, status("MOVE", "/from", "Destination" to "/to", "If" to "</from> (<$from>) </to> (<$to>)"))
        assertEquals(to, activeLocks("/to").single().token)
    }
}
