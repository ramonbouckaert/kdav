package io.bouckaert.kdav.standards.rfc5842

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The body of a PROPPATCH that sets a dead property. What it is does not matter. */
private const val SET = "<propertyupdate xmlns='DAV:'><set><prop><p xmlns=''/></prop></set></propertyupdate>"

/**
 * How locks and bindings work together (RFC 5842 [section 9](https://www.rfc-editor.org/rfc/rfc5842.html#section-9)).
 *
 * A lock protects two things: the resource, whichever name is used, and the one URL that was locked, the root of the
 * lock. So a request can need the token at one name of a file and not at another. Locks without several bindings are
 * tested in `standards/rfc4918`.
 */
class BindingLockTest {
    /** Creates files, and collections for the [paths] that end in a slash. The content of each file is its own path. */
    private suspend fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) if (path.endsWith("/")) send("MKCOL", path) else send("PUT", path, path)
    }

    /**
     * The collections and the resource of [section 9.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-9.1): one
     * file with a name in each of two collections.
     */
    private suspend fun WebDavTestScope.createExample() {
        create("/CollX/", "/CollY/", "/CollX/test")
        bind("/CollY/", "test", "/CollX/test")
    }

    /**
     * Checks that the request was refused because of a lock, with this [condition].
     *
     * The answer must also have `lock-token-submitted`, which RFC 4918
     * ([RFC 4918 section 16](https://www.rfc-editor.org/rfc/rfc4918.html#section-16)) has for all methods. So a client
     * that only knows that one understands it too.
     */
    private suspend fun WebDavTestScope.assertRefused(condition: String, response: HttpResponse) {
        assertEquals(423, response.status.value, condition)
        assertEquals(setOf(condition, "lock-token-submitted"), conditions(response))
    }

    /** The tokens of all locks that PROPFIND finds at [path]. */
    private suspend fun WebDavTestScope.tokens(path: String) = activeLocks(path).map { it.token }

    /**
     * An `If` header that submits all [tokens] and is always true, whether they match the requested resource or not.
     */
    private fun submit(vararg tokens: String) = "If" to tokens.joinToString(" ") { "(<$it>)" } + " (Not <DAV:no-lock>)"

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-9.1):
     *
     * > applying a depth-zero write lock to "/CollX/test" will lock the resource R, and the lock-root of this lock will
     * > be "http://www.example.com/CollX/test".
     *
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-9.1):
     *
     * > a PUT or PROPPATCH request modifying the content or lockable properties of resource R (as R is locked) -- no
     * > matter which URI is used as request target
     *
     * Both names show the same lock, and with the same root. The file cannot be changed through either of them by PUT,
     * PROPPATCH or COPY without the token, and can with it.
     */
    @Test
    fun `9_1 a lock covers the resource at every binding but its root is one URL`() = webDavTest {
        createExample()
        create("/other")
        val token = lockToken("/CollX/test", "Depth" to "0")
        for (path in listOf("/CollX/test", "/CollY/test")) {
            val lock = activeLocks(path).single()
            assertEquals(token, lock.token, path)
            assertEquals("/CollX/test", lock.root, path)
            assertEquals(423, status("PUT", path, body = "new"), path)
            assertEquals(423, status("PROPPATCH", path, body = SET), path)
            assertEquals(423, transfer("COPY", "/other", path).status.value, path)
            assertEquals(204, status("PUT", path, submit(token), body = "new"), path)
        }
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-9.1):
     *
     * > a MOVE, REBIND, UNBIND, or DELETE request causing "/CollX/test" not to be mapped to resource R anymore (be it
     * > addressed to "/CollX" or "/CollX/test").
     *
     * [Section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5):
     *
     * > (DAV:protected-url-deletion-allowed): If the binding identified by the segment is protected by a write lock,
     * > then the appropriate token MUST be specified in the request.
     *
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > (DAV:protected-source-url-deletion-allowed): If the DAV:href URI is protected by a write lock, then the
     * > appropriate token MUST be specified in the request.
     *
     * All four methods are tried on the locked URL and on the collection that it is in. In the second case DELETE and
     * MOVE answer with a 207 that names the locked file. UNBIND and REBIND cannot fail in part, so they have a
     * condition code of their own.
     */
    @Test
    fun `9_1 removing the binding that is locked needs the token`() = webDavTest {
        createExample()
        lockToken("/CollX/test", "Depth" to "0")
        assertEquals(423, status("DELETE", "/CollX/test"))
        assertEquals("HTTP/1.1 423 Locked", multiStatus(send("DELETE", "/CollX/")).status("/CollX/test"))
        assertEquals(423, transfer("MOVE", "/CollX/test", "/new").status.value)
        assertEquals("HTTP/1.1 423 Locked", multiStatus(transfer("MOVE", "/CollX/", "/new/")).status("/CollX/test"))
        for ((collection, segment) in listOf("/CollX/" to "test", "/" to "CollX")) {
            assertRefused("protected-url-deletion-allowed", changeBinding("UNBIND", collection, segment))
            val rebind = changeBinding("REBIND", "/CollY/", "new", "$collection$segment")
            assertRefused("protected-source-url-deletion-allowed", rebind)
        }
        assertEquals("/CollX/test", text("/CollX/test"))
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-9.1):
     *
     * > a DELETE request addressed to "/CollY" or "/CollY/test", as it does not affect the resource R, nor the
     * > lock-root
     *
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-9.1):
     *
     * > for the same reason, an UNBIND request removing the binding "test" from collection C2, or the binding "CollY"
     * > from the root collection
     *
     * These are the cases from the RFC, and some more in which another resource takes the place of the unlocked name.
     * Each must succeed without a token, and the lock must still be on the file at its own URL. The collections are put
     * back in order after each.
     */
    @Test
    fun `9_1 removing another binding does not need the token`() = webDavTest {
        createExample()
        val token = lockToken("/CollX/test", "Depth" to "0")
        val removals = listOf<suspend () -> Int>(
            { status("DELETE", "/CollY/test") },
            { status("DELETE", "/CollY/") },
            { changeBinding("UNBIND", "/CollY/", "test").status.value },
            { changeBinding("UNBIND", "/", "CollY").status.value },
            { transfer("MOVE", "/CollY/test", "/new").status.value },
            { transfer("MOVE", "/CollY/", "/new").status.value },
            { changeBinding("REBIND", "/", "new", "/CollY/test").status.value },
            { transfer("MOVE", "/other", "/CollY/test").status.value },
            { changeBinding("BIND", "/CollY/", "test", "/other").status.value },
        )
        for ((i, remove) in removals.withIndex()) {
            assertTrue(remove() in 201..204, "removal $i")
            assertEquals(listOf(token), tokens("/CollX/test"), "removal $i")
            for (path in listOf("/new", "/CollY/")) send("DELETE", path)
            create("/CollY/", "/other")
            bind("/CollY/", "test", "/CollX/test")
        }
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc5842.html#section-9.1):
     *
     * > an UNLOCK request can be addressed through any URI mapped to resource R, as UNLOCK operates on the resource
     * > identified by the Request-URI, not that URI
     */
    @Test
    fun `9_1 UNLOCK works through any binding`() = webDavTest {
        createExample()
        val token = lockToken("/CollX/test", "Depth" to "0")
        assertEquals(204, unlock("/CollY/test", token).status.value)
        assertEquals(emptyList(), tokens("/CollX/test"))
    }

    /**
     * [Section 9](https://www.rfc-editor.org/rfc/rfc5842.html#section-9):
     *
     * > the locked state is a property of the resource, not its URI
     *
     * The locked collection has two names for the file, and a third is in a collection that is not locked. There the
     * lock must have the same effect, and its root must be the collection.
     *
     * Then one of the two names in the locked collection is removed. The other is left, so the file is still a member
     * and still locked. The name outside can be removed without the token, because this changes neither the file nor
     * the locked collection.
     */
    @Test
    fun `9 a lock on a collection covers its members at every binding`() = webDavTest {
        createExample()
        create("/CollX/c/")
        bind("/CollX/c/", "test", "/CollX/test")
        val token = lockToken("/CollX/")
        assertEquals("/CollX/", activeLocks("/CollY/test").single().root)
        assertEquals(423, status("PUT", "/CollY/test", body = "new"))
        assertEquals(423, status("PROPPATCH", "/CollY/test", body = SET))
        assertEquals(423, lock("/CollY/test").status.value)
        assertEquals(204, status("PUT", "/CollY/test", submit(token), body = "new"))
        // Only one of the two bindings in the locked collection goes.
        assertEquals(204, status("DELETE", "/CollX/test", submit(token)))
        assertEquals(listOf(token), tokens("/CollY/test"))
        assertEquals(204, status("DELETE", "/CollY/test"))
        assertEquals(204, unlock("/CollX/c/test", token).status.value)
    }

    /**
     * [RFC 4918 section 6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.1):
     *
     * > If a member resource stops being a member of the collection, then the resource MUST no longer be indirectly
     * > locked by L.
     *
     * The only name in the locked collection is removed. The file still exists under its other name, and the lock must
     * not stay on it: nobody could see where it comes from.
     */
    @Test
    fun `9 a member that has left a locked collection is no longer locked`() = webDavTest {
        createExample()
        val token = lockToken("/CollX/")
        assertEquals(204, status("DELETE", "/CollX/test", submit(token)))
        assertEquals(emptyList(), tokens("/CollY/test"))
        assertEquals(204, status("PUT", "/CollY/test", body = "new"))
    }

    /**
     * [RFC 4918 section 6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.1):
     *
     * > the new resource MUST become indirectly locked by L.
     *
     * A file with another name comes into a locked collection in four ways, one of them inside another collection. It
     * must be locked at its other name as well. When the lock is removed, the file must be free there too.
     */
    @Test
    fun `9 a resource that joins a locked collection is locked at every binding`() = webDavTest {
        val additions = mapOf<String, suspend WebDavTestScope.(Pair<String, String>) -> Int>(
            "BIND" to { changeBinding("BIND", "/locked/", "new", "/b", it).status.value },
            "MOVE" to { transfer("MOVE", "/a", "/locked/new", it).status.value },
            "MOVE of a collection" to { transfer("MOVE", "/c/", "/locked/new/", it).status.value },
            "REBIND" to { changeBinding("REBIND", "/locked/", "new", "/a", it).status.value },
        )
        for ((name, add) in additions) webDavTest {
            create("/locked/", "/c/", "/a")
            bind("/", "b", "/a")
            bind("/c/", "c", "/a")
            val token = lockToken("/locked/")
            assertEquals(201, add(submit(token)), name)
            assertEquals(listOf(token), tokens("/b"), name)
            assertEquals(423, status("PUT", "/b", body = "new"), name)
            assertEquals(204, unlock("/locked/", token).status.value)
            assertEquals(204, status("PUT", "/b", body = "new"), name)
        }
    }

    /**
     * [Section 9](https://www.rfc-editor.org/rfc/rfc5842.html#section-9):
     *
     * > write operations that modify the state of a locked resource require that the lock token is submitted with the
     * > request.
     *
     * Making the new name is allowed, because it changes neither the resource nor the locked collection. But a PUT to
     * it would change the locked file, so it must need the token.
     */
    @Test
    fun `9 a new binding outside a locked collection does not get around the lock`() = webDavTest {
        create("/CollX/", "/CollX/test")
        val token = lockToken("/CollX/")
        bind("/", "outside", "/CollX/test") // changes neither the resource nor the locked collection
        assertEquals(listOf(token), tokens("/outside"))
        assertEquals(423, status("PUT", "/outside", body = "new"))
        assertEquals("/CollX/test", text("/CollX/test"))
    }

    /**
     * [Section 9](https://www.rfc-editor.org/rfc/rfc5842.html#section-9):
     *
     * > the locked state is a property of the resource, not its URI
     *
     * A collection with two names for one file is copied into the locked collection. The copy has two names for one new
     * file ([section 2.3.3](https://www.rfc-editor.org/rfc/rfc5842.html#section-2.3.3)). One of them is moved out, but
     * the file still has the other in there, so it is still locked. The original outside must be free all along.
     */
    @Test
    fun `9 a copy that is moved out of a locked collection is still locked if part of it stays`() = webDavTest {
        create("/c/", "/c/a", "/locked/")
        bind("/c/", "b", "/c/a")
        val token = lockToken("/locked/")
        assertEquals(201, transfer("COPY", "/c/", "/locked/c/", submit(token)).status.value)
        assertEquals(201, transfer("MOVE", "/locked/c/a", "/outside", submit(token)).status.value)
        assertEquals(listOf(token), tokens("/outside"))
        assertEquals(emptyList(), tokens("/c/a"))
    }

    /**
     * [RFC 4918 section 6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.1):
     *
     * > A server MUST NOT create conflicting locks on a resource.
     *
     * The file is locked at its name in one collection, so the other collection cannot be locked with everything in it.
     * The answer names the file by the URL that it has there, not by the one that was locked, because that is where the
     * client meets it. A lock with a depth of 0 does not include the file and must be possible.
     */
    @Test
    fun `9 a member locked at another binding prevents a lock on its collection`() = webDavTest {
        createExample()
        lockToken("/CollY/test")
        val result = multiStatus(lock("/CollX/"))
        assertEquals("HTTP/1.1 423 Locked", result.status("/CollX/test"))
        assertEquals("no-conflicting-lock", result.error("/CollX/test")?.localPart)
        assertEquals("HTTP/1.1 424 Failed Dependency", result.status("/CollX/"))
        assertEquals(emptyList(), activeLocks("/CollX/"))
        assertEquals(200, lock("/CollX/", "Depth" to "0").status.value)
    }

    /**
     * [RFC 4918 section 6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.1):
     *
     * > An exclusive lock (Section 6.2) conflicts with any other kind of lock on the same resource, whether either lock
     * > is direct or indirect.
     *
     * The file is in both collections. An exclusive lock on one of them covers it, so there cannot be one on the other.
     * Two shared locks are possible, and then the file has both, whichever name is used.
     */
    @Test
    fun `9 two collections cannot both have an exclusive lock on one member`() = webDavTest {
        createExample()
        lockToken("/CollY/")
        assertEquals("HTTP/1.1 423 Locked", multiStatus(lock("/CollX/")).status("/CollX/test"))
        unlock("/CollY/", tokens("/CollY/").single())
        val tokens = listOf("/CollX/", "/CollY/").map { lockToken(it, scope = "shared") }
        for (path in listOf("/CollX/test", "/CollY/test")) assertEquals(tokens.toSet(), tokens(path).toSet())
    }

    /**
     * [RFC 4918 section 6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.1):
     *
     * > If a member resource is added to the collection, the new member resource MUST NOT already have a conflicting
     * > lock, because the new resource MUST become indirectly locked by L.
     *
     * The file has an exclusive lock of its own, and so has the collection that it is to be added to. It cannot have
     * both. The token of the collection is submitted, so that is not the reason for the refusal. The answer must have
     * the root of the lock that is in the way.
     */
    @Test
    fun `9 a locked resource cannot join a collection with a conflicting lock`() = webDavTest {
        createExample()
        create("/locked/")
        lockToken("/CollX/test")
        val submitted = submit(lockToken("/locked/"))
        for (response in listOf(
            changeBinding("BIND", "/locked/", "new", "/CollY/test", submitted),
            changeBinding("REBIND", "/locked/", "new", "/CollY/test", submitted),
            transfer("MOVE", "/CollY/test", "/locked/new", submitted),
            transfer("MOVE", "/CollY/", "/locked/new/", submitted),
        )) assertEquals("no-conflicting-lock" to listOf("/CollX/test"), error(response))
        assertEquals("/CollX/test", text("/CollY/test"))
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > (DAV:locked-update-allowed): If the collection identified by the Request-URI is write-locked, then the
     * > appropriate token MUST be specified in an If request header.
     *
     * [section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5) and
     * [section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6) have the same condition. All three methods
     * change the names in a collection, so they need its token for new names and for existing ones, whatever the depth
     * of the lock. With the token they must succeed.
     */
    @Test
    fun `4 to 6 locked-update-allowed`() = webDavTest {
        create("/a", "/b", "/c/", "/c/b")
        for (depth in listOf("0", "infinity")) {
            val token = lockToken("/c/", "Depth" to depth)
            for ((method, segment, href) in listOf(
                Triple("BIND", "new", "/a"), Triple("BIND", "b", "/a"), Triple("REBIND", "new", "/a"),
                Triple("REBIND", "b", "/a"), Triple("UNBIND", "b", null),
            )) assertRefused("locked-update-allowed", changeBinding(method, "/c/", segment, href))
            assertEquals(201, changeBinding("BIND", "/c/", "new", "/a", submit(token)).status.value)
            assertEquals(204, changeBinding("REBIND", "/c/", "new", "/b", submit(token)).status.value)
            assertEquals(204, changeBinding("UNBIND", "/c/", "new", null, submit(token)).status.value)
            create("/b")
            unlock("/c/", token)
        }
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc5842.html#section-4):
     *
     * > (DAV:locked-overwrite-allowed): If the collection already contains a binding with the specified path segment,
     * > and if that binding is protected by a write lock, then the appropriate token MUST be specified in an If request
     * > header.
     *
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > (DAV:protected-url-modification-allowed): If the collection identified by the Request-URI already contains a
     * > binding with the specified path segment, and if that binding is protected by a write lock, then the appropriate
     * > token MUST be specified in the request.
     *
     * Two names for the same rule. The binding that would be replaced is a locked file, or a collection with a locked
     * file further down. With the token the file can be replaced. The RFC does not say what becomes of the lock then.
     * In kdav it stays on the URL and covers what is there now, as RFC 4918 demands for MOVE
     * ([RFC 4918 section 7.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.6)). This choice is recorded in
     * PLAN.md.
     */
    @Test
    fun `4 and 6 locked-overwrite-allowed and protected-url-modification-allowed`() = webDavTest {
        create("/a", "/b", "/c/", "/c/d/", "/c/d/a")
        val conditions = mapOf(
            "BIND" to "locked-overwrite-allowed",
            "REBIND" to "protected-url-modification-allowed",
        )
        for ((method, condition) in conditions) {
            for ((segment, root) in listOf("b" to "/b", "c" to "/c/d/a")) {
                val token = lockToken(root)
                assertRefused(condition, changeBinding(method, "/", segment, "/a"))
                assertEquals(listOf(token), tokens(root))
                unlock(root, token)
            }
            val token = lockToken("/b")
            assertEquals(204, changeBinding(method, "/", "b", "/a", submit(token)).status.value)
            // As with MOVE (RFC 4918 section 7.6), the lock on the URL stays and covers what is there now.
            assertEquals(listOf(token), tokens("/b"))
            unlock("/b", token)
        }
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > (DAV:locked-source-collection-update-allowed): If the collection identified by the parent collection prefix of
     * > the DAV:href URI is write-locked, then the appropriate token MUST be specified in the request.
     *
     * REBIND takes a name away from the collection that the source is in. So the token of that collection is needed as
     * well.
     */
    @Test
    fun `6 locked-source-collection-update-allowed`() = webDavTest {
        create("/c/", "/c/a")
        val token = lockToken("/c/", "Depth" to "0")
        assertRefused("locked-source-collection-update-allowed", changeBinding("REBIND", "/", "new", "/c/a"))
        assertEquals(201, changeBinding("REBIND", "/", "new", "/c/a", submit(token)).status.value)
    }

    /**
     * [Section 9](https://www.rfc-editor.org/rfc/rfc5842.html#section-9):
     *
     * > the protection defined in item 3 of the list does not apply to additional URIs that may be mapped to the same
     * > resource due to the existence of multiple bindings.
     *
     * Another name does not change the file, and the collection that it goes into is not locked. The lock must be
     * visible at the new name, with the old URL as its root.
     */
    @Test
    fun `4 a new binding to a locked resource does not need its token`() = webDavTest {
        create("/a")
        val token = lockToken("/a")
        bind("/", "b", "/a")
        assertEquals("/a", activeLocks("/b").single().root)
        assertEquals(listOf(token), tokens("/b"))
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc5842.html#section-5):
     *
     * > (DAV:lock-deleted): If the internal member URI of the binding specified by the Request-URI and the DAV:segment
     * > element in the request body was protected by a write lock at the time of the request, that write lock must have
     * > been deleted by the request.
     *
     * [Section 6](https://www.rfc-editor.org/rfc/rfc5842.html#section-6):
     *
     * > (DAV:lock-deleted): If the URL specified in the DAV:href element in the request body was protected by a write
     * > lock at the time of the request, that write lock must have been deleted by the request.
     *
     * The locked name is removed in eight ways: by every method that can do this, directly or with its collection. The
     * file lives on at its other name, and must not be locked there.
     *
     * Then it is moved back to the URL that was locked. kdav keeps the record of a lock in an attribute of the file,
     * and the attribute has the URL. If it were not removed, the lock would come back to life here.
     */
    @Test
    fun `5 and 6 lock-deleted, and the lock does not come back with the binding`() = webDavTest {
        val removals = mapOf<String, suspend WebDavTestScope.(Pair<String, String>) -> Int>(
            "UNBIND" to { changeBinding("UNBIND", "/c/", "a", null, it).status.value },
            "UNBIND of the collection" to { changeBinding("UNBIND", "/", "c", null, it).status.value },
            "REBIND" to { changeBinding("REBIND", "/", "moved", "/c/a", it).status.value },
            "REBIND to another binding" to { changeBinding("REBIND", "/", "b", "/c/a", it).status.value },
            "DELETE" to { status("DELETE", "/c/a", it) },
            "DELETE of the collection" to { status("DELETE", "/c/", it) },
            "MOVE" to { transfer("MOVE", "/c/a", "/moved", it).status.value },
            "MOVE of the collection" to { transfer("MOVE", "/c/", "/moved/", it).status.value },
        )
        for ((name, remove) in removals) webDavTest {
            create("/c/", "/c/a")
            bind("/", "b", "/c/a")
            val token = lockToken("/c/a")
            assertTrue(remove(submit(token)) in 201..204, name)
            assertEquals(emptyList(), tokens("/b"), name)
            create("/c/")
            assertEquals(201, transfer("MOVE", "/b", "/c/a").status.value, name)
            assertEquals(emptyList(), tokens("/c/a"), name)
        }
    }

    /**
     * [Section 9](https://www.rfc-editor.org/rfc/rfc5842.html#section-9):
     *
     * > the lock-root is the URI through which the lock was created, not a resource.
     *
     * A file gets a second name in a collection, and is locked at that name with a depth of infinity. The lock is on
     * the file alone. The root is the new name, and the collection must not be locked with it.
     */
    @Test
    fun `9 a lock on a new binding of a file is separate from its collection`() = webDavTest {
        create("/c/", "/a")
        bind("/c/", "b", "/a")
        val response = lock("/c/b", "Depth" to "infinity", body = lockInfo())
        assertEquals(200, response.status.value)
        assertEquals("/c/b", activeLocks("/a").single().root)
        assertEquals(201, status("PUT", "/c/new", body = "x"))
    }
}
