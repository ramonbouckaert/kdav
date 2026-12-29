package io.bouckaert.kdav.server

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Each user of kdav has the file permissions of their own Linux user, because the kernel checks them. */
class LinuxUsersTest {
    private fun send(
        user: String,
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String = "",
    ) = server.send(method, path, user, "secret", *headers, body = body)

    private fun status(
        user: String,
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String = "",
    ) = send(user, method, path, *headers, body = body).statusCode()

    /** A directory that belongs to the user running the tests, who is root as far as the server can tell. */
    private fun directory(name: String, permissions: String): Path = server.directory.resolve(name).createDirectory()
        .also { Files.setPosixFilePermissions(it, PosixFilePermissions.fromString(permissions)) }

    private fun owner(path: String) = Files.getAttribute(server.directory.resolve(path), "unix:uid") as Int

    private val lockInfo = "<lockinfo xmlns='DAV:'><lockscope><exclusive/></lockscope>" +
        "<locktype><write/></locktype></lockinfo>"

    @AfterEach
    fun deleteEverything() {
        // Only its owner can empty a directory, so the server has to do that.
        for (user in listOf("alice", "bob")) {
            for (path in server.directory.listDirectoryEntries()) send(user, "DELETE", "/${path.fileName}")
        }
        for (path in server.directory.listDirectoryEntries()) path.toFile().deleteRecursively()
    }

    @Test
    fun `what a user creates belongs to their Linux user`() {
        for (user in listOf("alice", "bob")) {
            assertEquals(201, status(user, "PUT", "/$user-put", body = "x"))
            assertEquals(201, status(user, "MKCOL", "/$user-mkcol"))
            assertEquals(201, status(user, "POST", "/", "Slug" to "$user-post", body = "x"))
            assertEquals(201, status(user, "LOCK", "/$user-lock", body = lockInfo))
            assertEquals(201, status(user, "COPY", "/$user-put", "Destination" to "/$user-copy"))
        }
        val created = listOf("put", "mkcol", "post", "lock", "copy")
        val (alice, bob) = listOf("alice", "bob").map { user -> created.map { owner("$user-$it") }.toSet().single() }
        assertNotEquals(alice, bob)
        assertFalse(owner(".") in setOf(alice, bob))
    }

    @Test
    fun `reports of changes are not offered if the server may not make snapshots`() {
        // ZFS allows none in the user namespace that these tests run the server in.
        val body = "<propfind xmlns='DAV:'><prop><supported-report-set/><sync-token/></prop></propfind>"
        val found = send("alice", "PROPFIND", "/", "Depth" to "0", body = body).body()
        assertContains(found, "expand-property")
        assertFalse("sync-collection" in found)
        assertContains(found.substringAfter("200 OK"), "sync-token")
        val report = "<sync-collection xmlns='DAV:'><sync-token/><sync-level>1</sync-level><prop/></sync-collection>"
        val response = send("alice", "REPORT", "/", body = report)
        assertEquals(403, response.statusCode())
        assertContains(response.body(), "supported-report")
    }

    @Test
    fun `users can watch only the directories that their Linux user can read`() {
        for (user in listOf("alice", "bob")) {
            assertEquals(201, status(user, "MKCOL", "/$user"))
            server.chmod("700", user)
        }
        // Whoever comes first must not be who the server watches all directories as.
        for ((user, other) in listOf("alice" to "bob", "bob" to "alice")) {
            assertEquals(403, status(user, "GET", "/$other/?action=watch"))
            server.watch("/$user/", user, "secret") { events ->
                assertEquals(201, status(user, "PUT", "/$user/a", body = "x"))
                assertEquals("data: changed", events.first { it.isNotEmpty() && it != ":" })
            }
        }
    }

