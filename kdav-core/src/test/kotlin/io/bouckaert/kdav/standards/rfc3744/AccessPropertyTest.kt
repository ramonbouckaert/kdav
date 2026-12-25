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

class AccessPropertyTest {
    private val names = listOf(
        "owner", "group", "supported-privilege-set", "current-user-privilege-set", "acl", "acl-restrictions",
        "inherited-acl-set", "principal-collection-set",
    )

    /** A file, a collection, a redirect reference, a principal and a collection of principals. */
    private suspend fun WebDavTestScope.everyKind(): List<String> {
        send("PUT", "/a", "x")
        send("MKCOL", "/c")
        redirect("/r", "/a")
        return listOf("/a", "/c/", "/r", ALICE, STAFF, "/.kdav-principals/users/", "/.kdav-principals/groups/")
    }

    private suspend fun WebDavTestScope.properties(path: String, content: String) =
        multiStatusOf(path, content).properties(path)

    private suspend fun WebDavTestScope.multiStatusOf(path: String, content: String) =
        multiStatus(
            send("PROPFIND", path, "<propfind xmlns='DAV:'>$content</propfind>") {
                headers["Depth"] = "0"
                headers["Apply-To-Redirect-Ref"] = "T"
            },
        )

    private fun WebDavTestScope.chmod(path: String, permissions: String) =
        Files.setPosixFilePermissions(directory.resolve(path), PosixFilePermissions.fromString(permissions))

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

    @Test
    fun `5 the values are the same for every URL of a resource`() = aclTest {
        send("PUT", "/a", "x")
        bind("/", "b", "/a")
        setAcl("/a", grant("owner", "read write"), grant(BOB, "read"))
        assertContains(aces("/a"), "$BOB grant read")
        assertEquals(aces("/a"), aces("/b"))
    }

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

    /** The names of the privileges that can be granted. */
    private fun concrete(privileges: List<Element>): Set<String> = privileges.flatMap { privilege ->
        val nested = concrete(privilege.childElements.filter { it.qName == davName("supported-privilege") })
        val name = privilege.child(davName("privilege"))!!.childElements.single().localName
        if (privilege.child(davName("abstract")) == null) nested + name else nested
    }.toSet()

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

    @Test
    fun `5_5_3 the ACE that lets the owner change the ACL is protected`() = aclTest {
        for (path in everyKind()) {
            val ace = properties(path, "<prop><acl/></prop>").values.single().childElements.first()
            assertNotNull(ace.child(davName("protected")), path)
        }
    }

    @Test
    fun `5_6 the restrictions say that ACEs cannot be inverted`() = aclTest {
        send("PUT", "/a", "x")
        val restrictions = property("/a", "acl-restrictions").childElements.map { it.qName }
        assertEquals(listOf(davName("no-invert")), restrictions)
    }

    @Test
    fun `5_7 no other resources are said to control access`() = aclTest {
        for (path in everyKind()) {
            assertFalse(properties(path, "<prop><inherited-acl-set/></prop>").values.single().hasChildNodes())
        }
    }

    @Ignore("D-3744-1: search permission on the collections above is needed, but this property does not say so")
    @Test
    fun `5_7 inherited-acl-set lists the other resources that control access`() = aclTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertContains(hrefs("/c/a", "inherited-acl-set"), "/c/")
    }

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
