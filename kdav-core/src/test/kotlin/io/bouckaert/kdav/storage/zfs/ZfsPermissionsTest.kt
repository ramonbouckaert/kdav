package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.BOB
import io.bouckaert.kdav.STAFF
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.aces
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.changeableAces
import io.bouckaert.kdav.deny
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.setAcl
import io.bouckaert.kdav.storage.linux.NativeCalls
import io.bouckaert.kdav.storage.linux.PosixAcl
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectory
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** How the ACLs that clients see relate to the permissions and POSIX ACLs of the files. */
class ZfsPermissionsTest {
    private fun WebDavTestScope.chmod(path: String, permissions: String) =
        Files.setPosixFilePermissions(directory.resolve(path), PosixFilePermissions.fromString(permissions))

    private fun WebDavTestScope.permissions(path: String) =
        PosixFilePermissions.toString(Files.getPosixFilePermissions(directory.resolve(path)))

    @Test
    fun `an ACL without names is only permission bits`() = aclTest {
        directory.resolve("a").writeText("x")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read"))
        assertEquals("rw-r-----", permissions("a")) // Linux shows the mask in place of the group
        setAcl("/a", grant("owner", "read write"), grant("all", "read"))
        assertEquals("rw-r--r--", permissions("a"))
        assertEquals(null, NativeCalls.attribute(directory.resolve("a"), "system.posix_acl_access"))
    }

    @Test
    fun `chmod limits the users and groups in an ACL`() = aclTest {
        directory.resolve("a").writeText("x")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read write"), grant(STAFF, "read"))
        chmod("a", "rw-r-----")
        val expected = listOf("owner grant read write", "$BOB grant read", "$STAFF grant read")
        assertEquals(expected, changeableAces("/a").filter { "grant" in it })
    }

    @Test
    fun `everybody in an ACL who can read a file can execute it if the owner can`() = aclTest {
        suspend fun set(value: String) {
            val property = "<executable xmlns='http://apache.org/dav/props/'>$value</executable>"
            proppatch("/a", "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>")
        }

        fun acl() = PosixAcl.parse(NativeCalls.attribute(directory.resolve("a"), "system.posix_acl_access")!!)
        directory.resolve("a").writeText("x")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read write"), grant(STAFF, "write"))
        val (before, aces) = acl() to aces("/a")
        set("T")
        assertEquals(before.executable(), acl())
        assertEquals("rwxrwx---", permissions("a"))
        assertEquals(aces, aces("/a")) // no privilege stands for this
        set("F")
        assertEquals(before, acl())
    }

    @Test
    fun `special permission bits and execute permission are kept`() = aclTest {
        directory.resolve("a").writeText("x")
        chmod("a", "rwxr-x---")
        setAcl("/a", grant("owner", "read write"), grant("group", "read"), grant("all", "read"))
        assertEquals("rwxr-xr-x", permissions("a"))
        val collection = directory.resolve("c").createDirectory()
        Files.setAttribute(collection, "unix:mode", "2750".toInt(8))
        setAcl("/c/", grant("owner", "read write"), grant("all", "read"))
        val mode = Files.getAttribute(collection, "unix:mode") as Int
        assertEquals("2755", (mode and "7777".toInt(8)).toString(8))
    }

    @Test
    fun `new members of a directory get its permissions and existing ones keep theirs`() = aclTest {
        send("MKCOL", "/c")
        send("PUT", "/c/old", "x")
        val old = aces("/c/old")
        setAcl("/c", grant("owner", "read write"), grant(BOB, "read write"), deny(STAFF, "read"))
        send("PUT", "/c/a", "x")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        directory.resolve("c/by-hand").writeText("x")
        val expected = aces("/c/")
        assertContains(expected, "$BOB grant read write")
        for (path in listOf("/c/a", "/c/d/", "/c/d/a", "/c/by-hand")) assertEquals(expected, aces(path), path)
        assertEquals(old, aces("/c/old"))
        // Without names there must not be any left over either.
        setAcl("/c", grant("owner", "read write"), grant("all", "read"))
        send("PUT", "/c/b", "x")
        assertEquals("rw-r--r--", permissions("c/b"))
        assertEquals(aces("/c/"), aces("/c/b"))
    }

    @Test
    fun `changing the content or the ACL leaves the other alone`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read"))
        val before = aces("/a")
        send("PUT", "/a", "y")
        send("PUT", "/b", "z")
        transfer("COPY", "/b", "/a")
        assertEquals(before, aces("/a"))
        val tag = send("GET", "/a").headers["ETag"]
        setAcl("/a", grant("owner", "read write"))
        assertNotEquals(before, aces("/a"))
        assertEquals(tag, send("GET", "/a").headers["ETag"])
        assertEquals("z", text("/a"))
    }

    @Test
    fun `the permissions of what a symlink leads to cannot be changed`() = aclTest {
        directory.resolve("a").writeText("x")
        directory.resolve("link").createSymbolicLinkPointingTo(directory.resolve("a"))
        val before = permissions("a")
        assertContains(listOf(403, 404), status("ACL", "/link", body = "<acl xmlns='DAV:'/>"))
        assertEquals(before, permissions("a"))
    }
}