    @Test
    fun `a user cannot read what their Linux user cannot`() {
        directory("private", "rwx------").resolve("a").writeText("secret")
        val file = server.directory.resolve("file").apply { writeText("secret") }
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
        for (path in listOf("/private/a", "/file")) {
            assertEquals(403, status("alice", "GET", path), path)
            assertEquals(403, status("alice", "COPY", path, "Destination" to "/copy"), path)
        }
        assertEquals(403, status("alice", "PROPFIND", "/private/", "Depth" to "1"))
        val listing = send("alice", "PROPFIND", "/", "Depth" to "infinity").body()
        assertContains(listing, "<D:href>/private/</D:href>")
        assertFalse("/private/a" in listing)
    }

    @Test
    fun `a user cannot change what their Linux user cannot`() {
        assertEquals(201, status("alice", "MKCOL", "/c"))
        assertEquals(201, status("alice", "PUT", "/c/a", body = "alice"))
        val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"
        assertEquals("alice", send("bob", "GET", "/c/a").body())
        assertEquals(403, status("bob", "PUT", "/c/a", body = "bob"))
        assertEquals(403, status("bob", "PUT", "/c/new", body = "bob"))
        assertEquals(403, status("bob", "POST", "/c/", body = "bob"))
        assertEquals(403, status("bob", "MKCOL", "/c/new"))
        assertEquals(403, status("bob", "DELETE", "/c/a"))
        assertEquals(403, status("bob", "MOVE", "/c/a", "Destination" to "/a"))
        assertEquals(403, status("bob", "LOCK", "/c/a", body = lockInfo))
        assertEquals(403, status("bob", "PROPPATCH", "/c/a", body = patch))
        assertEquals(403, status("bob", "ACL", "/c/a", body = "<acl xmlns='DAV:'/>"))
        assertEquals("alice", server.directory.resolve("c/a").readText())
        assertEquals(1, server.directory.resolve("c").listDirectoryEntries().size)
    }

