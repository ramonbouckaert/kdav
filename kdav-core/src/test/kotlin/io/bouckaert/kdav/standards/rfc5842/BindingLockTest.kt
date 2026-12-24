package io.bouckaert.kdav.standards.rfc5842

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val SET = "<propertyupdate xmlns='DAV:'><set><prop><p xmlns=''/></prop></set></propertyupdate>"

class BindingLockTest {
    private suspend fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) if (path.endsWith("/")) send("MKCOL", path) else send("PUT", path, path)
    }

    /** The collections and resource of section 9.1. */
    private suspend fun WebDavTestScope.createExample() {
        create("/CollX/", "/CollY/", "/CollX/test")
        bind("/CollY/", "test", "/CollX/test")
    }

    private suspend fun WebDavTestScope.assertRefused(condition: String, response: HttpResponse) {
        assertEquals(423, response.status.value, condition)
        assertEquals(setOf(condition, "lock-token-submitted"), conditions(response))
    }

    private suspend fun WebDavTestScope.tokens(path: String) = activeLocks(path).map { it.token }

    private fun submit(vararg tokens: String) = "If" to tokens.joinToString(" ") { "(<$it>)" } + " (Not <DAV:no-lock>)"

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

    @Test
    fun `9_1 UNLOCK works through any binding`() = webDavTest {
        createExample()
        val token = lockToken("/CollX/test", "Depth" to "0")
        assertEquals(204, unlock("/CollY/test", token).status.value)
        assertEquals(emptyList(), tokens("/CollX/test"))
    }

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

    @Test
    fun `9 a member that has left a locked collection is no longer locked`() = webDavTest {
        createExample()
        val token = lockToken("/CollX/")
        assertEquals(204, status("DELETE", "/CollX/test", submit(token)))
        assertEquals(emptyList(), tokens("/CollY/test"))
        assertEquals(204, status("PUT", "/CollY/test", body = "new"))
    }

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

    @Test
    fun `9 a new binding outside a locked collection does not get around the lock`() = webDavTest {
        create("/CollX/", "/CollX/test")
        val token = lockToken("/CollX/")
        bind("/", "outside", "/CollX/test") // changes neither the resource nor the locked collection
        assertEquals(listOf(token), tokens("/outside"))
        assertEquals(423, status("PUT", "/outside", body = "new"))
        assertEquals("/CollX/test", text("/CollX/test"))
    }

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

    @Test
    fun `9 two collections cannot both have an exclusive lock on one member`() = webDavTest {
        createExample()
        lockToken("/CollY/")
        assertEquals("HTTP/1.1 423 Locked", multiStatus(lock("/CollX/")).status("/CollX/test"))
        unlock("/CollY/", tokens("/CollY/").single())
        val tokens = listOf("/CollX/", "/CollY/").map { lockToken(it, scope = "shared") }
        for (path in listOf("/CollX/test", "/CollY/test")) assertEquals(tokens.toSet(), tokens(path).toSet())
    }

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

    @Test
    fun `6 locked-source-collection-update-allowed`() = webDavTest {
        create("/c/", "/c/a")
        val token = lockToken("/c/", "Depth" to "0")
        assertRefused("locked-source-collection-update-allowed", changeBinding("REBIND", "/", "new", "/c/a"))
        assertEquals(201, changeBinding("REBIND", "/", "new", "/c/a", submit(token)).status.value)
    }

    @Test
    fun `4 a new binding to a locked resource does not need its token`() = webDavTest {
        create("/a")
        val token = lockToken("/a")
        bind("/", "b", "/a")
        assertEquals("/a", activeLocks("/b").single().root)
        assertEquals(listOf(token), tokens("/b"))
    }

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
