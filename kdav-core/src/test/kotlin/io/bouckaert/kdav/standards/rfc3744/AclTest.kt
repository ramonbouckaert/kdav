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

/**
 * The method ACL (RFC 3744 [section 8](https://www.rfc-editor.org/rfc/rfc3744.html#section-8)), which changes who may
 * do what, and how ACLs behave with other methods ([section 7](https://www.rfc-editor.org/rfc/rfc3744.html#section-7)).
 *
 * kdav stores the result as the permissions and POSIX ACL of the file. That can express less than an ACL of this RFC.
 * So a large part of these tests is about requests that must be refused with the right condition code, because they ask
 * for something that Linux could not enforce. The ignored tests are about the rest: what the RFC describes, but
 * kdav cannot do.
 */
class AclTest {
    /** The ACE that the owner of a new file usually has. */
    private val ownerHasAll = "owner grant read write"

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1):
     *
     * > An ACL method invocation modifies all non-inherited and non-protected ACEs in a resource's access control list
     * > to exactly match the ACEs contained within in the DAV:acl XML element (specified in Section 5.5) of the request
     * > body.
     *
     * Five requests follow each other for one file. After each, only its own ACEs may be there, so nothing is left of
     * the one before. Deny ACEs that kdav adds are left out of the comparison. The content of the file must not have
     * been touched.
     */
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

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1):
     *
     * > a client uses the PROPFIND method to retrieve the value of the DAV:acl property, then parses the returned
     * > access control list to remove all inherited and protected ACEs
     *
     * This is what every client does to add or remove one entry. So what kdav returns must also be something that it
     * accepts, with the same meaning. For six sets of permissions the test sends back what it has read, and compares
     * the ACL and the permissions on the disk. Among them are strange ones, in which the group has less than everybody
     * else.
     */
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

    /**
     * [Section 5.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.5):
     *
     * > If the DAV:acl property is empty, no principal is granted any privilege.
     *
     * The owner can then neither read nor write the file. The protected ACE is still there, so they can give themselves
     * access again.
     */
    @Test
    fun `8_1 a request without ACEs leaves nobody with access but the owner can still change that`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a")
        assertEquals(403, status("GET", "/a"))
        assertEquals(403, status("PUT", "/a", body = "y"))
        setAcl("/a", grant("all", "read"))
        assertEquals("x", text("/a"))
    }

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1):
     *
     * > Unless the non-inherited and non-protected ACEs of the DAV:acl property of the resource can be updated to be
     * > exactly the value specified in the ACL request, the ACL request MUST fail.
     *
     * The test would send an ACE for everybody before one for the owner, and expect them in this order.
     */
    @Ignore(
        "kdav stores an ACL only as the POSIX ACL of the file, which has one entry for each principal, no order, and " +
            "nothing that denies. So it cannot give an ACL back exactly as it was sent. It accepts one if POSIX can " +
            "give everybody that access, and then reports it in POSIX form: in a fixed order, with ACEs for the same " +
            "principal merged, and with deny ACEs only where they make a difference. Those can be new: the entry of " +
            "a user replaces those of their groups, so a user can have less than a group that they are in, and that " +
            "is reported as a deny ACE.",
    )
    @Test
    fun `8_1 the ACEs are exactly those in the request`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("all", "read"), grant("owner", "write"))
        assertEquals(listOf("all grant read", "owner grant write"), changeableAces("/a"))
    }

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1):
     *
     * > Unless the non-inherited and non-protected ACEs of the DAV:acl property of the resource can be updated to be
     * > exactly the value specified in the ACL request, the ACL request MUST fail.
     *
     * The first ACE is fine and would take the owner's permission to write. The second cannot be granted. The first
     * must not have had an effect.
     */
    @Test
    fun `8_1 a failed request changes nothing`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read"))
        val before = aces("/a")
        assertEquals("no-abstract", aclError("/a", grant("owner", "read"), grant(BOB, "bind")))
        assertEquals(before, aces("/a"))
    }

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1):
     *
     * > An ACL request body MUST contain only one DAV:acl XML element.
     *
     * [Section 8.1.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.5):
     *
     * > it is illegal to have multiple principal elements, as well as both a grant and deny element in the same ACE, so
     * > the request fails due to poor syntax.
     *
     * The bodies are empty, broken, for another element or without the namespace. Then come ACEs in which something is
     * missing, empty, or there twice, among them both mistakes from
     * [section 8.1.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.5). All get 400 as in that example, and
     * the ACL must be unchanged.
     */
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

    /**
     * [Section 8.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.1):
     *
     * > (DAV:no-ace-conflict): The ACEs submitted in the ACL request MUST NOT conflict with each other. This is a
     * > catchall error code indicating that an implementation-specific ACL restriction has been violated.
     *
     * By the rules of the RFC, the first ACE that matches decides. If a group is denied something, a later grant to one
     * of its members has no effect. A POSIX ACL has no order, and would give that member access. So kdav must refuse
     * such an ACL and not store something that is less strict.
     *
     * In the last request the deny comes after everything that could conflict with it. That can be stored, and must
     * come back in the same order.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc3744.html#section-6):
     *
     * > ACEs are maintained in a particular order, and are evaluated until all of the permissions required by the
     * > current request have been granted
     *
     * The test above shows how kdav refuses such a request.
     *
     * The test would deny a group permission to read, and then grant it to a user who is in the group. The three ACEs
     * must come back as they were sent.
     */
    @Ignore(
        "kdav stores an ACL only as the POSIX ACL of the file, whose entries can only grant and have no order. By " +
            "the rules of the RFC, the ACE that denies the group comes first and decides, so its member gets no " +
            "access. On Linux the member would get it. kdav refuses an ACL that would be less strict in reality than " +
            "it says, with the condition no-ace-conflict.",
    )
    @Test
    fun `5_5 an ACE can deny a group what a later one grants to a member`() = aclTest {
        send("PUT", "/a", "x")
        setAcl("/a", grant("owner", "read write"), deny(STAFF, "read"), grant(BOB, "read"))
        assertEquals(listOf(ownerHasAll, "$STAFF deny read", "$BOB grant read"), changeableAces("/a"))
    }

    /**
     * [Section 8.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.1):
     *
     * > This is a catchall error code indicating that an implementation-specific ACL restriction has been violated.
     *
     * On Linux only the owner can change permissions, always and nobody else. So this privilege can neither be granted
     * to others nor denied to them.
     */
    @Test
    fun `8_1_1 no-ace-conflict for the privilege to change the ACL`() = aclTest {
        send("PUT", "/a", "x")
        for (principal in listOf(BOB, STAFF, "all", "group")) for (action in listOf("grant", "deny")) {
            assertEquals("no-ace-conflict", aclError("/a", ace(principal, action, "read write-acl")), principal)
        }
    }

    /**
     * [Section 8.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.1):
     *
     * > (DAV:no-protected-ace-conflict): The ACEs submitted in the ACL request MUST NOT conflict with the protected
     * > ACEs on the resource.
     *
     * The owner is named in two ways, by the property `owner` and by their URL. Both must be recognised. The last
     * request grants what the protected ACE grants anyway. Clients that send back everything they have read do this, so
     * it has to be accepted without a second ACE for the same thing.
     */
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

    /**
     * [Section 8.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1):
     *
     * > the ACL method only permits modification to ACEs that are not inherited, and are not protected.
     *
     * Only the server can mark an ACE like this. If it were stored without the mark, the client would believe that
     * nobody can remove it.
     */
    @Test
    fun `8_1_1 no-ace-conflict for new ACEs that claim to be protected or inherited`() = aclTest {
        send("PUT", "/a", "x")
        for (mark in listOf("<protected/>", "<inherited><href>/</href></inherited>")) {
            assertEquals("no-ace-conflict", aclError("/a", ace("all", "grant", "read", mark)))
        }
    }

    /**
     * [Section 8.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.1):
     *
     * > (DAV:limited-number-of-aces): The number of ACEs submitted in the ACL request MUST NOT exceed the number of
     * > ACEs allowed on that resource. However, ACL-compliant servers MUST support at least one ACE granting privileges
     * > to a single principal, and one ACE granting privileges to a group.
     *
     * The limit of kdav is 256. The test tries 257, then exactly 256, and then what the RFC demands at least: ACEs for
     * the owner, two users and a group in one ACL.
     */
    @Test
    fun `8_1_1 limited-number-of-aces allows several users and groups`() = aclTest {
        send("PUT", "/a", "x")
        assertEquals("limited-number-of-aces", aclError("/a", *Array(257) { grant("all", "read") }))
        setAcl("/a", *Array(256) { grant("all", "read") })
        setAcl("/a", grant("owner", "read"), grant(ALICE, "read"), grant(BOB, "write"), grant(STAFF, "read"))
        val granted = changeableAces("/a").filter { "grant" in it }
        assertEquals(listOf("owner grant read", "$ALICE grant read", "$BOB grant write", "$STAFF grant read"), granted)
    }

    /**
     * [Section 8.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.1):
     *
     * > (DAV:no-invert): The ACL request MUST NOT include a DAV:invert element. This precondition applies only when the
     * > ACL semantics of the resource includes the DAV:no-invert constraint
     *
     * The ACE is for everybody except bob. kdav says in `acl-restrictions` that it cannot do this.
     */
    @Test
    fun `8_1_1 no-invert`() = aclTest {
        send("PUT", "/a", "x")
        val inverted = "<ace><invert><principal><href>$BOB</href></principal></invert>" +
            "<grant><privilege><read/></privilege></grant></ace>"
        assertEquals("no-invert", aclError("/a", inverted))
    }

    /**
     * [Section 5.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.3):
     *
     * > An abstract privilege MUST NOT be used in an ACE for that resource. Servers MUST fail an attempt to set an
     * > abstract privilege.
     *
     * This goes through all privileges that are abstract in kdav, granted and denied. Each comes together with `read`,
     * which would be possible, so a server that only looked at the first privilege would be found out.
     */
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

    /**
     * [Section 3.9](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.9):
     *
     * > The DAV:bind privilege allows a method to add a new member URL to the specified collection
     *
     * The RFC divides `write` into four privileges, for instance to let somebody add files without letting them delete
     * any. In kdav they are marked as abstract, which
     * [section 3](https://www.rfc-editor.org/rfc/rfc3744.html#section-3) allows. The test would expect that each can be
     * granted alone.
     */
    @Ignore(
        "kdav stores an ACL only as the POSIX ACL of the file, and POSIX has one permission for everything that " +
            "changes a file or directory. Whoever may add names to a directory can also remove them, for example. So " +
            "these four privileges can only be granted together, as write. What an ACL cannot do, the configuration " +
            "can: it can deny each of them to a user.",
    )
    @Test
    fun `3_3 3_4 3_9 and 3_10 the parts of write can be granted separately`() = aclTest {
        send("MKCOL", "/c")
        val privileges = listOf("write-content", "write-properties", "bind", "unbind")
        assertEquals(privileges, grantable("/c", privileges))
    }

    /**
     * [Section 3.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.5):
     *
     * > servers may allow various kinds of administrators to unlock resources locked by others.
     *
     * [Section 3.8](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.8):
     *
     * > The DAV:write-acl privilege controls use of the ACL method to modify the DAV:acl property of the resource.
     *
     * The test would expect that each of these privileges can be granted alone, and also the two for reading an ACL and
     * for reading the user's own privileges.
     */
    @Ignore(
        "kdav stores an ACL only as the POSIX ACL of the file, and POSIX has no permission for removing the locks of " +
            "others, for seeing the ACL, or for letting somebody else change it. In kdav, whoever can read a file " +
            "can also see its ACL and their own privileges. Only the owner of the file can change its ACL, as Linux " +
            "demands, and nobody can remove the lock of somebody else.",
    )
    @Test
    fun `3_5 to 3_8 unlocking and the use of the ACL can be granted`() = aclTest {
        send("PUT", "/a", "x")
        val privileges = listOf("unlock", "read-acl", "read-current-user-privilege-set", "write-acl")
        assertEquals(privileges, grantable("/a", privileges))
    }

    /**
     * [Section 8.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.1):
     *
     * > (DAV:not-supported-privilege): The ACEs submitted in the ACL request MUST be supported by the resource.
     *
     * One privilege does not exist. The other is called `read` but is in another namespace, so it means something that
     * kdav does not know.
     */
    @Test
    fun `8_1_1 not-supported-privilege`() = aclTest {
        send("PUT", "/a", "x")
        assertEquals("not-supported-privilege", aclError("/a", grant("all", "execute")))
        val other = "<ace><principal><all/></principal>" +
            "<grant><privilege><read xmlns='urn:e'/></privilege></grant></ace>"
        assertEquals("not-supported-privilege", aclError("/a", other))
    }

    /**
     * [Section 8.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.1):
     *
     * > (DAV:recognized-principal): Every principal URL in the ACL request MUST identify a principal resource.
     *
     * The URLs lead to a file, to nothing, to the collection of all users, to a user by name instead of number, to one
     * with a slash too many, and to another server, or are no http URLs at all. If kdav stored one of these, the ACL
     * would have an entry for nobody, or for somebody else.
     *
     * Then come three other ways to write bob's URL, which must all be understood: with the host, with spaces around
     * it, and with an escape.
     */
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

    /**
     * [Section 8.1.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-8.1.1):
     *
     * > (DAV:allowed-principal): The principals specified in the ACEs submitted in the ACL request MUST be allowed as
     * > principals for the resource.
     *
     * The first four exist in the RFC, or are properties that could name somebody, but Linux has no permissions for
     * them. The others are the numbers of a user and a group that kdav does not know. A client cannot have found them
     * anywhere, so they are probably a mistake.
     */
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

    /**
     * [Section 5.5.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.5.1):
     *
     * > `<!ELEMENT principal (href | all | authenticated | unauthenticated | property | self)>`
     *
     * The test above shows how kdav refuses these principals. This one would grant each of them permission to read, and
     * expect the same ACE back.
     */
    @Ignore(
        "kdav stores an ACL only as the POSIX ACL of the file. That has entries for users, for groups and for " +
            "everybody, but none for everybody who is logged in, for everybody who is not, or for the principal that " +
            "the resource itself stands for. Linux could not enforce such an ACE, so kdav refuses it with the " +
            "condition allowed-principal.",
    )
    @Test
    fun `5_5_1 an ACE can be for everybody who is logged in, or not, or for the principal itself`() = aclTest {
        send("PUT", "/a", "x")
        val principals = listOf("authenticated", "unauthenticated", "self")
        val accepted = principals.filter {
            acl("/a", grant(it, "read")).status.value == 200 && "$it grant read" in changeableAces("/a")
        }
        assertEquals(principals, accepted)
    }

    /**
     * [Section 7.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-7.3):
     *
     * > the non-inherited and non-protected ACEs in the DAV:acl property of the resource MUST NOT be modified, or the
     * > MOVE request fails.
     *
     * A file is moved over another that has a different ACL, and a collection is moved to a new URL. Both must keep
     * their own.
     */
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

    /**
     * [Section 7.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-7.4):
     *
     * > The DAV:acl property on the resource at the destination of a COPY MUST be the same as if the resource was
     * > created by an individual resource creation request (e.g., MKCOL, PUT).
     *
     * The sources have an ACE for bob, which must not be in the copy. The test makes a new file and a new collection
     * next to the copies, and compares.
     *
     * In the second part the destination is in a collection that a group shares. A new file there gets the ACL of the
     * folder, and so must a copy.
     */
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

    /**
     * [Section 7.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-7.5):
     *
     * > A lock on a resource ensures that only the lock owner can modify ACEs that are not inherited and not protected
     *
     * Without the token, the request must be refused and name the lock, and with it the ACL is changed.
     */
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
