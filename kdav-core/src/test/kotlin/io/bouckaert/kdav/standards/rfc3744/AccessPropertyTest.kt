package io.bouckaert.kdav.standards.rfc3744

import io.bouckaert.kdav.ALICE
import io.bouckaert.kdav.BOB
import io.bouckaert.kdav.STAFF
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.aces
import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.hrefs
import io.bouckaert.kdav.privileges
import io.bouckaert.kdav.property
import io.bouckaert.kdav.propfindAs
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.setAcl
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The properties by which a client can see who may do what (RFC 3744
 * [section 5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5)).
 *
 * kdav keeps no access rules of its own. All values come from the permissions and the POSIX ACL of a file, so what a
 * client sees is what applies to other programs too. How an ACL is changed is in [AclTest].
 */
class AccessPropertyTest {
    /** All properties of section 5. */
    private val names = listOf(
        "owner", "group", "supported-privilege-set", "current-user-privilege-set", "acl", "acl-restrictions",
        "inherited-acl-set", "principal-collection-set",
    )

    /**
     * One of each kind of resource that kdav has: a file, a collection, a redirect reference, a user, a group, and the
     * two collections of principals.
     */
    private suspend fun WebDavTestScope.everyKind(): List<String> {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        redirect("/r", "/a")
        return listOf("/a", "/c/", "/r", ALICE, STAFF, "/.kdav-principals/users/", "/.kdav-principals/groups/")
    }

    /** The properties in the answer to a PROPFIND for [path] alone, with this [content] in the `propfind` element. */
    private suspend fun WebDavTestScope.properties(path: String, content: String) =
        multiStatusOf(path, content).properties(path)

    /** The answer to a PROPFIND for [path] alone. A redirect reference answers for itself and is not followed. */
    private suspend fun WebDavTestScope.multiStatusOf(path: String, content: String) =
        multiStatus(
            send("PROPFIND", path, "<propfind xmlns='DAV:'>$content</propfind>") {
                headers["Depth"] = "0"
                headers["Apply-To-Redirect-Ref"] = "T"
            },
        )

