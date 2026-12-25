package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import kotlin.io.path.appendText
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** kdav's own choices for versions, and how they come from snapshots. RFC conformance is tested in `standards`. */
class VersionTest {
    @Test
    fun `files in a snapshot that somebody else makes are under version control`() = webDavTest {
        send("PUT", "/a", "one")
        val name = snapshot("before-upgrade")
        val version = assertNotNull(checkedIn("/a"))
        assertEquals("one", text(version))
        assertEquals(name, property(version, "version-name").textContent)
        // It also checks in what has been changed.
        send("PUT", "/a", "two")
        assertEquals(version, checkedOut("/a"))
        snapshot("nightly")
        val next = assertNotNull(checkedIn("/a"))
        assertEquals(listOf(version, next), versionTree("/a").hrefs)
        assertEquals("two", text(next))
    }

    @Test
    fun `a snapshot that a client asks for has a version of only that file`() = webDavTest {
        for (path in listOf("/a", "/b")) send("PUT", path, "one")
        val version = versionControl("/a")
        assertNull(checkedIn("/b"))
        versionControl("/b")
        send("PUT", "/a", "two")
        nextVersion("/b", "two")
        assertEquals(version, checkedOut("/a"))
        assertEquals(3, snapshotsFor(directory).size)
    }

    @Test
    fun `snapshots for sync have no versions`() = webDavTest {
        send("PUT", "/a", "one")
        sync("/")
        assertEquals(1, snapshotsFor(directory).size)
        assertNull(checkedIn("/a"))
        val version = versionControl("/a")
        send("PUT", "/a", "two")
        sync("/")
        assertEquals(version, checkedOut("/a"))
    }

    @Test
    fun `the name of a version that a client asks for is the time`() = webDavTest {
        val before = Instant.now()
        val version = versionedFile("/a")
        val name = property(version, "version-name").textContent
        assertTrue(Instant.parse(name) in before..Instant.now(), name)
        for (later in listOf("a", "z")) snapshot(later)
        assertEquals(name, property(version, "version-name").textContent)
    }

