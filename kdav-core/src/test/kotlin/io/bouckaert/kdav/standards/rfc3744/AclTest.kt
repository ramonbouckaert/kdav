package io.bouckaert.kdav.standards.rfc3744

import io.bouckaert.kdav.ALICE
import io.bouckaert.kdav.BOB
import io.bouckaert.kdav.STAFF
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.ace
import io.bouckaert.kdav.aces
import io.bouckaert.kdav.acl
import io.bouckaert.kdav.aclError
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.changeableAces
import io.bouckaert.kdav.deny
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.hrefs
import io.bouckaert.kdav.setAcl
import io.ktor.client.statement.bodyAsText
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class AclTest {
    private val ownerHasAll = "owner grant read write"

    @Test
    fun `8_1 an ACL request replaces the ACEs`() = aclTest {
        send("PUT", "/a", "x")
        val requests = listOf(
            listOf("owner grant read write", "$BOB grant read write", "$STAFF grant read"),
            listOf("owner grant read write", "$BOB grant read"),
            listOf("owner grant read write", "group grant read", "all grant read"),
            listOf("owner grant read"),
            listOf("owner grant read write", "$STAFF grant read write"),
        )
        for (aces in requests) {
            val body = aces.map { ace ->
                val (principal, action, privileges) = ace.split(' ', limit = 3)
                ace(principal, action, privileges)
            }
            val response = acl("/a", *body.toTypedArray())
            assertEquals(200, response.status.value)
            assertEquals("", response.bodyAsText())
            assertEquals(aces, changeableAces("/a").filterNot { "deny" in it })
        }
        assertEquals("x", text("/a"))
    }

    @Test
    fun `8_1 what was read can be sent back`() = aclTest {
        send("PUT", "/a", "x")
        val file = directory.resolve("a")
        for (permissions in listOf("rw-r--r--", "r--rw-r--", "rw----rw-", "r---w--w-", "rw--w-r--", "r--------")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(permissions))
            val before = aces("/a")
            val body = changeableAces("/a").map { ace ->
                val (principal, action, privileges) = ace.split(' ', limit = 3)
                ace(principal, action, privileges)
            }
            setAcl("/a", *body.toTypedArray())
            assertEquals(before, aces("/a"))
            assertEquals(permissions, PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        }
    }

    @Test
    fun `8_1 a request without ACEs leaves nobody with access but the owner can still change that`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a")
        assertEquals(403, status("GET", "/a"))
        assertEquals(403, status("PUT", "/a", body = "y"))
        setAcl("/a", grant("all", "read"))
        assertEquals("x", text("/a"))
    }

    @Ignore("D-3744-6: an ACL is accepted if POSIX can give everyone that access, and is then reported in POSIX form")
    @Test
    fun `8_1 the ACEs are exactly those in the request`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("all", "read"), grant("owner", "write"))
        assertEquals(listOf("all grant read", "owner grant write"), changeableAces("/a"))
    }

    @Test
    fun `8_1 a failed request changes nothing`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read"))
        val before = aces("/a")
        assertEquals("no-abstract", aclError("/a", grant("owner", "read"), grant(BOB, "bind")))
        assertEquals(before, aces("/a"))
    }

    @Test
    fun `8_1 the body must be an acl element with valid ACEs`() = aclTest {
        send("PUT", "/a", "x")
        val privilege = "<privilege><read/></privilege>"
        val all = "<principal><all/></principal>"
        val bodies = listOf(
            "",
            "<acl",
            "<prop xmlns='DAV:'/>",
            "<acl/>", // not in the DAV: namespace
            "<acl xmlns='DAV:'><ace>$all</ace></acl>",
            "<acl xmlns='DAV:'><ace><grant>$privilege</grant></ace></acl>",
            "<acl xmlns='DAV:'><ace>$all<grant/></ace></acl>",
            "<acl xmlns='DAV:'><ace>$all<grant><privilege/></grant></ace></acl>",
            "<acl xmlns='DAV:'><ace>$all<grant>$privilege</grant><deny>$privilege</deny></ace></acl>",
            "<acl xmlns='DAV:'><ace><principal/><grant>$privilege</grant></ace></acl>",
            "<acl xmlns='DAV:'><ace><principal><property/></principal><grant>$privilege</grant></ace></acl>",
            "<acl xmlns='DAV:'><ace>$all$all<grant>$privilege</grant></ace></acl>",
        )
        val before = aces("/a")
        for (body in bodies) assertEquals(400, status("ACL", "/a", body = body), body)
        assertEquals(before, aces("/a"))
        assertEquals(404, status("ACL", "/missing", body = "<acl xmlns='DAV:'/>"))
    }

    @Test
    fun `8_1_1 no-ace-conflict if some users would get more access than the ACEs give`() = aclTest {
        send("PUT", "/a", "x")
        // Members of staff can have an ACE of their own, or be in another group, and POSIX has no order.
        for (principal in listOf(BOB, "owner", "group", "/.kdav-principals/groups/1001")) {
            assertEquals("no-ace-conflict", aclError("/a", deny(STAFF, "read"), grant(principal, "read")), principal)
        }
        assertEquals("no-ace-conflict", aclError("/a", deny("group", "write"), grant(BOB, "read write")))
        // In this order there is no conflict.
        val granted = listOf("owner", BOB, "group").map { grant(it, "read") }
        setAcl("/a", *granted.toTypedArray(), deny(STAFF, "read"), grant("all", "read"))
        assertEquals(
            listOf("owner grant read", "$BOB grant read", "group grant read", "$STAFF deny read", "all grant read"),
            changeableAces("/a"),
        )
    }

    @Ignore("D-3744-2: a POSIX ACL cannot deny anything, and its order has no meaning")
    @Test
    fun `5_5 an ACE can deny a group what a later one grants to a member`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "read write"), deny(STAFF, "read"), grant(BOB, "read"))
        assertEquals(listOf(ownerHasAll, "$STAFF deny read", "$BOB grant read"), changeableAces("/a"))
    }

    @Test
    fun `8_1_1 no-ace-conflict for the privilege to change the ACL`() = aclTest {
        send("PUT", "/a", "x")
        for (principal in listOf(BOB, STAFF, "all", "group")) for (action in listOf("grant", "deny")) {
            assertEquals("no-ace-conflict", aclError("/a", ace(principal, action, "read write-acl")), principal)
        }
    }

    @Test
    fun `8_1_1 no-protected-ace-conflict for denying the owner what they always have`() = aclTest {
        send("PUT", "/a", "x")
        val owner = hrefs("/a", "owner").single()
        for (principal in listOf("owner", owner)) {
            assertEquals("no-protected-ace-conflict", aclError("/a", deny(principal, "write-acl")))
        }
        // This agrees with the protected ACE, and clients that send everything back include it.
        setAcl("/a", ace("owner", "grant", "write-acl", "<protected/>"), grant(owner, "read write write-acl"))
        assertEquals(listOf("owner grant write-acl protected", ownerHasAll), aces("/a"))
    }

    @Test
    fun `8_1_1 no-ace-conflict for new ACEs that claim to be protected or inherited`() = aclTest {
        send("PUT", "/a", "x")
        for (mark in listOf("<protected/>", "<inherited><href>/</href></inherited>")) {
            assertEquals("no-ace-conflict", aclError("/a", ace("all", "grant", "read", mark)))
        }
    }

    @Test
    fun `8_1_1 limited-number-of-aces allows several users and groups`() = aclTest {
        send("PUT", "/a", "x")
        assertEquals("limited-number-of-aces", aclError("/a", *Array(257) { grant("all", "read") }))
        setAcl("/a", *Array(256) { grant("all", "read") })
        setAcl("/a", grant("owner", "read"), grant(ALICE, "read"), grant(BOB, "write"), grant(STAFF, "read"))
        val granted = changeableAces("/a").filter { "grant" in it }
        assertEquals(listOf("owner grant read", "$ALICE grant read", "$BOB grant write", "$STAFF grant read"), granted)
    }

    @Test
    fun `8_1_1 no-invert`() = aclTest {
        send("PUT", "/a", "x")
        val inverted = "<ace><invert><principal><href>$BOB</href></principal></invert>" +
            "<grant><privilege><read/></privilege></grant></ace>"
        assertEquals("no-invert", aclError("/a", inverted))
    }

    @Test
    fun `5_3 and 8_1_1 no-abstract`() = aclTest {
        send("PUT", "/a", "x")
        for (name in listOf(
            "all", "read-acl", "read-current-user-privilege-set", "write-content", "write-properties", "bind", "unbind",
            "unlock",
        )) for (action in listOf("grant", "deny")) {
            assertEquals("no-abstract", aclError("/a", ace("owner", action, "read $name")), name)
        }
    }

    /** Those of [privileges] that can be granted to somebody without any others. */
    private suspend fun WebDavTestScope.grantable(path: String, privileges: List<String>) = privileges.filter {
        val response = acl(path, grant("owner", "read write"), grant(BOB, it))
        response.status.value == 200 && "$BOB grant $it" in changeableAces(path)
    }

    @Ignore("D-3744-4: POSIX has one permission for everything that changes a file or collection")
    @Test
    fun `3_3 3_4 3_9 and 3_10 the parts of write can be granted separately`() = aclTest {
        send("MKCOL", "/c")
        val privileges = listOf("write-content", "write-properties", "bind", "unbind")
        assertEquals(privileges, grantable("/c", privileges))
    }

    @Ignore("D-3744-5: POSIX has no permission for these")
    @Test
    fun `3_5 to 3_8 unlocking and the use of the ACL can be granted`() = aclTest {
        send("PUT", "/a", "x")
        val privileges = listOf("unlock", "read-acl", "read-current-user-privilege-set", "write-acl")
        assertEquals(privileges, grantable("/a", privileges))
    }

    @Test
    fun `8_1_1 not-supported-privilege`() = aclTest {
        send("PUT", "/a", "x")
        assertEquals("not-supported-privilege", aclError("/a", grant("all", "execute")))
        val other = "<ace><principal><all/></principal>" +
            "<grant><privilege><read xmlns='urn:e'/></privilege></grant></ace>"
        assertEquals("not-supported-privilege", aclError("/a", other))
    }

    @Test
    fun `8_1_1 recognized-principal`() = aclTest {
        send("PUT", "/a", "x")
        for (url in listOf(
            "/a", "/missing", "/.kdav-principals/users/", "/.kdav-principals/users/bob", "$BOB/",
            "http://other.test$BOB", "http://[", "mailto:bob@example.com/",
        )) {
            assertEquals("recognized-principal", aclError("/a", grant(url, "read")), url)
        }
        for (url in listOf("http://localhost$BOB", " $BOB ", "/.kdav-principals/users/100%32")) {
            setAcl("/a", grant("owner", "read write"), grant(url, "read"))
            assertContains(aces("/a"), "$BOB grant read", url)
        }
    }

    @Test
    fun `8_1_1 allowed-principal`() = aclTest {
        send("PUT", "/a", "x")
        // POSIX cannot tell these from everyone else, and refuses properties that it has no permissions for.
        for (principal in listOf("authenticated", "unauthenticated", "self", "creator")) {
            assertEquals("allowed-principal", aclError("/a", grant(principal, "read")), principal)
        }
        // Nobody can find these, so they are more likely to be a mistake.
        for (kind in listOf("users", "groups")) {
            assertEquals("allowed-principal", aclError("/a", grant("/.kdav-principals/$kind/77", "read")))
        }
    }

    @Ignore("D-3744-3: a POSIX ACL has no entries for these")
    @Test
    fun `5_5_1 an ACE can be for everybody who is logged in, or not, or for the principal itself`() = aclTest {
        send("PUT", "/a", "x")
        val principals = listOf("authenticated", "unauthenticated", "self")
        val accepted = principals.filter {
            acl("/a", grant(it, "read")).status.value == 200 && "$it grant read" in changeableAces("/a")
        }
        assertEquals(principals, accepted)
    }

    @Test
    fun `7_3 MOVE leaves the ACEs alone`() = aclTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "x")
        send("MKCOL", "/c")
        for (path in listOf("/a", "/c")) setAcl(path, grant("owner", "read write"), grant(BOB, "read"))
        val (file, collection) = aces("/a") to aces("/c")
        assertEquals(204, transfer("MOVE", "/a", "/b").status.value)
        assertEquals(201, transfer("MOVE", "/c", "/d").status.value)
        assertEquals(file, aces("/b"))
        assertEquals(collection, aces("/d/"))
    }

    @Test
    fun `7_4 COPY gives the destination the ACL of a new resource`() = aclTest {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        for (path in listOf("/a", "/c")) setAcl(path, grant("owner", "read write"), grant(BOB, "read"))
        send("PUT", "/new", "x")
        send("MKCOL", "/new-c")
        assertEquals(201, transfer("COPY", "/a", "/b").status.value)
        assertEquals(201, transfer("COPY", "/c", "/d").status.value)
        assertEquals(aces("/new"), aces("/b"))
        assertEquals(aces("/new-c/"), aces("/d/"))
        send("MKCOL", "/shared")
        setAcl("/shared", grant("owner", "read write"), grant(STAFF, "read write"))
        send("PUT", "/shared/new", "x")
        assertEquals(201, transfer("COPY", "/a", "/shared/a").status.value)
        assertContains(aces("/shared/a"), "$STAFF grant read write")
        assertEquals(aces("/shared/new"), aces("/shared/a"))
    }

    @Test
    fun `7_5 a lock protects the ACL`() = aclTest {
        send("PUT", "/a", "x")
        val token = lockToken("/a")
        val before = aces("/a")
        val response = acl("/a", grant("owner", "read write"))
        assertEquals(423, response.status.value)
        assertEquals("lock-token-submitted" to listOf("/a"), error(response))
        assertEquals(before, aces("/a"))
        val submitted = mapOf("If" to "(<$token>)")
        assertEquals(200, acl("/a", grant("owner", "read write"), headers = submitted).status.value)
        assertEquals(listOf(ownerHasAll), changeableAces("/a"))
    }
}