    @Test
    fun `an upload leaves nothing behind if the user loses the permission for it`() {
        assertEquals(201, status("alice", "MKCOL", "/c"))
        server.chmod("777", "c")
        val collection = server.directory.resolve("c")
        val status = server.upload("/c/a", "bob", "secret") {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (collection.listDirectoryEntries().isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals(1, collection.listDirectoryEntries().size)
            server.chmod("755", "c")
        }
        assertEquals(403, status)
        assertEquals(emptyList(), collection.listDirectoryEntries())
    }

    @Test
    fun `what was left behind is deleted whoever it belongs to`() {
        assertEquals(201, status("alice", "MKCOL", "/c"))
        // Only bob can empty this, and only alice can delete it then.
        server.runAsRoot("mkdir", "-p", "c/.kdav-upload-1/d", "c/.kdav-replaced-2")
        server.runAsRoot("touch", "c/.kdav-upload-1/a", "c/.kdav-upload-1/d/a")
        server.runAsRoot("chown", "-R", "bin:bin", "c/.kdav-upload-1")
        server.keepHouseAhead()
        val left = server.directory.resolve("c").listDirectoryEntries().map { it.name }
        assertEquals(listOf(".kdav-replaced-2"), left)
    }

    /** What is recorded about such a lock can only be changed as the user, but it does not count in another place. */
    @Test
    fun `a folder can be moved with a lock on something that its owner cannot reach anymore`() {
        for (path in listOf("/from", "/from/c")) {
            assertEquals(201, status("alice", "MKCOL", path))
            server.chmod("777", path.drop(1))
        }
        assertEquals(201, status("bob", "PUT", "/from/c/a", body = "bob"))
        val token = send("bob", "LOCK", "/from/c/a", body = lockInfo).headers().firstValue("Lock-Token").get()
        server.chmod("700", "from/c")
        assertEquals(207, status("bob", "MOVE", "/from/", "Destination" to "/to/"))
        val condition = "If" to "($token) (Not <DAV:no-lock>)" // the folder itself has no lock
        assertEquals(201, status("bob", "MOVE", "/from/", "Destination" to "/to/", condition))
        assertEquals(404, status("bob", "PROPFIND", "/from/"))
        assertEquals("bob", send("alice", "GET", "/to/c/a").body())
    }

    @Test
    fun `nothing is deleted for a move that is not allowed`() {
        assertEquals(201, status("alice", "MKCOL", "/from"))
        assertEquals(201, status("alice", "MKCOL", "/from/c"))
        assertEquals(201, status("bob", "MKCOL", "/to"))
        assertEquals(201, status("bob", "PUT", "/to/a", body = "bob"))
        assertEquals(403, status("bob", "MOVE", "/from/c/", "Destination" to "/to/"))
        assertEquals("bob", send("bob", "GET", "/to/a").body())
        assertEquals(201, status("alice", "MOVE", "/from/c/", "Destination" to "/from/d/"))
    }

    @Test
    fun `nothing is deleted for a move that a sticky directory does not allow`() {
        directory("shared", "rwxrwxrwx")
        server.chmod("1777", "shared") // like /tmp
        assertEquals(201, status("alice", "PUT", "/shared/a", body = "alice"))
        assertEquals(201, status("alice", "MKCOL", "/shared/c"))
        assertEquals(201, status("alice", "PUT", "/shared/c/a", body = "alice"))
        server.chmod("777", "shared/c")
        assertEquals(201, status("bob", "MKCOL", "/to"))
        assertEquals(201, status("bob", "PUT", "/to/a", body = "bob"))
        assertEquals(403, status("bob", "MOVE", "/shared/a", "Destination" to "/to/"))
        assertEquals(403, status("bob", "MOVE", "/to/", "Destination" to "/shared/c/"))
        assertEquals("bob", send("bob", "GET", "/to/a").body())
        assertEquals("alice", send("bob", "GET", "/shared/c/a").body())
        assertEquals(201, status("alice", "MOVE", "/shared/a", "Destination" to "/shared/b"))
        assertEquals(204, status("alice", "MOVE", "/shared/b", "Destination" to "/shared/c/"))
    }

    @Test
    fun `the owner of a sticky directory can move and delete what others put there`() {
        assertEquals(201, status("alice", "MKCOL", "/shared"))
        server.chmod("1777", "shared")
        for (path in listOf("/shared/a", "/shared/b")) assertEquals(201, status("bob", "PUT", path, body = "bob"))
        assertEquals(201, status("alice", "MOVE", "/shared/a", "Destination" to "/shared/c"))
        assertEquals(204, status("alice", "DELETE", "/shared/c"))
        assertEquals(204, status("bob", "DELETE", "/shared/b"))
    }

    @Test
    fun `locks count even where a user cannot see them`() {
        assertEquals(201, status("alice", "MKCOL", "/drop"))
        server.chmod("733", "drop") // others can add to it, but not read it
        val lock = send("alice", "LOCK", "/drop/", body = lockInfo)
        assertEquals(200, lock.statusCode())
        assertContains(lock.body(), "locktoken")
        val token = lock.headers().firstValue("Lock-Token").get()
        assertEquals(423, status("bob", "PUT", "/drop/a", body = "bob"))
        assertEquals(423, status("bob", "PUT", "/drop/a", "If" to "</drop/> ($token)", body = "bob"))
        assertEquals(201, status("alice", "PUT", "/drop/a", "If" to "</drop/> ($token)", body = "alice"))
        assertEquals(204, status("alice", "UNLOCK", "/drop/", "Lock-Token" to token))
        assertEquals(201, status("bob", "PUT", "/drop/b", body = "bob"))
    }

    private fun changeBinding(user: String, method: String, collection: String, segment: String, href: String? = null) =
        method.lowercase().let { root ->
            val content = "<segment>$segment</segment>" + if (href == null) "" else "<href>$href</href>"
            status(user, method, collection, body = "<$root xmlns='DAV:'>$content</$root>")
        }

    @Test
    fun `a lock counts at another path even if a user cannot see where it was taken out`() {
        assertEquals(201, status("alice", "MKCOL", "/private"))
        directory("shared", "rwxrwxrwx")
        for (name in listOf("file", "member")) {
            assertEquals(201, status("alice", "PUT", "/private/$name", body = "alice"))
            assertEquals(201, changeBinding("alice", "BIND", "/shared/", name, "/private/$name"))
            server.chmod("666", "shared/$name")
        }
        server.chmod("700", "private")
        val locks = mapOf("file" to "/private/file", "member" to "/private/").mapValues { (_, path) ->
            val headers = if (path == "/private/") arrayOf("Depth" to "infinity") else emptyArray()
            val lock = send("alice", "LOCK", path, *headers, body = lockInfo)
            assertEquals(200, lock.statusCode())
            val token = lock.headers().firstValue("Lock-Token").get()
            for (name in listOf("file", "member")) {
                assertEquals("alice", send("bob", "GET", "/shared/$name").body())
                val isLocked = path.endsWith(name) || path == "/private/"
                assertEquals(if (isLocked) 423 else 204, status("bob", "PUT", "/shared/$name", body = "alice"), path)
            }
            assertEquals(207, status("bob", "PROPFIND", "/shared/", "Depth" to "1"))
            assertEquals(204, status("alice", "UNLOCK", path, "Lock-Token" to token))
        }
        assertEquals(2, locks.size)
        assertEquals(204, status("bob", "PUT", "/shared/file", body = "bob"))
        assertEquals("bob", send("alice", "GET", "/private/file").body())
    }

    @Test
    fun `changes to bindings need the permission of the Linux user and happen entirely or not at all`() {
        for (user in listOf("alice", "bob")) {
            assertEquals(201, status(user, "MKCOL", "/$user"))
            assertEquals(201, status(user, "PUT", "/$user/a", body = user))
        }
        assertEquals(403, changeBinding("bob", "BIND", "/alice/", "b", "/bob/a"))
        assertEquals(403, changeBinding("bob", "BIND", "/alice/", "a", "/bob/a"))
        assertEquals(403, changeBinding("bob", "REBIND", "/alice/", "b", "/bob/a"))
        assertEquals(403, changeBinding("bob", "REBIND", "/bob/", "b", "/alice/a"))
        assertEquals(403, changeBinding("bob", "UNBIND", "/alice/", "a"))

        // Bob can delete some of this, but not what is in alice's collection.
        server.chmod("777", "bob")
        assertEquals(201, status("alice", "MKCOL", "/bob/c"))
        assertEquals(201, status("alice", "PUT", "/bob/c/a", body = "alice"))
        assertEquals(201, status("bob", "PUT", "/b", body = "bob"))
        assertEquals(403, changeBinding("bob", "UNBIND", "/", "bob"))
        assertEquals(403, changeBinding("bob", "BIND", "/", "bob", "/b"))
        assertEquals(403, changeBinding("bob", "REBIND", "/", "bob", "/b"))
        assertEquals("bob", send("bob", "GET", "/bob/a").body())
        assertEquals("alice", send("bob", "GET", "/bob/c/a").body())
        assertEquals(204, changeBinding("alice", "UNBIND", "/bob/", "c"))
        assertEquals(204, changeBinding("bob", "REBIND", "/", "bob", "/b"))
        assertEquals("bob", send("bob", "GET", "/bob").body())
    }

    @Test
    fun `COPY does not overwrite another user's file`() {
        directory("shared", "rwxrwxrwx")
        assertEquals(201, status("alice", "PUT", "/shared/a", body = "alice"))
        assertEquals(201, status("bob", "PUT", "/b", body = "bob"))
        assertEquals(403, status("bob", "COPY", "/b", "Destination" to "/shared/a"))
        assertEquals("alice", send("bob", "GET", "/shared/a").body())
        server.chmod("666", "shared/a")
        val owner = owner("shared/a")
        assertEquals(204, status("bob", "COPY", "/b", "Destination" to "/shared/a"))
        assertEquals("bob", send("alice", "GET", "/shared/a").body())
        assertEquals(owner, owner("shared/a"))
    }

    @Test
    fun `redirects follow the permissions of their files`() {
        assertEquals(201, status("alice", "MKCOL", "/alice"))
        fun change(user: String, method: String, path: String): Int {
            val root = method.lowercase()
            val body = "<$root xmlns='DAV:'><reftarget><href>$user</href></reftarget></$root>"
            return status(user, method, path, "Apply-To-Redirect-Ref" to "T", body = body)
        }
        assertEquals(403, change("bob", "MKREDIRECTREF", "/alice/ref"))
        assertEquals(201, change("alice", "MKREDIRECTREF", "/alice/ref"))
        assertEquals(403, change("bob", "UPDATEREDIRECTREF", "/alice/ref"))
        val response = send("bob", "GET", "/alice/ref")
        assertEquals(302, response.statusCode())
        // The server's configuration says that there is an HTTPS proxy.
        val location = response.headers().firstValue("Location").get()
        assertTrue(location.startsWith("https://") && location.endsWith("/alice/alice"), location)

        server.chmod("600", "alice/ref")
        assertEquals(403, status("bob", "GET", "/alice/ref"))
        assertEquals(302, status("alice", "GET", "/alice/ref"))
    }

    @Test
    fun `users can find out who they are`() {
        val body = "<propfind xmlns='DAV:'><prop><current-user-principal/><displayname/></prop></propfind>"
        fun principal(user: String) = Regex("<D:current-user-principal><D:href>([^<]*)</D:href>")
            .find(send(user, "PROPFIND", "/", "Depth" to "0", body = body).body())!!.groupValues[1]
        assertEquals("/.kdav-principals/users/1", principal("alice"))
        assertEquals("/.kdav-principals/users/2", principal("bob"))
        assertEquals(principal("alice"), principal("reader")) // has the same Linux user
        val self = send("alice", "PROPFIND", principal("alice"), "Depth" to "0", body = body).body()
        assertContains(self, "<D:displayname>daemon</D:displayname>")
        // They can find each other too, to give each other access.
        val other = send("bob", "PROPFIND", principal("alice"), "Depth" to "0", body = body).body()
        assertContains(other, "<D:displayname>daemon</D:displayname>")
        assertContains(other, "<D:current-user-principal><D:href>${principal("bob")}<")
    }

    private val aliceUrl = "/.kdav-principals/users/1"
    private val bobUrl = "/.kdav-principals/users/2"

    private fun acl(user: String, path: String, vararg grants: Pair<String, String>): Int {
        val aces = grants.joinToString("") { (principal, privileges) ->
            val content = if ('/' in principal) "<href>$principal</href>" else "<property><$principal/></property>"
            val granted = privileges.split(' ').joinToString("") { "<privilege><$it/></privilege>" }
            "<ace><principal>$content</principal><grant>$granted</grant></ace>"
        }
        return status(user, "ACL", path, body = "<acl xmlns='DAV:'>$aces</acl>")
    }

    @Test
    fun `a file can be shared with another user`() {
        assertEquals(201, status("alice", "MKCOL", "/c"))
        assertEquals(201, status("alice", "PUT", "/c/a", body = "alice"))
        val patch = "<propertyupdate xmlns='DAV:'><set><prop><x xmlns='urn:e'>1</x></prop></set></propertyupdate>"
        assertEquals(207, status("alice", "PROPPATCH", "/c/a", body = patch))
        assertEquals(200, acl("alice", "/c/a", "owner" to "read write"))
        val refused = send("bob", "GET", "/c/a")
        assertEquals(403, refused.statusCode())
        val needed = "<D:href>/c/a</D:href><D:privilege><D:read/></D:privilege>"
        assertContains(refused.body(), "<D:need-privileges><D:resource>$needed</D:resource></D:need-privileges>")

        assertEquals(200, acl("alice", "/c/a", "owner" to "read write", bobUrl to "read"))
        assertEquals("alice", send("bob", "GET", "/c/a").body())
        assertEquals(403, status("bob", "PUT", "/c/a", body = "bob"))
        assertEquals(403, acl("bob", "/c/a", bobUrl to "read write"))

        // He still cannot add to the collection, so these cannot replace the file with a new one.
        assertEquals(200, acl("alice", "/c/a", "owner" to "read write", bobUrl to "read write"))
        val owner = owner("c/a")
        assertEquals(204, status("bob", "PUT", "/c/a", body = "bob"))
        assertEquals("bob", send("alice", "GET", "/c/a").body())
        assertEquals(201, status("bob", "PUT", "/b", body = "copy"))
        assertEquals(204, status("bob", "COPY", "/b", "Destination" to "/c/a"))
        assertEquals("copy", send("alice", "GET", "/c/a").body())
        assertEquals(owner, owner("c/a"))
        assertEquals(403, status("bob", "PUT", "/c/new", body = "bob"))
        assertEquals(403, status("bob", "DELETE", "/c/a"))
        assertEquals("copy", send("bob", "GET", "/c/a").body())
        val lock = send("bob", "LOCK", "/c/a", body = lockInfo)
        assertEquals(200, lock.statusCode())
        val token = lock.headers().firstValue("Lock-Token").get()
        val unlock = send("alice", "UNLOCK", "/c/a", "Lock-Token" to token)
        assertEquals(403, unlock.statusCode())
        assertContains(unlock.body(), "<D:href>/c/a</D:href><D:privilege><D:unlock/></D:privilege>")
        assertEquals(204, status("bob", "UNLOCK", "/c/a", "Lock-Token" to token))
    }

    @Test
    fun `a user can write to a file that they cannot read`() {
        assertEquals(201, status("alice", "MKCOL", "/c"))
        assertEquals(201, status("alice", "PUT", "/c/a", body = "alice"))
        fun patch(name: String) =
            "<propertyupdate xmlns='DAV:'><set><prop><$name xmlns='urn:e'>1</$name></prop></set></propertyupdate>"
        assertEquals(207, status("alice", "PROPPATCH", "/c/a", body = patch("mine")))
        assertEquals(200, acl("alice", "/c/a", "owner" to "read write", bobUrl to "write"))
        assertEquals(403, status("bob", "GET", "/c/a"))
        assertEquals(403, status("bob", "PROPFIND", "/c/a"))
        assertEquals(204, status("bob", "PUT", "/c/a", body = "bob"))
        assertEquals(207, status("bob", "PROPPATCH", "/c/a", body = patch("yours")))
        assertEquals("bob", send("alice", "GET", "/c/a").body())
        val properties = send("alice", "PROPFIND", "/c/a").body()
        for (name in listOf("mine", "yours")) assertContains(properties, "<$name xmlns=\"urn:e\">1<")
    }

    @Test
    fun `only the owner of a file can set its modification time`() {
        fun modified() = Files.getLastModifiedTime(server.directory.resolve("c/a")).to(TimeUnit.SECONDS)
        fun patch(name: String, value: String) = "<propertyupdate xmlns='DAV:' xmlns:Z='urn:schemas-microsoft-com:'>" +
            "<set><prop><$name>$value</$name></prop></set></propertyupdate>"

        val header = "X-OC-Mtime" to "1700000000"
        val windows = patch("Z:Win32LastModifiedTime", "Tue, 14 Nov 2023 22:13:20 GMT")
        assertEquals(201, status("alice", "MKCOL", "/c"))
        val own = send("alice", "PUT", "/c/a", header, body = "alice")
        assertEquals("accepted", own.headers().firstValue(header.first).get())
        assertEquals(1_700_000_000, modified())
        assertEquals(200, acl("alice", "/c/a", "owner" to "read write", bobUrl to "read write"))

        // Linux does not allow this, but bob may change the file.
        val other = send("bob", "PUT", "/c/a", header, body = "bob")
        assertEquals(204, other.statusCode())
        assertTrue(other.headers().firstValue(header.first).isEmpty)
        val time = modified()
        assertTrue(time > 1_700_000_000)
        val answer = send("bob", "PROPPATCH", "/c/a", body = patch("lastmodified", "1700000000"))
        assertContains(answer.body(), "HTTP/1.1 403")
        // Windows does not have to know that it only stored this.
        assertContains(send("bob", "PROPPATCH", "/c/a", body = windows).body(), "HTTP/1.1 200")
        assertEquals(time, modified())
        assertContains(send("alice", "PROPPATCH", "/c/a", body = windows).body(), "HTTP/1.1 200")
        assertEquals(1_700_000_000, modified())
    }

    @Test
    fun `only the owner of a file can make it executable`() {
        fun patch(value: String) = "<propertyupdate xmlns='DAV:'><set><prop>" +
            "<executable xmlns='http://apache.org/dav/props/'>$value</executable></prop></set></propertyupdate>"

        fun mode() = PosixFilePermissions.toString(Files.getPosixFilePermissions(server.directory.resolve("c/a")))
        assertEquals(201, status("alice", "MKCOL", "/c"))
        assertEquals(201, status("alice", "PUT", "/c/a", body = "alice"))
        assertEquals(200, acl("alice", "/c/a", "owner" to "read write", bobUrl to "read write"))
        assertContains(send("bob", "PROPPATCH", "/c/a", body = patch("T")).body(), "HTTP/1.1 403")
        assertEquals("rw-rw----", mode())
        assertContains(send("alice", "PROPPATCH", "/c/a", body = patch("T")).body(), "HTTP/1.1 200")
        assertEquals("rwxrwx---", mode())

        // A copy belongs to whoever makes it, but copying over a file does not change whose it is.
        assertEquals(201, status("bob", "COPY", "/c/a", "Destination" to "/b"))
        assertTrue(Files.isExecutable(server.directory.resolve("b")))
        assertEquals(201, status("bob", "PUT", "/plain", body = "bob"))
        assertEquals(204, status("bob", "COPY", "/plain", "Destination" to "/c/a"))
        assertEquals("bob", send("alice", "GET", "/c/a").body())
        assertEquals("rwxrwx---", mode())
    }

    @Test
    fun `everything created in a shared folder is shared too`() {
        assertEquals(201, status("alice", "MKCOL", "/c"))
        assertEquals(201, status("alice", "PUT", "/c/old", body = "alice"))
        assertEquals(200, acl("alice", "/c/old", "owner" to "read write"))
        assertEquals(200, acl("alice", "/c/", "owner" to "read write", bobUrl to "read write"))
        val users = listOf("alice", "bob")
        for (user in users) {
            val other = (users - user).single()
            assertEquals(201, status(user, "PUT", "/c/$user-put", body = user))
            assertEquals(201, status(user, "POST", "/c/", "Slug" to "$user-post", body = user))
            assertEquals(201, status(user, "COPY", "/c/$user-put", "Destination" to "/c/$user-copy"))
            assertEquals(201, status(user, "MKCOL", "/c/$user-c"))
            assertEquals(201, status(user, "PUT", "/c/$user-c/a", body = user))
            for (name in listOf("put", "post", "copy", "c/a")) {
                val path = "/c/$user-$name"
                assertEquals(user, send(other, "GET", path).body(), path)
                assertEquals(204, status(other, "PUT", path, body = other), path)
                assertEquals(other, send(user, "GET", path).body(), path)
            }
            assertEquals(201, status(other, "PUT", "/c/$user-c/b", body = other))
            assertEquals(204, status(other, "DELETE", "/c/$user-c/"))
        }
        // What was there keeps its own permissions, but is not safe from being deleted.
        assertEquals(403, status("bob", "GET", "/c/old"))
        assertEquals(204, status("bob", "DELETE", "/c/old"))
        // Nobody else gets anything.
        val body = "<propfind xmlns='DAV:'><prop><acl/></prop></propfind>"
        val aces = send("alice", "PROPFIND", "/c/bob-put", body = body).body()
        assertFalse("<D:all/>" in aces)
        assertContains(aces, "<D:href>$aliceUrl</D:href>")
    }

    @Test
    fun `privileges that Linux does not have either are reported`() {
        directory("shared", "rwxrwxrwx")
        server.chmod("1777", "shared")
        assertEquals(201, status("alice", "PUT", "/shared/a", body = "alice"))
        val needed = "<D:href>/shared/</D:href><D:privilege><D:unbind/></D:privilege>"
        for (method in listOf("DELETE", "MOVE")) {
            val response = send("bob", method, "/shared/a", "Destination" to "/shared/b")
            assertEquals(403, response.statusCode())
            assertContains(response.body(), needed, message = method)
        }
        // Bob may add to the directory, but Linux does not let him link a file that he may only read.
        val body = "<bind xmlns='DAV:'><segment>b</segment><href>/shared/a</href></bind>"
        val response = send("bob", "BIND", "/shared/", body = body)
        assertEquals(403, response.statusCode())
        val access = "<D:href>/shared/a</D:href><D:privilege><D:write-content/></D:privilege>"
        assertContains(response.body(), access)
        assertEquals("alice", send("bob", "GET", "/shared/a").body())
    }

    @Test
    fun `a user who may only read cannot give others access`() {
        assertEquals(201, status("alice", "PUT", "/a", body = "x"))
        val response = send("reader", "ACL", "/a", body = "<acl xmlns='DAV:'/>")
        assertEquals(403, response.statusCode())
        assertContains(response.body(), "<D:write-acl/>")
        val current = "<propfind xmlns='DAV:'><prop><current-user-privilege-set/></prop></propfind>"
        fun privileges(user: String) = Regex("<D:privilege><D:([a-z-]*)/>")
            .findAll(send(user, "PROPFIND", "/a", body = current).body()).map { it.groupValues[1] }.toList()
        assertEquals(listOf("read"), privileges("reader"))
        assertEquals(listOf("read", "write", "write-acl"), privileges("alice"))
        assertEquals(listOf("read"), privileges("bob"))
    }

    @Test
    fun `restrictions apply on top of file permissions`() {
        assertEquals(201, status("alice", "PUT", "/a", body = "x"))
        assertEquals("x", send("reader", "GET", "/a").body()) // has the same Linux user as alice
        assertEquals(403, status("reader", "PUT", "/a", body = "y"))
        assertEquals(403, status("reader", "PUT", "/b", body = "y"))
        assertEquals(403, status("reader", "DELETE", "/a"))
    }

    @Test
    fun `users do not get mixed up when they are busy at the same time`() {
        directory("private", "rwx------").resolve("a").writeText("secret")
        val users = mapOf("alice" to "alice-", "bob" to "bob-")
        Executors.newFixedThreadPool(16).use { pool ->
            val results = (1..600).map { i ->
                pool.submit(
                    Callable {
                        val user = if (i % 2 == 0) "alice" else "bob"
                        val path = "/${users[user]}$i"
                        // Big enough to arrive in pieces, so that the server has to wait for the rest.
                        val statuses = listOf(
                            status(user, "PUT", path, body = "$user ".repeat(20_000)),
                            status(user, "GET", "/private/a"),
                            status(user, "GET", path),
                        )
                        Triple(user, path, statuses)
                    },
                )
            }.map { it.get() }
            assertEquals(setOf(listOf(201, 403, 200)), results.map { it.third }.toSet())
            val owners = results.groupBy({ it.first }, { owner(it.second.drop(1)) }).mapValues { it.value.toSet() }
            assertEquals(1, owners.getValue("alice").size)
            assertEquals(1, owners.getValue("bob").size)
            assertNotEquals(owners["alice"], owners["bob"])
        }
    }

    companion object {
        // Every Linux system has these two.
        private val server by lazy {
            LinuxServer(
                LinuxServer.user("alice", "secret", "daemon"),
                LinuxServer.user("bob", "secret", "bin"),
                LinuxServer.user("reader", "secret", "daemon", """, "allow": [{ "actions": ["read"] }]"""),
            )
        }

        @AfterAll
        @JvmStatic
        fun stop() = server.close()
    }

    @Test
    fun `nothing is done as a user that is only half right`() {
        val explanation = "Could not switch to Linux user 5000000"
        assertEquals(listOf(explanation, explanation), server.tryUnknownUsers().trim().lines())
        assertEquals(emptyList(), server.directory.listDirectoryEntries())
    }
}
