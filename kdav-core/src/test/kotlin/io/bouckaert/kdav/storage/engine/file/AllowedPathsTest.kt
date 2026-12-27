package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.found
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.namesRoot
import io.bouckaert.kdav.neededPrivileges
import io.bouckaert.kdav.place
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AllowedPathsTest {
    private fun limitedTest(paths: String, dataset: Path? = null, test: suspend WebDavTestScope.() -> Unit) {
        val user = User("a", paths = Regex(paths))
        if (dataset == null) webDavTest(user = { user }, test = test)
        else webDavTest(user = { user }, dataset = dataset, test = test)
    }

    /** Creates files that have their own names as content, and the directories that they are in. */
    private fun WebDavTestScope.files(vararg paths: String) {
        for (path in paths) directory.resolve(path).apply { parent.createDirectories() }.writeText(path)
    }

    /** Adds something to the end of a file, or creates it. */
    private suspend fun WebDavTestScope.update(path: String) = send("PATCH", path, "new".toByteArray()) {
        headers["Content-Type"] = "application/x-sabredav-partialupdate"
        headers["X-Update-Range"] = "append"
    }

    private val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"
    private val toReference = "Apply-To-Redirect-Ref" to "T"

    /**
     * Requests, with every path that they do something with. There are the files `/a`, `/b`, `/c/x`, `/d/x` and `/d/y`,
     * and the redirect `/ref`.
     */
    private val requests: Map<String, Pair<Set<String>, suspend WebDavTestScope.() -> HttpResponse>> = mapOf(
        "OPTIONS" to (setOf("/a") to { send("OPTIONS", "/a") }),
        "GET" to (setOf("/a") to { send("GET", "/a") }),
        "HEAD" to (setOf("/a") to { send("HEAD", "/a") }),
        "GET of a collection" to (setOf("/c/") to { send("GET", "/c/") }),
        "GET without the slash" to (setOf("/c/") to { send("GET", "/c") }),
        "GET of a member" to (setOf("/c/x") to { send("GET", "/c/x") }),
        "GET of a reference" to (setOf("/ref") to { send("GET", "/ref") }),
        "PROPFIND" to (setOf("/") to { send("PROPFIND", "/") { headers["Depth"] = "0" } }),
        "REPORT" to (setOf("/a") to { send("REPORT", "/a", "<expand-property xmlns='DAV:'/>") }),
        "PUT" to (setOf("/new") to { send("PUT", "/new", "new") }),
        "PUT over a file" to (setOf("/a") to { send("PUT", "/a", "new") }),
        "PATCH" to (setOf("/a") to { update("/a") }),
        "PATCH of nothing" to (setOf("/new") to { update("/new") }),
        "POST" to (setOf("/new") to { send("POST", "/", "new") { headers["Slug"] = "new" } }),
        "MKCOL" to (setOf("/new/") to { send("MKCOL", "/new") }),
        "MKREDIRECTREF" to (setOf("/new") to { changeRedirect("MKREDIRECTREF", "/new", "/a") }),
        "UPDATEREDIRECTREF" to (setOf("/ref") to {
            changeRedirect("UPDATEREDIRECTREF", "/ref", "/b", null, toReference)
        }),
        "PROPPATCH" to (setOf("/a") to { send("PROPPATCH", "/a", patch) }),
        "PROPPATCH of a collection" to (setOf("/c/") to { send("PROPPATCH", "/c", patch) }),
        "ORDERPATCH" to (setOf("/") to { orderpatch("/", place("a", "<last/>")) }),
        "ACL" to (setOf("/a") to {
            val owner = "<principal><property><owner/></property></principal>"
            val privileges = "<privilege><read/></privilege><privilege><write/></privilege>"
            send("ACL", "/a", "<acl xmlns='DAV:'><ace>$owner<grant>$privileges</grant></ace></acl>")
        }),
        "LOCK" to (setOf("/a") to { send("LOCK", "/a", lockInfo()) }),
        "LOCK of nothing" to (setOf("/new") to { send("LOCK", "/new", lockInfo()) }),
        "LOCK of a collection" to (setOf("/d/", "/d/x", "/d/y") to { send("LOCK", "/d/", lockInfo()) }),
        "DELETE" to (setOf("/a") to { send("DELETE", "/a") }),
        "DELETE of a collection" to (setOf("/d/", "/d/x", "/d/y") to { send("DELETE", "/d/") }),
        "COPY" to (setOf("/a", "/new") to { transfer("COPY", "/a", "/new") }),
        "COPY over a file" to (setOf("/a", "/b") to { transfer("COPY", "/a", "/b") }),
        "COPY of a collection" to (setOf("/c/", "/c/x", "/new/", "/new/x") to { transfer("COPY", "/c/", "/new/") }),
        "COPY over a collection" to
            (setOf("/c/", "/c/x", "/d/", "/d/x", "/d/y") to { transfer("COPY", "/c/", "/d/") }),
        "COPY of a file over a collection" to
            (setOf("/a", "/d", "/d/", "/d/x", "/d/y") to { transfer("COPY", "/a", "/d") }),
        "MOVE" to (setOf("/a", "/new") to { transfer("MOVE", "/a", "/new") }),
        "MOVE over a file" to (setOf("/a", "/b") to { transfer("MOVE", "/a", "/b") }),
        "MOVE of a collection" to (setOf("/c/", "/c/x", "/new/", "/new/x") to { transfer("MOVE", "/c/", "/new/") }),
        "MOVE of a file over a collection" to
            (setOf("/a", "/d", "/d/", "/d/x", "/d/y") to { transfer("MOVE", "/a", "/d") }),
        "BIND" to (setOf("/a", "/new") to { changeBinding("BIND", "/", "new", "/a") }),
        "BIND over a collection" to
            (setOf("/a", "/d", "/d/", "/d/x", "/d/y") to { changeBinding("BIND", "/", "d", "/a") }),
        "REBIND" to (setOf("/c/", "/c/x", "/new/", "/new/x") to { changeBinding("REBIND", "/", "new", "/c/") }),
        "UNBIND" to (setOf("/d/", "/d/x", "/d/y") to { changeBinding("UNBIND", "/", "d") }),
    )

    /** What is at [path], which ends with a slash if that is to be a directory. Null if there is no such thing. */
    private fun WebDavTestScope.content(path: String): String? {
        val file = directory.resolve(path.trim('/'))
        return when {
            !file.exists() || file.isDirectory() != path.endsWith('/') -> null
            file.isDirectory() -> "a directory"
            else -> file.readText()
        }
    }

    @Test
    fun `nothing can be done with a path that is not allowed, and everything with the others`() {
        val all = requests.values.flatMap { it.first }.toSortedSet()
        for (path in all) for ((name, request) in requests) {
            val (needed, send) = request
            var user: User? = null
            webDavTest(user = { user }) {
                files("a", "b", "c/x", "d/x", "d/y")
                redirect("/ref", "/a")
                val before = content(path)
                user = User("a", paths = Regex("(?!${Regex.escape(path)}$).*"))
                val response = send()
                val isRefused = response.status == HttpStatusCode.Forbidden ||
                    response.status == HttpStatusCode.MultiStatus && "HTTP/1.1 403 " in response.bodyAsText()
                assertEquals(path in needed, isRefused, "$name without $path got ${response.status}")
                if (path in needed) assertEquals(before, content(path), "$name without $path changed it")
            }
        }
    }

    @Test
    fun `all of the path has to match`() = limitedTest("/a|/new|/c/.*") {
        files("a", "ab", "c/a", "d/a", "d/c/a")
        assertEquals(200, status("GET", "/a"))
        for (path in listOf("/ab", "/d/a", "/d/c/a", "/")) assertEquals(403, status("GET", path), path)
        // That of a collection ends with a slash, whether or not the request has it.
        for (path in listOf("/c/a", "/c/", "/c")) assertEquals(200, status("GET", path), path)
        assertEquals(201, status("MKCOL", "/c/new"))
        assertEquals(403, status("MKCOL", "/new"))
        assertEquals(201, status("PUT", "/new", body = "x"))
    }

    @Test
    fun `the collection of a file does not have to match`() = limitedTest("/c/.*\\.txt") {
        files("c/a.txt", "c/a.jpg")
        assertEquals("c/a.txt", text("/c/a.txt"))
        assertEquals(201, status("PUT", "/c/b.txt", body = "x"))
        assertEquals(201, status("POST", "/c/", "Slug" to "c.txt", body = "x"))
        assertEquals(201, transfer("MOVE", "/c/b.txt", "/c/d.txt").status.value)
        assertEquals(204, status("DELETE", "/c/a.txt"))
        // Not even under another name.
        assertEquals(403, transfer("COPY", "/c/a.jpg", "/c/e.txt").status.value)
        assertEquals(403, changeBinding("BIND", "/c", "e.txt", "/c/a.jpg").status.value)
        assertEquals(403, transfer("MOVE", "/c/d.txt", "/c/d.jpg").status.value)
        assertEquals(403, status("GET", "/c/"))
        val left = directory.resolve("c").listDirectoryEntries().map { it.name }
        assertEquals(listOf("a.jpg", "c.txt", "d.txt"), left.sorted())
    }

    @Test
    fun `the answer says what is missing`() = limitedTest("/c/.*") {
        files("a", "c/a")
        assertEquals(listOf("/a" to "read"), neededPrivileges(send("GET", "/a")))
        assertEquals(listOf("/a" to "write-content"), neededPrivileges(send("PUT", "/a", "x")))
        assertEquals(listOf("/" to "bind"), neededPrivileges(send("PUT", "/new", "x")))
        assertEquals(listOf("/" to "unbind"), neededPrivileges(send("DELETE", "/a")))
    }

    @Test
    fun `a list has only the names of what is not allowed`() = limitedTest("/|/c/|.*x") {
        files("a", "x", "c/a", "c/x", "d/a", "d/x")
        val members = propfind("/", "infinity")
        assertEquals(listOf("/", "/a", "/c/", "/c/a", "/c/x", "/d/", "/x"), members.hrefs.sorted())
        val forbidden = members.hrefs.filter { members.status(it) != null }
        assertEquals(listOf("/a", "/c/a", "/d/"), forbidden.sorted())
        // This does not find out anything about the others, nor look in a collection that is not allowed.
        val everything = "<gte><prop><creationdate/></prop><literal>1970-01-01T00:00:00Z</literal></gte>"
        assertEquals(listOf("/", "/c/", "/c/x", "/x"), found(everything))
        val rows = send("GET", "/?action=rows").bodyAsText()
        assertContains(rows, "<a href=\"a\">a</a><td>-<td>-")
        assertContains(rows, "<a href=\"x\">x</a><td>1<td>")
    }

    @Test
    fun `a collection is deleted as far as that is allowed`() = limitedTest("/c/|/c/d/|.*x") {
        files("c/a", "c/x", "c/d/x", "c/e/x")
        val result = multiStatus(send("DELETE", "/c/"))
        assertEquals(listOf("/c/a", "/c/e/"), result.hrefs.sorted())
        assertEquals("HTTP/1.1 403 Forbidden", result.status("/c/a"))
        val left = directory.resolve("c").toFile().walk().filter { it.isFile }.map { it.name to it.parentFile.name }
        assertEquals(setOf("a" to "c", "x" to "e"), left.toSet())
    }

    @Test
    fun `symlinks stay where that is not allowed, which is a failure of their collection`() =
        limitedTest("/(.*/)?|/new|.*x") {
            files("new", "c/x", "d/x")
            val links = listOf("c/link1", "c/link2", "c/linkx").map { directory.resolve(it) }
            for (link in links) link.createSymbolicLinkPointingTo(Path.of("/nowhere"))
            for (request in listOf<suspend () -> HttpResponse>(
                { changeBinding("UNBIND", "/", "c") },
                { transfer("MOVE", "/new", "/c") },
                { transfer("COPY", "/new", "/c") },
                { transfer("COPY", "/d/", "/c/") },
            )) {
                val response = request()
                assertTrue(response.status.value in listOf(403, 207), "${response.status}")
                assertEquals(4, directory.resolve("c").listDirectoryEntries().size)
            }
            val result = send("DELETE", "/c/")
            assertTrue(result.status.value in listOf(403, 207), "${result.status}")
            val left = directory.resolve("c").listDirectoryEntries().map { it.name }
            assertEquals(listOf("link1", "link2"), left.sorted())
        }

    @Test
    fun `a collection with a symlink is only moved if both paths of that are allowed`() {
        for (lost in listOf("/c/d/link", "/new/d/link", "/other")) {
            for (isRebind in listOf(false, true)) limitedTest("(?!${Regex.escape(lost)}$).*") {
                files("c/d/x")
                directory.resolve("c/d/link").createSymbolicLinkPointingTo(Path.of("/nowhere"))
                val response =
                    if (isRebind) changeBinding("REBIND", "/", "new", "/c/") else transfer("MOVE", "/c/", "/new/")
                val isRefused = response.status == HttpStatusCode.Forbidden ||
                    response.status == HttpStatusCode.MultiStatus && "HTTP/1.1 403 " in response.bodyAsText()
                assertEquals(lost != "/other", isRefused, "$lost: ${response.status}")
                val left = directory.resolve(if (isRefused) "c/d" else "new/d").listDirectoryEntries().map { it.name }
                assertEquals(listOf("link", "x"), left.sorted())
                assertEquals(1, directory.listDirectoryEntries().size)
            }
        }
    }

    @Test
    fun `a lock can only be removed once some of what it covers is not allowed`() {
        for ((lost, locked) in listOf("/a" to "/a", "/c/" to "/c/", "/c/x" to "/c/")) {
            var user = User("a")
            webDavTest(user = { user }) {
                files("a", "c/x")
                val token = lockToken(locked)
                suspend fun refresh() = lock(locked, "If" to "(<$token>)", body = null).status.value
                user = User("a", paths = Regex("(?!/b$).*"))
                assertEquals(200, refresh(), locked)
                user = User("a", paths = Regex("(?!${Regex.escape(lost)}$).*"))
                assertEquals(403, refresh(), "$locked without $lost")
                assertEquals(204, unlock(locked, token).status.value)
            }
        }
    }

    @Test
    fun `a collection is copied without what cannot be read`() = limitedTest("/new/.*|/c/|.*x") {
        files("c/a", "c/x")
        assertEquals(listOf("/c/a"), multiStatus(transfer("COPY", "/c/", "/new/")).hrefs)
        assertEquals(listOf("x"), directory.resolve("new").listDirectoryEntries().map { it.name })
    }

    @Test
    fun `sync does not look in collections that are not allowed`() = limitedTest("/|/c/.*") {
        files("c/a", "d/a")
        val first = sync("/", level = "infinite")
        assertEquals(listOf("/c/", "/c/a", "/d/"), first.hrefs)
        assertEquals("HTTP/1.1 403 Forbidden", first.result.status("/d/"))
        files("c/b", "d/b")
        assertEquals(listOf("/c/b"), sync("/", first.token, "infinite").hrefs)
        assertEquals(403, status("REPORT", "/d/", body = "<sync-collection xmlns='DAV:'/>"))
    }

    @Test
    fun `another spelling of a name is no way around the limit`() = limitedTest("(?!/Secret/).*", namesRoot) {
        files("Secret/a", "b")
        for (path in listOf("/Secret/", "/SECRET/", "/secret/A")) {
            assertEquals(403, status("GET", path), path)
            assertEquals(403, status("DELETE", path), path)
        }
        assertEquals(403, status("PUT", "/secret/new", body = "x"))
        assertEquals(403, status("MKCOL", "/SECRET/new"))
        assertEquals(403, transfer("MOVE", "/b", "/secret/b").status.value)
        assertEquals(200, status("GET", "/B"))
        assertEquals("Secret/a", directory.resolve("Secret/a").readText())
    }

    @Test
    fun `principals and the files of the page are not at a path of the store`() = limitedTest("/a") {
        assertEquals(207, status("PROPFIND", "/.kdav-principals/users/"))
        assertEquals(404, status("GET", "/.kdav-listing/assets/none.css"))
    }

    @Test
    fun `the store itself refuses too`() = storeTest {
        put("x")
        directory.resolve("c").createDirectory()
        val limited = store.actingAs(User("a", paths = Regex("/")))
        val collection = path("c")
        val resource = limited.find(file)!!
        assertTrue(resource.access.isEmpty())
        assertFalse(resource.canChangePermissions)
        assertTrue(limited.find(collection)!!.canChangeMembers)
        val refused: List<suspend () -> Any?> = listOf(
            { limited.open(file) },
            { limited.members(collection) },
            { limited.membersInParts(collection) {} },
            { limited.watch(collection) {} },
            { limited.changes(collection, null, recurse = true) },
            { limited.updateProperties(file) { emptyMap() } },
            { limited.updatePermissions(file) { emptyMap() } },
            { limited.reorder(collection, emptyList()) { null } },
            { limited.unbind(file) },
        )
        for ((number, request) in refused.withIndex()) {
            assertEquals(Reason.NotPermitted, assertFailsWith<StoreException>("$number") { request() }.reason)
        }
        assertEquals(listOf("a", "c"), limited.members(ResourcePath(emptyList())).map { it.name })
    }
}