    /** Changes the permissions of a file on the disk, as another program could. */
    private fun WebDavTestScope.chmod(path: String, permissions: String) =
        Files.setPosixFilePermissions(directory.resolve(path), PosixFilePermissions.fromString(permissions))

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5):
     *
     * > HTTP resources that support the WebDAV Access Control Protocol MUST contain the following properties.
     *
     * [Section 5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5):
     *
     * > a PROPFIND allprop request (as defined in Section 12.14.1 of \[RFC2518\]) SHOULD NOT return the names and
     * > values of the properties defined in this section.
     *
     * For each kind of resource, `propname` must list all of them, `allprop` must have none, and a request by name must
     * find each.
     */
    @Test
    fun `5 every resource has the access control properties but allprop leaves them out`() = aclTest {
        for (path in everyKind()) {
            val all = properties(path, "<propname/>").keys
            for (name in names) assertContains(all, davName(name), path)
            assertEquals(emptySet(), properties(path, "<allprop/>").keys intersect names.map { davName(it) }.toSet())
            val requested = properties(path, "<prop>${names.joinToString("") { "<$it/>" }}</prop>")
            assertEquals(names.map { davName(it) }.toSet(), requested.keys, path)
        }
    }

    /**
     * [Section 5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5):
     *
     * > if the resource is accessible via multiple URI, the value of access control properties is the same across these
     * > URI.
     *
     * The file has two names in kdav by a hard link (RFC 5842). An ACE that is set through one must be there through
     * the other.
     */
    @Test
    fun `5 the values are the same for every URL of a resource`() = aclTest {
        send("PUT", "/a", "x")
        bind("/", "b", "/a")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read"))
        assertContains(aces("/a"), "$BOB grant read")
        assertEquals(aces("/a"), aces("/b"))
    }

    /**
     * [Section 5.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.1):
     *
     * > This property identifies a particular principal as being the "owner" of the resource.
     *
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.2):
     *
     * > This property is commonly found on repositories that implement the Unix privileges model.
     *
     * The numbers in the URLs are compared with those on the disk. The URLs must lead to principals, even though the
     * owner is not one of the users that kdav knows here.
     */
    @Test
    fun `5_1 and 5_2 the owner and the group are principals`() = aclTest {
        send("PUT", "/a", "x")
        val file = directory.resolve("a")
        val owner = "/.kdav-principals/users/${Files.getAttribute(file, "unix:uid")}"
        val group = "/.kdav-principals/groups/${Files.getAttribute(file, "unix:gid")}"
        assertEquals(listOf(owner), hrefs("/a", "owner"))
        assertEquals(listOf(group), hrefs("/a", "group"))
        for (path in listOf(owner, group)) {
            assertEquals("principal", property(path, "resourcetype").childElements.single().localName)
        }
    }

    /**
     * [Section 5.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.5):
     *
     * > This is a protected property that specifies the list of access control entries (ACEs)
     *
     * The other sections say it in the same way, or leave it to the server for the owner and the group. PROPPATCH must
     * refuse each of them with the condition code of RFC 3253, and the ACL must be the same afterwards. It can only be
     * changed with the method ACL.
     */
    @Test
    fun `5_1 to 5_8 the properties are protected`() = aclTest {
        send("PUT", "/a", "x")
        val before = aces("/a")
        for (name in names) {
            val change = "<propertyupdate xmlns='DAV:'><set><prop><$name/></prop></set></propertyupdate>"
            val result = proppatch("/a", change)
            assertEquals(setOf(davName(name)), result.properties("/a", 403).keys)
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/a", 403))
        }
        assertEquals(before, aces("/a"))
    }

    /** The name of each privilege in the tree, with the names of everything that it contains. */
    private fun contents(privilege: Element, into: MutableMap<String, Set<String>>): Set<String> {
        assertEquals(davName("supported-privilege"), privilege.qName)
        val name = privilege.child(davName("privilege"))!!.childElements.single().localName
        val contained = privilege.childElements.filter { it.qName == davName("supported-privilege") }
            .flatMap { contents(it, into) }.toSet()
        assertFalse(name in into, "$name is repeated")
        into[name] = contained
        return contained + name
    }

    /**
     * [Section 5.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.3):
     *
     * > A description is a human-readable description of what this privilege controls access to. Servers MUST indicate
     * > the human language of the description using the xml:lang attribute
     *
     * The test goes through the whole tree for every kind of resource. Each privilege must have a text in it, in
     * English, which is the only language that kdav has.
     */
    @Test
    fun `5_3 the supported privileges have descriptions in a language`() = aclTest {
        for (path in everyKind()) {
            fun check(privilege: Element) {
                val children = privilege.childElements.map { it.qName.localPart }
                assertEquals("privilege", children.first())
                val description = assertNotNull(privilege.child(davName("description")))
                assertTrue(description.textContent.isNotBlank())
                assertEquals("en", description.getAttributeNS("http://www.w3.org/XML/1998/namespace", "lang"))
                privilege.childElements.filter { it.qName == davName("supported-privilege") }.forEach { check(it) }
            }
            properties(path, "<prop><supported-privilege-set/></prop>").values.single().childElements
                .forEach { check(it) }
        }
    }

    /**
     * [Section 3.11](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.11):
     *
     * > DAV:all is an aggregate privilege that contains the entire set of privileges that can be applied to the
     * > resource.
     *
     * [Section 3.12](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.12):
     *
     * > DAV:write MUST contain DAV:bind, DAV:unbind, DAV:write-properties and DAV:write-content.
     *
     * [Section 3.12](https://www.rfc-editor.org/rfc/rfc3744.html#section-3.12):
     *
     * > DAV:read MUST NOT contain DAV:write, DAV:write-acl, DAV:write-properties, or DAV:write-content.
     *
     * The section has five rules about what a privilege must not contain. The test compares the complete contents of
     * `read` and `write`, which leaves no room for anything else, and checks that the three privileges for the ACL
     * contain nothing.
     */
    @Test
    fun `3_11 and 3_12 privileges contain only what they may`() = aclTest {
        send("PUT", "/a", "x")
        val contents = mutableMapOf<String, Set<String>>()
        property("/a", "supported-privilege-set").childElements.forEach { contents(it, contents) }
        val predefined = setOf(
            "read", "write", "write-properties", "write-content", "unlock", "read-acl",
            "read-current-user-privilege-set", "write-acl", "bind", "unbind",
        )
        assertEquals(predefined + "all", contents.keys)
        assertEquals(predefined, contents["all"])
        assertEquals(setOf("bind", "unbind", "write-properties", "write-content"), contents["write"])
        assertEquals(setOf("read-acl", "read-current-user-privilege-set"), contents["read"])
        for (name in listOf("read-acl", "write-acl", "read-current-user-privilege-set")) {
            assertEquals(emptySet(), contents[name], name)
        }
    }

    /** The names of the privileges that can be granted, which are those that are not abstract. */
    private fun concrete(privileges: List<Element>): Set<String> = privileges.flatMap { privilege ->
        val nested = concrete(privilege.childElements.filter { it.qName == davName("supported-privilege") })
        val name = privilege.child(davName("privilege"))!!.childElements.single().localName
        if (privilege.child(davName("abstract")) == null) nested + name else nested
    }.toSet()

    /**
     * [Section 5.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.4):
     *
     * > a protected property containing the exact set of privileges (as computed by the server) granted to the
     * > currently authenticated HTTP user. Aggregate privileges and their contained privileges are listed.
     *
     * The permissions of a file are changed on the disk, and the property must follow. The user is the owner of the
     * file. So with `r--rw-rw-` they may only read, although everybody else may write, and with the last one they have
     * no access at all. The right to change the ACL is always there, because Linux gives it to the owner.
     *
     * If the file cannot be read, neither can the property, so the test checks that the request is refused.
     */
    @Test
    fun `5_4 the current user's privileges are the ones that they have`() = aclTest {
        send("PUT", "/a", "x")
        for ((permissions, expected) in mapOf(
            "rw-r--r--" to "read write write-acl",
            "r--rw-rw-" to "read write-acl",
            "-w-------" to "write write-acl",
            "---rwxrwx" to "write-acl",
        )) {
            chmod("a", permissions)
            val listed = multiStatusOf("/", "<prop><current-user-privilege-set/></prop>")
            assertEquals("read write write-acl", privileges(listed.properties("/").values.single()))
            val response = send("PROPFIND", "/a", "<propfind xmlns='DAV:'><propname/></propfind>")
            assertEquals(if ("read " in expected) 207 else 403, response.status.value, permissions)
            if ("read " in expected) {
                assertEquals(expected, privileges(property("/a", "current-user-privilege-set")), permissions)
            }
        }
    }

    /**
     * [Section 5.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.4):
     *
     * > each element in the DAV:current-user-privilege-set property MUST identify a non-abstract privilege from the
     * > DAV:supported-privilege-set property.
     *
     * Both properties are requested together for each kind of resource, and compared.
     */
    @Test
    fun `5_4 only privileges that can be granted are listed`() = aclTest {
        for (path in everyKind()) {
            val both = properties(path, "<prop><supported-privilege-set/><current-user-privilege-set/></prop>")
            val current = privileges(both.getValue(davName("current-user-privilege-set"))).split(' ')
            val supported = concrete(both.getValue(davName("supported-privilege-set")).childElements)
            assertTrue(supported.containsAll(current), "$path: $current")
            assertContains(current, "read")
        }
    }

    /**
     * [Section 5.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.5):
     *
     * > Each DAV:ace element specifies the set of privileges to be either granted or denied to a single principal.
     *
     * Five sets of permissions and the ACEs that they must give, in the order owner, group, everybody else. The first
     * ACE is always the protected one that lets the owner change the ACL. If the owner may not read the file, the ACL
     * cannot be read either.
     */
    @Test
    fun `5_5 the ACL has the permissions of the file`() = aclTest {
        send("PUT", "/a", "x")
        val always = "owner grant write-acl protected"
        for ((permissions, expected) in mapOf(
            "rw-r--r--" to listOf("owner grant read write", "group grant read", "all grant read"),
            "rw-------" to listOf("owner grant read write"),
            "rw-rw----" to listOf("owner grant read write", "group grant read write"),
            "rw-rw-rw-" to listOf("owner grant read write", "group grant read write", "all grant read write"),
            "---------" to emptyList(),
        )) {
            // The owner can only see it with permission to read. What they lack is denied (section 6).
            chmod("a", permissions)
            if ("r" == permissions.take(1)) assertEquals(listOf(always) + expected, aces("/a"), permissions)
            else assertEquals(403, status("PROPFIND", "/a"))
        }
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc3744.html#section-6):
     *
     * > In this scheme, if the current user is the owner of the file, access is granted if the corresponding privilege
     * > bit is set and denied if not set, regardless of the permissions set on the file's group and for the world.
     *
     * The first case has the permissions of the RFC's example. The ACEs are evaluated in order, so the owner needs a
     * deny ACE before the group's grant. The example denies `all` after each grant. kdav has a deny ACE only where a
     * later one would grant something, which means the same and is easier to read. In the second case it is the group
     * that has less than everybody else.
     */
    @Test
    fun `6 UNIX permissions are a mixture of grant and deny ACEs`() = aclTest {
        send("PUT", "/a", "x")
        chmod("a", "r--rw-r--") // the example
        assertEquals(
            listOf(
                "owner grant write-acl protected",
                "owner grant read",
                "owner deny write", // without this the owner would have what their group has
                "group grant read write",
                "all grant read",
            ),
            aces("/a"),
        )
        chmod("a", "rw----rw-")
        val expected = listOf("owner grant read write", "group deny read write", "all grant read write")
        assertEquals(expected, aces("/a").drop(1))
    }

    /**
     * [Section 5.5.3](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.5.3):
     *
     * > If the ACL of a resource contains an ACE with a DAV:protected element, an attempt to remove that ACE from the
     * > ACL MUST fail.
     *
     * On Linux the owner of a file can always change its permissions, and nobody can take this away. So the ACE has to
     * say so, or clients would offer to remove it.
     */
    @Test
    fun `5_5_3 the ACE that lets the owner change the ACL is protected`() = aclTest {
        for (path in everyKind()) {
            val ace = properties(path, "<prop><acl/></prop>").values.single().childElements.first()
            assertNotNull(ace.child(davName("protected")), path)
        }
    }

    /**
     * [Section 5.6](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.6):
     *
     * > `<no-invert>` Inverted ACEs are not supported
     *
     * An inverted ACE is for everybody except one principal, which a POSIX ACL cannot store. The other three
     * restrictions do not apply to kdav as they are defined, so they must not be listed.
     */
    @Test
    fun `5_6 the restrictions say that ACEs cannot be inverted`() = aclTest {
        send("PUT", "/a", "x")
        val restrictions = property("/a", "acl-restrictions").childElements.map { it.qName }
        assertEquals(listOf(davName("no-invert")), restrictions)
    }

    /**
     * [Section 5.7](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.7):
     *
     * > `<!ELEMENT inherited-acl-set (href*)>`
     *
     * The property has to exist, and is always empty in kdav. The next test says why.
     */
    @Test
    fun `5_7 no other resources are said to control access`() = aclTest {
        for (path in everyKind()) {
            assertFalse(properties(path, "<prop><inherited-acl-set/></prop>").values.single().hasChildNodes())
        }
    }

    /**
     * [Section 5.7](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.7):
     *
     * > To have a privilege on a resource, not only must the ACL on that resource (specified in the DAV:acl property of
     * > that resource) grant the privilege, but so must the ACL of each resource identified in the
     * > DAV:inherited-acl-set property of that resource.
     *
     * The test would expect the collection that a file is in.
     */
    @Ignore(
        "On Linux a file can only be reached by somebody who may search all directories above it, so these do " +
            "control access. But the property would say more than that: that every privilege is needed on them as " +
            "well, such as permission to write to the directory in order to change the file. That is not true, and " +
            "the RFC has no way to name only the permission to search. So clients would draw wrong conclusions from " +
            "it, and kdav always sends it empty.",
    )
    @Test
    fun `5_7 inherited-acl-set lists the other resources that control access`() = aclTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertContains(hrefs("/c/a", "inherited-acl-set"), "/c/")
    }

    /**
     * [Section 5.8](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.8):
     *
     * > This protected property of a resource contains a set of URLs that identify the root collections that contain
     * > the principals that are available on the server that implements this resource.
     *
     * For every kind of resource, the test follows the URLs and lists what is there. The URLs must be collections, and
     * together they must have both users and both groups. This is how a client can offer a list of people to choose
     * from.
     */
    @Test
    fun `5_8 the principal collections contain the principals`() = aclTest {
        for (path in everyKind()) {
            val collections = properties(path, "<prop><principal-collection-set/></prop>").values.single()
                .childElements.map { it.textContent }
            val principals = collections.flatMap { collection ->
                assertEquals("collection", property(collection, "resourcetype").childElements.single().localName)
                val result = propfind(collection, "1", "<propfind xmlns='DAV:'><prop><displayname/></prop></propfind>")
                (result.hrefs - collection).map { result.value(it, "displayname") }
            }
            assertEquals(listOf("alice", "bob", "alice", "staff"), principals)
        }
    }

    /**
     * [Section 5.5](https://www.rfc-editor.org/rfc/rfc3744.html#section-5.5):
     *
     * > the list of access control entries (ACEs), which define what principals are to get what privileges for this
     * > resource.
     *
     * Principals come from the configuration and from Linux. So everybody can read them, nobody can change them, and
     * the only ACE is protected. The last request comes from somebody who is not logged in, and has the same answer.
     */
    @Test
    fun `5_5 principals can be read and not changed`() = aclTest {
        for (path in listOf(ALICE, BOB, STAFF, "/.kdav-principals/users/")) {
            assertEquals(listOf("all grant read protected"), aces(path))
            assertEquals("read", privileges(property(path, "current-user-privilege-set")))
        }
        assertEquals("read", privileges(propfindAs(null, ALICE, "<prop><current-user-privilege-set/></prop>")
            .properties(ALICE).values.single()))
    }
}
