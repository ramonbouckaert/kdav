package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.AccessRule
import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.Privilege.Bind
import io.bouckaert.kdav.Privilege.ReadContent
import io.bouckaert.kdav.Privilege.ReadProperties
import io.bouckaert.kdav.Privilege.Unbind
import io.bouckaert.kdav.Privilege.WriteAcl
import io.bouckaert.kdav.Privilege.WriteContent
import io.bouckaert.kdav.Privilege.WriteProperties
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
import io.bouckaert.kdav.userAt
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AllowedPathsTest {
    private fun limitedTest(paths: String, dataset: Path? = null, test: suspend WebDavTestScope.() -> Unit) {
        val user = userAt("a", paths)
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

    /** What a request needs to be allowed at which paths, and how to send it. */
    private class Case(vararg needed: Pair<Privilege, String>, val send: suspend WebDavTestScope.() -> HttpResponse) {
        val needed: List<Pair<Privilege, String>> =
            needed.flatMap { (privilege, paths) -> paths.split(' ').map { privilege to it } }
    }

    /** There are the files `/a`, `/b`, `/c/x`, `/c/z`, `/d/x` and `/d/y`, and the redirect `/ref`. */
    private val requests: Map<String, Case> = mapOf(
        "OPTIONS" to Case(ReadProperties to "/a") { send("OPTIONS", "/a") },
        "GET" to Case(ReadContent to "/a") { send("GET", "/a") },
        "HEAD" to Case(ReadContent to "/a") { send("HEAD", "/a") },
        "GET of a collection" to Case(ReadProperties to "/c/") { send("GET", "/c/") },
        "GET without the slash" to Case(ReadProperties to "/c/") { send("GET", "/c") },
        "GET of a member" to Case(ReadContent to "/c/x") { send("GET", "/c/x") },
        "GET of a reference" to Case(ReadProperties to "/ref") { send("GET", "/ref") },
        "PROPFIND" to Case(ReadProperties to "/") { send("PROPFIND", "/") { headers["Depth"] = "0" } },
        "REPORT" to Case(ReadProperties to "/a") { send("REPORT", "/a", "<expand-property xmlns='DAV:'/>") },
        "PUT" to Case(Bind to "/new") { send("PUT", "/new", "new") },
        "PUT over a file" to Case(WriteContent to "/a") { send("PUT", "/a", "new") },
        "PATCH" to Case(WriteContent to "/a") { update("/a") },
        "PATCH of nothing" to Case(Bind to "/new") { update("/new") },
        "POST" to Case(Bind to "/new") { send("POST", "/", "new") { headers["Slug"] = "new" } },
        "MKCOL" to Case(Bind to "/new/") { send("MKCOL", "/new") },
        "MKREDIRECTREF" to Case(Bind to "/new") { changeRedirect("MKREDIRECTREF", "/new", "/a") },
        "UPDATEREDIRECTREF" to Case(WriteProperties to "/ref") {
            changeRedirect("UPDATEREDIRECTREF", "/ref", "/b", null, toReference)
        },
        "PROPPATCH" to Case(WriteProperties to "/a") { send("PROPPATCH", "/a", patch) },
        "PROPPATCH of a collection" to Case(WriteProperties to "/c/") { send("PROPPATCH", "/c", patch) },
        "ORDERPATCH" to Case(WriteProperties to "/") { orderpatch("/", place("a", "<last/>")) },
        "ACL" to Case(WriteAcl to "/a") {
            val owner = "<principal><property><owner/></property></principal>"
            val privileges = "<privilege><read/></privilege><privilege><write/></privilege>"
            send("ACL", "/a", "<acl xmlns='DAV:'><ace>$owner<grant>$privileges</grant></ace></acl>")
        },
        "LOCK" to Case(WriteContent to "/a") { send("LOCK", "/a", lockInfo()) },
        "LOCK of nothing" to Case(Bind to "/new") { send("LOCK", "/new", lockInfo()) },
        "LOCK of a collection" to Case(WriteContent to "/d/ /d/x /d/y") { send("LOCK", "/d/", lockInfo()) },
        "DELETE" to Case(Unbind to "/a") { send("DELETE", "/a") },
        "DELETE of a collection" to Case(Unbind to "/d/ /d/x /d/y") { send("DELETE", "/d/") },
        "COPY" to Case(ReadProperties to "/a", ReadContent to "/a", Bind to "/new") {
            transfer("COPY", "/a", "/new")
        },
        "COPY over a file" to Case(
            ReadProperties to "/a", ReadContent to "/a", WriteContent to "/b", WriteProperties to "/b",
        ) { transfer("COPY", "/a", "/b") },
        "COPY of a collection" to Case(
            ReadProperties to "/c/ /c/x /c/z", ReadContent to "/c/x /c/z", Bind to "/new/ /new/x /new/z",
        ) { transfer("COPY", "/c/", "/new/") },
        "COPY over a collection" to Case(
            ReadProperties to "/c/ /c/x /c/z", ReadContent to "/c/x /c/z", WriteContent to "/d/ /d/x",
            WriteProperties to "/d/ /d/x", Bind to "/d/z", Unbind to "/d/y",
        ) { transfer("COPY", "/c/", "/d/") },
        "COPY of a file over a collection" to Case(
            ReadProperties to "/a", ReadContent to "/a", WriteContent to "/d/", WriteProperties to "/d/",
            Bind to "/d", Unbind to "/d/ /d/x /d/y",
        ) { transfer("COPY", "/a", "/d") },
        "MOVE" to Case(Unbind to "/a", Bind to "/new") { transfer("MOVE", "/a", "/new") },
        "MOVE over a file" to Case(Unbind to "/a /b", Bind to "/b") { transfer("MOVE", "/a", "/b") },
        "MOVE of a collection" to Case(Unbind to "/c/ /c/x /c/z", Bind to "/new/ /new/x /new/z") {
            transfer("MOVE", "/c/", "/new/")
        },
        "MOVE of a file over a collection" to Case(Unbind to "/a /d/ /d/x /d/y", Bind to "/d") {
            transfer("MOVE", "/a", "/d")
        },
        "BIND" to Case(ReadProperties to "/a", ReadContent to "/a", Bind to "/new") {
            changeBinding("BIND", "/", "new", "/a")
        },
        "BIND over a collection" to Case(
            ReadProperties to "/a", ReadContent to "/a", Bind to "/d", Unbind to "/d/ /d/x /d/y",
        ) { changeBinding("BIND", "/", "d", "/a") },
        "REBIND" to Case(Unbind to "/c/ /c/x /c/z", Bind to "/new/ /new/x /new/z") {
            changeBinding("REBIND", "/", "new", "/c/")
        },
        "UNBIND" to Case(Unbind to "/d/ /d/x /d/y") { changeBinding("UNBIND", "/", "d") },
    )

    private suspend fun HttpResponse.isRefused() = status == HttpStatusCode.Forbidden ||
        status == HttpStatusCode.MultiStatus && "HTTP/1.1 403 " in bodyAsText()

    /** Sends one of the [requests] as somebody who may do only what is [allowed]. */
    private fun requestTest(
        case: Case,
        allowed: List<AccessRule>,
        test: suspend WebDavTestScope.(response: HttpResponse, before: (String) -> String?) -> Unit,
    ) {
        var user: User? = null
        webDavTest(user = { user }) {
            files("a", "b", "c/x", "c/z", "d/x", "d/y")
            redirect("/ref", "/a")
            val before = case.needed.associate { (_, path) -> path to content(path) }
            user = User("a", allowed = allowed)
            test(case.send(this)) { before[it] }
        }
    }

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
    fun `a request works if exactly what it needs is allowed`() {
        for ((name, case) in requests) {
            val rules = case.needed.groupBy({ it.first }, { it.second })
                .map { (privilege, paths) ->
                    AccessRule(setOf(privilege), Regex(paths.joinToString("|") { Regex.escape(it) }))
                }
            requestTest(case, rules) { response, _ ->
                assertTrue(response.status.value < 400 && !response.isRefused(), "$name got ${response.status}")
            }
        }
    }

    @Test
    fun `a request is refused if any of what it needs is not allowed`() {
        for ((name, case) in requests) for ((privilege, path) in case.needed) {
            val rules = listOf(
                AccessRule(Privilege.entries.toSet() - privilege),
                AccessRule(setOf(privilege), Regex("(?!${Regex.escape(path)}$).*")),
            )
            requestTest(case, rules) { response, before ->
                assertTrue(response.isRefused(), "$name without $privilege for $path got ${response.status}")
                assertEquals(before(path), content(path), "$name without $privilege for $path changed it")
            }
        }
    }

    @Test
    fun `nothing gets to a path where the user may do more with it`() {
        val gained = listOf(ReadContent, ReadProperties, WriteContent, WriteProperties, WriteAcl)
        for (lost in listOf("/a", "/c/", "/c/x")) for (privilege in gained) {
            if (lost == "/c/" && privilege == ReadContent) continue // a collection has none
            val rules = listOf(
                AccessRule(Privilege.entries.toSet() - privilege),
                AccessRule(setOf(privilege), Regex("(?!${Regex.escape(lost)}$).*")),
            )
            val from = if (lost == "/a") "/a" else "/c/"
            val to = if (lost == "/a") "/new" else "/new/"
            val ways = mutableMapOf<String, suspend WebDavTestScope.() -> HttpResponse>(
                "MOVE" to { transfer("MOVE", from, to) },
                "REBIND" to { changeBinding("REBIND", "/", "new", from) },
            )
            if (from == "/a") ways["BIND"] = { changeBinding("BIND", "/", "new", from) }
            for ((name, send) in ways) webDavTest(user = { User("a", allowed = rules) }) {
                files("a", "c/x")
                assertTrue(send().isRefused(), "$name without $privilege for $lost")
                assertFalse(directory.resolve("new").exists(), "$name without $privilege for $lost")
            }
        }
    }

    @Test
    fun `something can get to a path where the user may do less with it`() {
        val reading = AccessRule(setOf(ReadContent, ReadProperties), Regex("(?!/new).*"))
        val rules = listOf(AccessRule(setOf(Bind, Unbind)), reading)
        for (method in listOf("MOVE", "BIND")) webDavTest(user = { User("a", allowed = rules) }) {
            files("a")
            val response =
                if (method == "BIND") changeBinding("BIND", "/", "new", "/a") else transfer("MOVE", "/a", "/new")
            assertEquals(201, response.status.value, method)
            assertEquals(403, status("GET", "/new"), method)
        }
    }

    @Test
    fun `each rule adds something`() {
        val rules = listOf(
            AccessRule(setOf(ReadProperties), Regex("/|/c/")),
            AccessRule(setOf(ReadContent, Bind), Regex("/c/.*x")),
            AccessRule(setOf(Unbind), Regex("/c/.*y")),
        )
        webDavTest(user = { User("a", allowed = rules) }) {
            files("c/y", "c/z")
            assertEquals(201, status("PUT", "/c/x", body = "x"))
            assertEquals("x", text("/c/x"))
            for (path in listOf("/c/x", "/c/z")) assertEquals(403, status("DELETE", path), path)
            for (path in listOf("/c/y", "/c/z")) assertEquals(403, status("GET", path), path)
            assertEquals(204, status("DELETE", "/c/y"))
            assertEquals(403, status("PUT", "/c/y", body = "y"))
            // The page offers what is possible for some names.
            assertContains(text("/c/"), " data-can=\"add remove\"")
        }
    }

    @Test
    fun `a page offers only what can be possible in its folder`() {
        val rules = listOf(AccessRule(setOf(ReadProperties)), AccessRule(setOf(Bind), Regex("/c/|/c/.*x")))
        webDavTest(user = { User("a", allowed = rules) }) {
            files("c/d/a", "e/a")
            for (path in listOf("/c/", "/c/d/")) assertContains(text(path), " data-can=\"add\"")
            assertContains(text("/e/"), " data-can=\"\"")
        }
    }

    @Test
    fun `whoever may only list sees everything but content`() {
        webDavTest(user = { User("a", allowed = listOf(AccessRule(setOf(ReadProperties)))) }) {
            files("a", "c/x")
            val members = propfind("/", "infinity")
            assertEquals(listOf("/", "/a", "/c/", "/c/x"), members.hrefs.sorted())
            for (path in members.hrefs) assertNull(members.status(path), path)
            assertContains(send("PROPFIND", "/c/x").bodyAsText(), "<D:getcontentlength>3</D:getcontentlength>")
            assertContains(text("/?action=rows"), "<a href=\"a\">a</a><td>1<td>")
            assertEquals(listOf("/c/x"), found("<eq><prop><getcontentlength/></prop><literal>3</literal></eq>"))
            for (path in listOf("/a", "/c/x", "/missing")) {
                for (method in listOf("GET", "HEAD")) assertEquals(403, status(method, path), "$method $path")
            }
            assertEquals(403, status("GET", "/a", "Range" to "bytes=0-0"))
            assertEquals(listOf("/a" to "read"), neededPrivileges(send("GET", "/a")))
        }
    }

    @Test
    fun `whoever may only read content has to know where it is`() {
        webDavTest(user = { User("a", allowed = listOf(AccessRule(setOf(ReadContent)))) }) {
            files("a", "c/x")
            assertEquals("c/x", text("/c/x"))
            for (path in listOf("/", "/c/")) {
                for (method in listOf("GET", "PROPFIND", "REPORT", "SEARCH")) {
                    assertEquals(403, status(method, path), "$method $path")
                }
            }
            assertEquals(403, status("PROPFIND", "/a"))
        }
    }

    @Test
    fun `an empty collection can get to where files can be read`() {
        val rules = listOf(
            AccessRule(Privilege.entries.toSet() - ReadContent), AccessRule(setOf(ReadContent), Regex("/new/.*")),
        )
        webDavTest(user = { User("a", allowed = rules) }) {
            files("c/x")
            directory.resolve("d").createDirectory()
            assertTrue(transfer("MOVE", "/c/", "/new/").isRefused())
            assertEquals(201, transfer("MOVE", "/d/", "/new/").status.value)
        }
    }

    @Test
    fun `without any rule nothing is allowed`() = webDavTest(user = { User("a", allowed = emptyList()) }) {
        files("a")
        for ((method, path) in listOf("GET" to "/", "GET" to "/a", "PUT" to "/a", "PUT" to "/b", "DELETE" to "/a")) {
            assertEquals(403, status(method, path, body = if (method == "PUT") "x" else null), "$method $path")
        }
        assertEquals("a", directory.resolve("a").readText())
    }

    @Test
    fun `privileges are reported as they are at the path`() {
        val rules = listOf(
            AccessRule(setOf(ReadProperties)),
            AccessRule(setOf(ReadContent), Regex("/[abc]")),
            AccessRule(setOf(WriteContent, WriteProperties, Bind, Unbind), Regex("/|/a")),
            AccessRule(setOf(WriteAcl), Regex("/b")),
        )
        webDavTest(user = { User("a", allowed = rules) }) {
            files("a", "b", "c", "d")
            val body = "<propfind xmlns='DAV:'><prop><current-user-privilege-set/></prop></propfind>"
            suspend fun privileges(path: String) = Regex("<D:privilege><D:([a-z-]*)/>")
                .findAll(send("PROPFIND", path, body) { headers["Depth"] = "0" }.bodyAsText())
                .map { it.groupValues[1] }.toList()
            val expected = mapOf(
                "/" to listOf("read", "write"), "/a" to listOf("read", "write"), "/b" to listOf("read", "write-acl"),
                "/c" to listOf("read"), "/d" to emptyList(), // only a part of it
            )
            assertEquals(expected, expected.mapValues { privileges(it.key) })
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
                val isRefused = response.isRefused()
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
                user = userAt("a", "(?!/b$).*")
                assertEquals(200, refresh(), locked)
                user = userAt("a", "(?!${Regex.escape(lost)}$).*")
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
        val limited = store.actingAs(userAt("a", "/"))
        val collection = path("c")
        val resource = limited.find(file)!!
        assertTrue(resource.allowed.isEmpty())
        assertTrue(limited.find(collection)!!.allowed.isEmpty())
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
        // Whoever may only add a path must not use that to give others a file that they cannot read themselves.
        val adding = store.actingAs(User("a", allowed = listOf(AccessRule(setOf(Bind)))))
        val refusal = assertFailsWith<StoreException> { adding.bind(file, path("new")) { _, _ -> } }
        assertEquals(Reason.NotPermitted, refusal.reason)
        val listing = store.actingAs(User("a", allowed = listOf(AccessRule(setOf(ReadProperties, Bind)))))
        for (request in listOf<suspend () -> Any?>(
            { listing.open(file) },
            { listing.bind(file, path("new")) { _, _ -> } },
            { listing.copy(file, path("new"), recurse = true) { _, _ -> } },
        )) assertEquals(Reason.NotPermitted, assertFailsWith<StoreException> { request() }.reason)
    }
}