    @Test
    fun `there is a snapshot only for something new`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "two")
        assertEquals(2, snapshotsFor(directory).size)
        versionControl("/a")
        status("CHECKIN", "/a")
        versionTree("/a")
        send("PROPFIND", "/a", "<propfind xmlns='DAV:'><propname/></propfind>")
        update("/a", assertNotNull(checkedIn("/a")))
        assertEquals(2, snapshotsFor(directory).size)
        update("/a", first)
        assertEquals(3, snapshotsFor(directory).size)
    }

    @Test
    fun `a change that is made outside kdav checks the file out`() = webDavTest {
        val version = versionedFile("/a")
        directory.resolve("a").appendText("!")
        assertEquals(version, checkedOut("/a"))
        assertEquals("one!", text(checkIn("/a")))
    }

    @Test
    fun `a file that another program replaces starts a new history`() = webDavTest {
        val version = versionedFile("/a")
        val other = directory.resolve("other").apply { writeText("two") }
        Files.move(other, directory.resolve("a"), ATOMIC_MOVE, REPLACE_EXISTING)
        assertNull(checkedIn("/a"))
        assertNull(checkedOut("/a"))
        assertEquals("one", text(version))
        assertEquals(emptyList(), versionHrefs(version, "checkout-set"))
    }

    @Test
    fun `a version lasts for as long as any snapshot has it`() = webDavTest {
        send("PUT", "/a", "one")
        val first = snapshot("1")
        val version = assertNotNull(checkedIn("/a"))
        val second = snapshot("2")
        for (name in 3..5) snapshot("$name")
        assertEquals(listOf(version), versionTree("/a").hrefs)
        assertEquals(first, property(version, "version-name").textContent)
        destroySnapshot(first)
        assertEquals(version, checkedIn("/a"))
        assertEquals("one", text(version))
        assertEquals(second, property(version, "version-name").textContent)
        snapshotsFor(directory).forEach { destroySnapshot(it) }
        assertNull(checkedIn("/a"))
        assertEquals(404, status("GET", version))
    }

    @Test
    fun `without the snapshot of a version, its successor gets its predecessor`() = webDavTest {
        send("PUT", "/a", "one")
        snapshot("1")
        send("PUT", "/a", "two")
        val second = snapshot("2")
        send("PUT", "/a", "three")
        snapshot("3")
        val versions = versionTree("/a").hrefs
        destroySnapshot(second)
        assertEquals(listOf(versions[0], versions[2]), versionTree("/a").hrefs)
        assertEquals(listOf(versions[0]), versionHrefs(versions[2], "predecessor-set"))
        assertEquals(listOf(versions[2]), versionHrefs(versions[0], "successor-set"))
    }

    @Test
    fun `a file that was changed back stays that version in later snapshots`() = webDavTest {
        val first = versionedFile("/a")
        val second = nextVersion("/a", "two")
        multiStatus(update("/a", first))
        snapshot("nightly")
        assertEquals(first, checkedIn("/a"))
        assertEquals(listOf(first, second), versionTree("/a").hrefs)
        // Clients see that the content has changed again.
        assertNotEquals(send("GET", first).headers["ETag"], send("GET", "/a").headers["ETag"])
    }

    @Test
    fun `an attribute of another program is no part of a version`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "two")
        val file = directory.resolve("a")
        Files.setAttribute(file, "user:other", "x".toByteArray())
        assertNotNull(checkedIn("/a"))
        multiStatus(update("/a", first))
        assertEquals("x", (Files.getAttribute(file, "user:other") as ByteArray).decodeToString())
    }

    @Test
    fun `all paths of a file have the same versions`() = webDavTest {
        send("PUT", "/a", "one")
        bind("/", "b", "/a")
        val first = versionControl("/a")
        val firstOfB = first.removeSuffix("/a") + "/b"
        assertEquals(firstOfB, checkedIn("/b"))
        nextVersion("/b", "two")
        multiStatus(update("/a", first))
        assertEquals("one", text("/b"))
        assertEquals(firstOfB, checkedIn("/b"))
    }

    @Test
    fun `versions of files with unusual names, and under a mount path`() = webDavTest("/dav/files") {
        assertEquals(201, status("MKCOL", "/dav/files/c%20d"))
        val path = "/dav/files/c%20d/%C3%A9%25.txt"
        val version = versionedFile(path)
        assertTrue(version.startsWith("/dav/files/.kdav-versions/") && version.endsWith("/c%20d/%C3%A9%25.txt"))
        assertContains(send("GET", version).headers["Content-Type"]!!, "text/plain")
        val next = nextVersion(path, "two")
        assertEquals(listOf(version, next), versionTree(version).hrefs)
        send("PUT", path, "three")
        assertEquals(listOf(path), versionHrefs(next, "checkout-set"))
    }

    @Test
    fun `a version can be read like a file`() = webDavTest {
        val version = versionedFile("/a")
        val content = send("GET", version)
        assertEquals("3", send("HEAD", version).headers["Content-Length"])
        val etag = content.headers["ETag"]!!
        assertEquals(304, status("GET", version, "If-None-Match" to etag))
        assertEquals(412, status("GET", version, "If-Match" to "\"other\""))
        assertEquals(200, status("GET", version, "If" to "([$etag])"))
        assertEquals(412, status("GET", version, "If" to "([\"other\"])"))
        val properties = propfind(version).properties(version).keys.map { it.localPart }
        assertTrue(properties.containsAll(listOf("getetag", "getlastmodified", "creationdate", "getcontentlength")))
        assertEquals(0, property(version, "supportedlock").childElements.size)
        assertEquals("read", privileges(property(version, "current-user-privilege-set")))
    }

    @Test
    fun `versions have only the methods that they say they do`() = webDavTest {
        val version = versionedFile("/a")
        val response = send("OPTIONS", version)
        assertEquals("OPTIONS, GET, HEAD, PROPFIND, REPORT, COPY", response.headers["Allow"])
        assertEquals("bind, access-control, version-control, update", response.headers["DAV"])
        val others = "POST MKCOL LOCK UNLOCK BIND UNBIND REBIND MKREDIRECTREF UPDATEREDIRECTREF ORDERPATCH ACL " +
            "VERSION-CONTROL CHECKIN UPDATE SEARCH"
        for (method in others.split(' ')) assertEquals(405, status(method, version), method)
        for (method in listOf("COPY", "MOVE")) {
            assertEquals(409, transfer(method, "/a", version).status.value)
        }
        for (method in listOf("BIND", "REBIND")) {
            assertEquals(403, changeBinding(method, "/", "b", version).status.value)
        }
        assertEquals("one", text(version))
        assertEquals(listOf("/", "/a"), propfind("/", "1").hrefs)
    }

    @Test
    fun `a copy of a version over the file itself is a change like any other`() = webDavTest {
        val first = versionedFile("/a")
        val second = nextVersion("/a", "two")
        assertEquals(204, transfer("COPY", first, "/a").status.value)
        assertEquals("one", text("/a"))
        assertEquals(second, checkedOut("/a"))
        assertEquals(412, transfer("COPY", first, "/a", "Overwrite" to "F").status.value)
    }

    @Test
    fun `URLs that are not of a version`() = webDavTest {
        val version = versionedFile("/a")
        val id = version.removeSuffix("/a")
        send("PUT", "/b", "one")
        for (path in listOf("/.kdav-versions", "/.kdav-versions/", "$id/", id, "$id/b", "$version/", "$version/x",
            "/.kdav-versions/x/a", "$id/.zfs/a", "/.kdav-versions/${"f".repeat(40)}/a")) {
            for (method in listOf("GET", "PROPFIND", "OPTIONS", "DELETE")) {
                assertEquals(404, status(method, path), "$method $path")
            }
        }
        assertEquals(400, status("GET", "$id/../a%2Fb"))
    }

    @Test
    fun `only files can have versions`() = webDavTest {
        send("MKCOL", "/c")
        redirect("/ref", "/a")
        for (path in listOf("/c/", "/ref")) {
            for (method in listOf("VERSION-CONTROL", "CHECKIN")) {
                assertEquals(405, status(method, path, "Apply-To-Redirect-Ref" to "T"), "$method $path")
            }
        }
        snapshot("1")
        val request = "<propfind xmlns='DAV:'><prop><checked-in/></prop></propfind>"
        val result = multiStatus(
            send("PROPFIND", "/", request) { headers["Apply-To-Redirect-Ref"] = "T"; headers["Depth"] = "1" },
        )
        for (path in listOf("/", "/c/", "/ref")) assertNull(result.value(path, "checked-in"), path)
        versionedFile("/empty", "")
    }

    @Test
    fun `whoever may not read a file any more may not read its versions either`() = webDavTest {
        directory.resolve("c").createDirectory()
        val version = versionedFile("/c/a")
        val file = directory.resolve("c/a")
        for (hidden in listOf(file, file.parent)) {
            val previous = Files.getPosixFilePermissions(hidden)
            Files.setPosixFilePermissions(hidden, PosixFilePermissions.fromString("-w-------"))
            val response = send("GET", version)
            assertEquals(403, response.status.value, hidden.toString())
            assertEquals("need-privileges", error(response).first)
            assertEquals(403, transfer("COPY", version, "/b").status.value)
            Files.setPosixFilePermissions(hidden, previous)
            assertEquals("one", text(version))
        }
    }

    @Test
    fun `a file that may not be changed cannot be checked in or changed back`() = webDavTest {
        val first = versionedFile("/a")
        nextVersion("/a", "two")
        val file = directory.resolve("a")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--------"))
        assertEquals(403, update("/a", first).status.value)
        assertEquals(403, status("VERSION-CONTROL", "/a"))
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
        send("PUT", "/a", "three")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--------"))
        val response = send("CHECKIN", "/a")
        assertEquals(403, response.status.value)
        assertEquals("need-privileges", error(response).first)
        assertEquals(2, snapshotsFor(directory).size)
    }

    @Test
    fun `a version that could not be kept`() {
        val failure = StoreException(Reason.VersionNotKept)
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun addVersion(
                    path: ResourcePath,
                    lockTokens: Set<String>,
                    isWanted: (Resource) -> Boolean,
                ) = throw failure

                override suspend fun restoreVersion(
                    path: ResourcePath,
                    version: String,
                    lockTokens: Set<String>,
                    check: (Resource) -> Unit,
                ) = throw failure
            }
        }
        webDavTest(wrap = wrap) {
            send("PUT", "/a", "one")
            snapshot("1")
            val version = assertNotNull(checkedIn("/a"))
            for ((condition, response) in listOf(
                "put-under-version-control" to send("VERSION-CONTROL", "/a"),
                "create-version" to send("CHECKIN", "/a"),
                "update-content-and-properties" to update("/a", version),
            )) {
                assertEquals(409, response.status.value)
                assertEquals(condition, error(response).first)
            }
        }
    }

    @Test
    fun `versions are not offered where there cannot be snapshots`() {
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun find(path: ResourcePath) = store.find(path)?.withoutVersions()
            }
        }
        webDavTest(wrap = wrap) {
            send("PUT", "/a", "one")
            for (path in listOf("/", "/a")) {
                val response = send("OPTIONS", path)
                assertFalse("version-control" in response.headers["DAV"]!!)
                assertFalse("VERSION-CONTROL" in response.headers["Allow"]!!)
            }
            for (method in listOf("VERSION-CONTROL", "CHECKIN")) assertEquals(405, status(method, "/a"))
            assertNull(checkedIn("/a"))
        }
    }

    private fun Resource.withoutVersions() = Resource(
        isCollection, created, modified, length, etag, contentType, redirect, orderingType, locks, canChangePermissions,
        lazyOf(access), lazyOf(permissions), lazyOf(properties), lazyOf(quota), lazyOf(id), lazyOf(null),
        canHaveVersions = lazyOf(false), versions = lazyOf(null),
    )
}
